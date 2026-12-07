package swarm.providers.cli

import swarm.core.Bus
import swarm.core.BusEvent
import swarm.core.Config
import swarm.core.JSON
import swarm.core.Log
import swarm.core.ProjectFiles
import swarm.core.arr
import swarm.core.long
import swarm.core.py
import swarm.core.pyDetached
import swarm.core.str
import swarm.core.sub
import swarm.providers.ProvidersFile
import swarm.review.Gate
import swarm.review.GateResult
import swarm.workers.Scheduler
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentHashMap

/** External command-line workers beside the opencode units: ChatGPT through `codex exec`, Gemini through Antigravity's `agy -p`. Each uses the one account that tool is signed into.
 *  Same items, prompts, report files and gate as opencode units. One worker = one item; every process run is one "turn", and a turn that ends early (error, tool denial, gate failure) is
 *  continued in the same conversation. The worker count per provider tunes itself: it grows while items succeed and memory is free, halves on a rate limit, and drops to zero ("out")
 *  when the quota is used up, until the reset time (or the next probe). Settings: providers.json in the daemon folder, reread when it changes. */
object CliWorkers {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tickLock = Mutex()

    /** the command-line tools that can take units. Adding one = a CliProvider file in providers/cli and its name here. */
    private val clis = listOf<CliProvider>(Codex, Antigravity)
    private val states: Map<String, CliState> = clis.associate { it.id to CliState() }
    val workers = ConcurrentHashMap<String, CliWorker>()
    /** items reserved with their prompt built, waiting for a free slot: a finished worker is replaced at once */
    private val ready = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val filling = Mutex()
    fun names(): Set<String> = workers.keys.toSet() + ready

    private val configFile = ProvidersFile.file
    private val stateFile = File(Config.DIR, "ocd-ext-state.json")
    private val events = File(Config.PROG, "provider_events.txt")
    private val logDir = File(Config.PROG, "ext")
    @Volatile private var specs: Map<String, CliSpec> = emptyMap(); @Volatile private var specsAt = -1L
    @Volatile private var minFreeMb = 1200L; @Volatile private var maxCpuPct = 85L

    private val QUOTA = Regex("usage limit|quota|resource[_ ]?exhausted|rate[_ -]?limit|too many requests|\\b429\\b|capacity|hit your limit|limit reached", RegexOption.IGNORE_CASE)
    private val USED_UP = Regex("usage limit|quota (exceeded|exhausted|reached)|exhausted your|weekly|monthly|upgrade to|hit your limit", RegexOption.IGNORE_CASE)
    private val AUTH = Regex("authentication required|not logged in|\\b401\\b|please (sign|log) ?in", RegexOption.IGNORE_CASE)
    private val DENIED = Regex("soft.?den|permission.{0,40}den|requires approval|not permitted to run", RegexOption.IGNORE_CASE)
    private const val STALL_MS = 15 * 60_000L
    @Synchronized private fun loadSpecs() {
        if (!configFile.exists()) ProvidersFile.write(buildJsonObject { put("minFreeMb", 1200); put("maxCpuPct", 85); for (c in clis) put(c.id, c.defaults) })
        if (configFile.lastModified() == specsAt) return
        val root = runCatching { JSON.parseToJsonElement(configFile.readText()).jsonObject }.getOrElse { Log.log("providers.json unreadable", it.toString().take(80)); return }
        specsAt = configFile.lastModified(); minFreeMb = root.long("minFreeMb") ?: 1200; maxCpuPct = root.long("maxCpuPct") ?: 85
        specs = clis.associate { c ->
            val o = root.sub(c.id) ?: JsonObject(emptyMap())
            fun list(k: String) = o.arr(k)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
            c.id to CliSpec((o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: false, (o.long("start") ?: 1).toInt(), (o.long("max") ?: 1).toInt(), o.str("effort") ?: "medium", o.str("retryEffort") ?: "high",
                o.str("model"), o.long("timeoutMin") ?: 45, list("extraArgs"), list("prefer").ifEmpty { listOf("hydrogen", "flash") }, list("rotate"))
        }
    }

    /** operator switch (dashboard): enable/disable a provider or change its worker ceiling */
    @Synchronized fun configure(id: String, enabled: Boolean?, max: Int?): Boolean {
        if (states[id] == null) return false; loadSpecs()
        val root = JSON.parseToJsonElement(configFile.readText()).jsonObject.toMutableMap()
        val o = (root[id] as? JsonObject ?: JsonObject(emptyMap())).toMutableMap()
        enabled?.let { o["enabled"] = JsonPrimitive(it); if (it) states.getValue(id).apply { outUntil = 0; outWhy = ""; failStreak = 0; limitStreak = 0 } }
        max?.let { o["max"] = JsonPrimitive(it.coerceIn(0, 8)) }
        root[id] = JsonObject(o); ProvidersFile.write(JsonObject(root)); specsAt = -1; loadSpecs()
        scope.launch { tick() }; return true
    }

    private fun event(text: String) { Log.note("PROVIDER", "ext", text); runCatching { events.appendText(java.time.LocalDateTime.now().withNano(0).toString() + " " + text + "\n") } }
    private val machine get() = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    private fun freeMb(): Long = machine.freeMemorySize / 1_048_576
    private fun cpuPct(): Int = (machine.cpuLoad * 100).toInt()

    @Synchronized private fun save() {
        runCatching { stateFile.writeText(buildJsonObject {
            put("providers", buildJsonObject { for ((id, s) in states) put(id, buildJsonObject { put("target", s.target); put("outUntil", s.outUntil); put("outWhy", s.outWhy); put("done", s.done); put("failed", s.failed); s.usedPct?.let { put("usedPct", it) }; s.resetAt?.let { put("resetAt", it) }; put("tokens", s.tokens) }) })
            put("workers", buildJsonArray { for (w in workers.values) add(buildJsonObject { put("name", w.name); put("provider", w.provider); w.conv?.let { put("conv", it) }; put("turn", w.turn); w.proc?.let { p -> put("pid", p.pid()); p.info().startInstant().ifPresent { put("pidStart", it.toEpochMilli()) } } }) })
        }.toString()) }
    }

    private fun kill(p: ProcessHandle) { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() }

    /** after a restart: kill the processes the previous daemon left behind and continue their conversations */
    fun restore() {
        loadSpecs(); logDir.mkdirs()
        val root = runCatching { JSON.parseToJsonElement(stateFile.readText()).jsonObject }.getOrNull() ?: return
        for ((id, s) in states) root.sub("providers")?.sub(id)?.let { o -> s.target = (o.long("target") ?: 0).toInt(); s.outUntil = o.long("outUntil") ?: 0; s.outWhy = o.str("outWhy") ?: ""; s.done = (o.long("done") ?: 0).toInt(); s.failed = (o.long("failed") ?: 0).toInt()
            s.usedPct = (o["usedPct"] as? JsonPrimitive)?.doubleOrNull; s.resetAt = o.long("resetAt"); s.tokens = o.long("tokens") ?: 0 }
        if (Config.SHADOW) return
        for (e in root.arr("workers") ?: JsonArray(emptyList())) {
            val o = e.jsonObject; val name = o.str("name") ?: continue; val provider = o.str("provider") ?: continue
            o.long("pid")?.let { pid -> ProcessHandle.of(pid).ifPresent { h -> if (h.info().startInstant().map { it.toEpochMilli() }.orElse(-1) == o.long("pidStart")) kill(h) } }
            val conv = o.str("conv") ?: continue
            if (name !in ProjectFiles.openItems() || states[provider] == null) continue
            val w = CliWorker(name, provider).also { it.conv = conv; it.turn = (o.long("turn") ?: 1).toInt() }
            workers[name] = w; launchWorker(w, "The orchestrator restarted while you were working. Re-read your progress file and continue this unit.")
        }
    }

    /** start workers up to each provider's tuned count */
    suspend fun tick() {
        if (Config.SHADOW || !Scheduler.ready) return
        tickLock.withLock { try {
            loadSpecs(); val now = System.currentTimeMillis()
            for (w in workers.values) w.proc?.let { p -> val last = maxOf(w.lastOut, ProjectFiles.mtime(w.file)); if (p.isAlive && now - last > STALL_MS) { Log.note("STALL", w.name, "${w.provider}: silent ${STALL_MS / 60_000} min, turn killed"); kill(p.toHandle()) } }
            for (cli in clis) {
                val spec = specs[cli.id] ?: continue; val s = states.getValue(cli.id)
                if (!spec.enabled || cli.binary() == null) continue
                if (s.outUntil > now) continue
                val recheck = cli.recheckMs(spec)
                if (recheck != null && s.outWhy.isNotEmpty() && !rotateAccount(cli, spec, "probe")) { s.outUntil = nextTry(now, now + recheck, s.nextReset); save(); continue }
                if (s.outWhy.isNotEmpty()) { s.outWhy = ""; s.target = 1; s.limitStreak = 0; s.failStreak = 0; event("${cli.title}: probing again with one worker") }
                if (s.target <= 0) s.target = spec.start
                if (s.limitStreak == 0 && s.failStreak < 3) s.target = maxOf(s.target, spec.start)      // `start` is the count a healthy provider runs; limits and failures go below it
                s.target = s.target.coerceIn(1, maxOf(1, spec.max))
                var have = workers.values.count { it.provider == cli.id }
                while (have < minOf(s.target, spec.max)) {
                    if (freeMb() < minFreeMb) { Log.log("ext: only ${freeMb()} MB free, not adding a ${cli.id} worker"); break }
                    if (have > 0 && cpuPct() > maxCpuPct) { Log.log("ext: processor at ${cpuPct()}%, not adding a ${cli.id} worker"); break }
                    val name = ready.peek() ?: break
                    if (name !in ProjectFiles.openItems()) { ready.poll(); continue }
                    val w = CliWorker(name, cli.id); workers[name] = w; ready.remove(name); ProjectFiles.archivePrevOutput(w.name, w.file); launchWorker(w, null); have++
                    delay(500)                                    // one start at a time: the memory reading above has to see the previous one
                }
            }
        } catch (e: Exception) { if (e is CancellationException) throw e; Log.log("ext tick error", e.toString().take(160)) } }
        fill()
    }

    /** how many prompts to keep ready: one per slot of the providers that can work now */
    private fun wanted(): Int = clis.sumOf { c -> val spec = specs[c.id]; if (spec == null || !spec.enabled || c.binary() == null || states.getValue(c.id).outUntil > System.currentTimeMillis()) 0 else spec.max }.coerceAtMost(4)

    private fun fill() {
        scope.launch {
            if (!filling.tryLock()) return@launch
            var added = false
            try {
                if (wanted() == 0) ready.clear()
                while (ready.size < wanted()) { Scheduler.claim { ready.add(it) } ?: break; added = true; scope.launch { tick() } }
            } catch (e: Exception) { if (e is CancellationException) throw e; Log.log("ext fill error", e.toString().take(160)) }
            finally { filling.unlock() }
            if (added) tick()
        }
    }

    private fun rules(w: CliWorker) = "\n\nRUN RULES: you run unattended from the repository root ${Config.REPO.path.replace('\\', '/')}. Never ask questions. Do not start subagents. Run no git commands, no ninja or build.bat. " +
        "Edit only the files this unit needs; never edit docs/RENDER_CHECKLIST.md or tick items. Your progress file is docs/progress/oc_${w.name}.md: create it first with '## NEXT' as its first line, and update it after each step. " +
        "Finish only when `python tools/ctx/gate.py 0x${w.rva}` prints GATE OK: then the line after '## NEXT' must be DONE, followed by a '## LIFTCHECK' section with that GATE OK line and a line 'CLOSES? YES'."

    private fun launchWorker(w: CliWorker, resumeMessage: String?) {
        scope.launch {
            val cli = clis.first { it.id == w.provider }; val s = states.getValue(cli.id)
            var message = resumeMessage; var rotations = 0
            try {
                Log.say("STARTED ${w.name} on ${cli.id}"); Bus.emit(BusEvent.UnitStarted(w.name)); Bus.emit(BusEvent.QueueChanged)
                while (!w.dropped) {
                    val spec = specs.getValue(cli.id); val bin = cli.binary() ?: break
                    w.turn++; w.effort = if (w.turn >= 3) spec.retryEffort else spec.effort; w.model = cli.model(bin, spec, w.effort); s.model = w.model ?: "default"
                    val noModel = cli.missingModel
                    if (noModel != null && w.model == null) {
                        if (rotations < 4 && rotateAccount(cli, spec, w.name)) { rotations++; w.turn--; delay(5_000); continue }
                        out(cli, s, noModel, null); break
                    }
                    val full = when {
                        w.conv != null -> (message ?: "Continue this unit.") + w.extra
                        else -> cli.opening(w) + rules(w) + w.extra
                    }
                    w.extra = ""
                    val before = ProjectFiles.mtime(w.file); val tokensBefore = w.tokens
                    val t = runTurn(cli, bin, w, spec, full)
                    s.tokens += w.tokens - tokensBefore
                    cli.usage(w)?.let { (pct, reset) -> s.usedPct = pct; s.resetAt = reset }
                    save()
                    if (w.dropped) break
                    val done = ProjectFiles.isDone(w.file)
                    val checked = if (done) Gate.run("0x${w.rva}") else null
                    if (checked?.result is GateResult.Passed) { succeed(cli, s, w); return@launch }
                    val gate = checked?.let { r -> (r.result as? GateResult.Crashed)?.detail ?: r.stdout.trim() } ?: ""
                    if (!t.ok && t.error.isNotEmpty()) {
                        Log.note("EXT-ERROR", w.name, "${cli.id}: ${t.error.replace('\n', ' ').take(200)}")
                        // a refused or signed-out account: take another one, the unit keeps its turn
                        if (cli.accountRefused(t.error)) {
                            if (rotations < 4 && rotateAccount(cli, spec, w.name)) { rotations++; w.turn--; message = "The account was switched. Re-read docs/progress/oc_${w.name}.md and continue the unit where it stopped."; delay(5_000); continue }
                            out(cli, s, "no stored account works: ${t.error.replace('\n', ' ').take(120)}", null); break
                        }
                        if (AUTH.containsMatchIn(t.error)) { out(cli, s, "needs sign-in: ${t.error.take(120)}", null); break }
                        if (w.conv != null && cli.conversationLost(t.error)) { Log.note("CONV-LOST", w.name, "${cli.id}: conversation not found, starting it over from the progress file"); w.conv = null; message = null; continue }
                        if (USED_UP.containsMatchIn(t.error) && rotations < 4 && rotateAccount(cli, spec, w.name)) { rotations++; w.turn--; message = "The last run stopped because the account's quota ran out; the account was switched. Re-read docs/progress/oc_${w.name}.md and continue the unit where it stopped."; continue }
                        if (QUOTA.containsMatchIn(t.error)) { if (limit(cli, s, t.error)) break; message = "The last run stopped on a rate limit. Re-read your progress file and continue."; delay(120_000); continue }
                    }
                    if ((s.usedPct ?: 0.0) >= 100.0) {
                        if (rotations < 4 && rotateAccount(cli, spec, w.name)) { rotations++; w.turn--; message = "The account's quota ran out and the account was switched. Re-read docs/progress/oc_${w.name}.md and continue the unit where it stopped."; continue }
                        out(cli, s, "usage window used up", s.resetAt); break
                    }
                    val progressed = ProjectFiles.mtime(w.file) > before
                    w.noProg = if (progressed) 0 else w.noProg + 1
                    if (!progressed && DENIED.containsMatchIn(t.error)) { out(cli, s, "tool calls are denied in headless mode: it needs permission rules", null); break }
                    if (w.noProg >= 3 || w.turn >= 8) { fail(cli, s, w, "${w.turn} turns, ${w.noProg} without progress: ${t.error.take(120)}"); return@launch }
                    message = when {
                        done -> "Your DONE was rejected, the gate does not pass. Fix this, run the gate again, and only then set DONE:\n${gate.take(2000)}"
                        !t.ok -> "The last run ended with an error (${t.error.take(200)}). Re-read docs/progress/oc_${w.name}.md and continue the unit where it stopped."
                        else -> "The unit is not finished. Re-read docs/progress/oc_${w.name}.md (## NEXT), continue, and finish with the gate."
                    }
                    delay(minOf(60_000L, 5_000L * (w.noProg + 1)))
                }
                release(w, "released")
            } catch (e: Exception) { if (e is CancellationException) throw e; Log.log(w.name, "ext worker error", e.toString().take(200)); release(w, "worker error") }
        }
    }

    private fun runTurn(cli: CliProvider, bin: File, w: CliWorker, spec: CliSpec, message: String): CliTurn {
        val t = CliTurn(); val log = File(logDir, "${w.name}.${cli.id}.log")
        val (cmd, stdin) = cli.command(bin, w, spec, message)
        val pb = ProcessBuilder(cmd).directory(Config.REPO); pb.environment()["PYTHONUTF8"] = "1"; pb.environment().putAll(cli.env)
        log.appendText("\n--- turn ${w.turn} ${java.time.Instant.now()} effort=${w.effort} model=${w.model ?: "default"}\n")
        val p = pb.start(); w.proc = p; w.lastOut = System.currentTimeMillis(); save()
        val err = StringBuilder()
        val errThread = Thread { runCatching { p.errorStream.bufferedReader().forEachLine { synchronized(err) { err.appendLine(it); if (err.length > 8000) err.delete(0, err.length - 4000) }; log.appendText("ERR $it\n"); w.lastOut = System.currentTimeMillis() } } }.also { it.isDaemon = true; it.start() }
        val killer = scope.launch { delay(spec.timeoutMin * 60_000 + 60_000); if (p.isAlive) kill(p.toHandle()) }
        try {
            Thread { runCatching { p.outputStream.use { it.write(stdin.toByteArray()) } } }.also { it.isDaemon = true; it.start() }
            p.inputStream.bufferedReader().forEachLine { line ->
                w.lastOut = System.currentTimeMillis(); log.appendText(line.take(4000) + "\n")
                val o = if (line.startsWith("{")) runCatching { JSON.parseToJsonElement(line).jsonObject }.getOrNull() else null
                if (o == null || o.str("type") != "error") w.lastGood = System.currentTimeMillis()
                if (o != null) cli.parse(o, w, t)
            }
            t.code = p.waitFor(); errThread.join(2000)
        } finally { killer.cancel(); if (p.isAlive) kill(p.toHandle()); w.proc = null }
        val tail = synchronized(err) { err.toString().takeLast(1500).trim() }
        if (t.code != 0) { t.ok = false; if (t.error.isEmpty()) t.error = tail.ifEmpty { "exit ${t.code}" } }
        else if (DENIED.containsMatchIn(tail)) t.error = (t.error + " " + tail).trim()
        return t
    }

    private fun succeed(cli: CliProvider, s: CliState, w: CliWorker) {
        s.done++; s.wins++; s.failStreak = 0; s.limitStreak = 0
        val max = specs[cli.id]?.max ?: 1
        if (s.wins >= s.target && s.target < max && freeMb() > minFreeMb + 500 && cpuPct() <= maxCpuPct) { s.target++; s.wins = 0; Log.say("TUNE ${cli.id}: ${s.target} workers (steady successes)") }
        Log.say("${w.name} DONE on ${cli.id} after ${w.turn} turn(s)"); workers.remove(w.name); save()
        pyDetached("tools/triage.py", w.name); Bus.emit(BusEvent.UnitFinished(w.name)); scope.launch { tick() }
    }
    private fun fail(cli: CliProvider, s: CliState, w: CliWorker, why: String) {
        s.failed++; s.failStreak++; s.wins = 0
        if (s.failStreak >= 3 && s.target > 1) { s.target = 1; Log.say("TUNE ${cli.id}: 1 worker (${s.failStreak} failed items in a row)") }
        Log.note("EXT-FAILED", w.name, "${cli.id}: $why"); workers.remove(w.name); save(); Bus.emit(BusEvent.UnitFinished(w.name))
        if (s.failStreak >= 6) out(cli, s, "6 items failed in a row, last: $why", null)
        scope.launch { tick() }
    }
    /** hand the item back without counting a failure; a partial report is renamed so it does not look like a dead unit */
    private fun release(w: CliWorker, why: String) {
        if (workers.remove(w.name) == null) return
        if (w.file.exists() && !ProjectFiles.isDone(w.file)) ProjectFiles.archivePrevOutput(w.name, w.file)
        Log.log(w.name, w.provider, why); save(); Bus.emit(BusEvent.QueueChanged); scope.launch { tick() }
    }
    private val rotateLock = Any()

    /** The current account cannot work (quota gone, or refused): switch to another stored account until one has room, so the unit goes on in the same conversation.
     *  Serialized, because the credential is shared by every process of the tool; a worker that finds room already (another one rotated first) just goes on. */
    private fun rotateAccount(cli: CliProvider, spec: CliSpec, who: String): Boolean =
        synchronized(rotateLock) { spec.rotate.isNotEmpty() && cli.rotateAccount(spec, states.getValue(cli.id), who) }

    /** a rate limit: halve the worker count; true when the provider is out */
    @Synchronized private fun limit(cli: CliProvider, s: CliState, error: String): Boolean {
        if (s.outUntil > System.currentTimeMillis()) return true
        s.limitStreak++; s.wins = 0
        val was = s.target; s.target = maxOf(1, s.target / 2)
        if (was != s.target) Log.say("TUNE ${cli.id}: ${s.target} workers (rate limit)")
        if (USED_UP.containsMatchIn(error) || s.limitStreak >= 4) { out(cli, s, error.replace('\n', ' ').take(200), s.resetAt?.takeIf { (s.usedPct ?: 0.0) >= 90 }); return true }
        return false
    }
    @Synchronized private fun out(cli: CliProvider, s: CliState, why: String, until: Long?) {
        if (s.outUntil > System.currentTimeMillis()) return
        val auth = why.startsWith("needs sign-in") || why.startsWith("tool calls are denied") || why.startsWith("no preferred")
        s.outUntil = until?.takeIf { it > System.currentTimeMillis() } ?: (System.currentTimeMillis() + if (auth) 24 * 3_600_000L else 5 * 3_600_000L)
        // one account's reset time says nothing about the others
        val recheck = specs[cli.id]?.let { cli.recheckMs(it) }
        if (recheck != null && !why.startsWith("tool calls are denied")) System.currentTimeMillis().let { now -> s.outUntil = nextTry(now, minOf(s.outUntil, now + recheck), s.nextReset) }
        s.outWhy = why; s.target = 0
        event("${cli.title} OUT: $why. Next try ${java.time.Instant.ofEpochMilli(s.outUntil).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().withNano(0)}")
        save()
    }

    /** operator commands for an external worker: !drop and !restart act now, text joins the next turn */
    fun nudge(name: String, text: String): Boolean {
        val w = workers[name] ?: return false
        when {
            text.startsWith("!drop") -> { w.dropped = true; w.proc?.let { kill(it.toHandle()) } }
            text.startsWith("!restart") || text.startsWith("!retry") -> w.proc?.let { kill(it.toHandle()) }
            else -> { w.extra = "\nORCHESTRATOR NOTE: $text"; w.proc?.let { kill(it.toHandle()) } }
        }
        Log.note("NUDGE", name, text.take(100)); return true
    }

    fun unitsJson(): List<JsonObject> = workers.values.map { w -> buildJsonObject {
        put("name", w.name); put("id", "ext_${w.provider}_${w.conv ?: w.name}"); put("provider", w.provider); put("model", (w.model ?: "default") + "/" + w.effort); put("running", true); put("busy", w.proc != null); put("done", false); put("stuck", false)
        put("idleS", (System.currentTimeMillis() - w.lastOut) / 1000); put("actIdleS", (System.currentTimeMillis() - maxOf(w.lastOut, ProjectFiles.mtime(w.file))) / 1000)
        put("stalledS", (System.currentTimeMillis() - maxOf(w.lastGood, ProjectFiles.mtime(w.file))) / 1000)
        put("doing", if (w.proc != null) w.doing else "waiting to continue"); put("file", w.onFile)
        val t = System.currentTimeMillis(); val fresh = w.rateAt > 0 && t - w.rateAt < 20_000
        val (pk, pl) = when {
            w.proc == null -> "idle" to "waiting to continue"
            w.toolOpen.isNotEmpty() -> "tool" to "running ${w.toolOpen} ${(t - w.toolAt) / 1000}s"
            fresh -> "stream" to "last reply ${Math.round(w.rate)} t/s"
            t - w.lastOut < 180_000 -> "think" to "generating ${(t - w.lastOut) / 1000}s" + (if (w.rate > 0) ", last reply ${Math.round(w.rate)} t/s" else "")
            else -> "silent" to "no output for ${(t - w.lastOut) / 1000}s"
        }
        put("phase", pk); put("phaseLabel", pl); put("tokS", if (fresh) Math.round(w.rate) else 0L); put("tokK", w.genTokens / 1000.0)
        put("noProg", 0); put("stallKicks", 0); put("consFail", w.noProg); put("turn", w.turn); put("tokens", w.tokens); put("ageS", (System.currentTimeMillis() - w.started) / 1000); put("note", w.note)
    } }

    fun providersJson(): List<JsonObject> { loadSpecs(); val now = System.currentTimeMillis(); return clis.map { c ->
        val spec = specs[c.id]; val s = states.getValue(c.id)
        buildJsonObject {
            put("id", c.id); put("label", c.label); put("title", c.title)
            // outWhy stays set until a check finds room, so a provider being checked (its time has come) still reads as out
            put("state", when { spec?.enabled != true -> "off"; c.binary() == null -> "missing"; s.outUntil > now || s.outWhy.isNotEmpty() -> "out"; else -> "ok" })
            put("running", workers.values.count { it.provider == c.id }); put("target", s.target); put("max", spec?.max ?: 0); put("done", s.done); put("failed", s.failed); put("tokens", s.tokens)
            s.model?.let { put("model", it) }; s.usedPct?.let { put("usedPct", it) }; s.resetAt?.let { put("resetAt", it) }
            if (s.outUntil > now) put("retryAt", s.outUntil)
            if (s.outWhy.isNotEmpty()) put("note", s.outWhy)
        }
    } }
}
