package swarm.providers.cli

import swarm.core.Config
import swarm.core.JSON
import swarm.core.Log
import swarm.core.arr
import swarm.core.exec
import swarm.core.long
import swarm.core.str
import swarm.core.sub
import swarm.workers.ActivityLabels
import kotlinx.serialization.json.*
import java.io.File

object Antigravity : CliProvider("agy", "Antigravity", "Antigravity (Gemini)") {
    override val defaults = buildJsonObject {
        put("enabled", true); put("start", 1); put("max", 4); put("effort", "medium"); put("retryEffort", "high"); put("model", JsonNull); put("timeoutMin", 45)
        put("prefer", buildJsonArray { add("hydrogen"); add("flash") }); put("extraArgs", buildJsonArray { })
    }
    override val env = mapOf("AGY_CLI_DISABLE_AUTO_UPDATE" to "true")
    /** no Gemini in `agy models` means the account is not signed in */
    override val missingModel = "no preferred Gemini model in `agy models` (not signed in?)"

    /** Google refuses this account until its owner verifies it in a browser, or it is signed out: another stored account may still work */
    private val REFUSED = Regex("eligibility check failed|not eligible for antigravity|authentication required|not logged in|\\b401\\b|please (sign|log) ?in", RegexOption.IGNORE_CASE)
    private val CONVERSATION_LOST = Regex("conversation.{0,60}(not found|does not exist|no such|unknown|invalid)", RegexOption.IGNORE_CASE)
    override fun accountRefused(error: String) = REFUSED.containsMatchIn(error)
    override fun conversationLost(error: String) = CONVERSATION_LOST.containsMatchIn(error)
    /** the prompt goes on the command line, which has a length limit: the tool is told to read the file instead */
    override fun opening(w: CliWorker) = "Read the file docs/progress/_p_${w.name}.txt completely and carry out the unit it describes."
    /** with several stored accounts, "no account works" is rechecked this often: one can reset or be verified at any time */
    override fun recheckMs(spec: CliSpec): Long? = if (spec.rotate.isEmpty()) null else 30 * 60_000L

    /** agy-auth's own "healthiest account" pick cannot see the quota of most stored accounts (lookups are refused), so it kept landing on used-up ones:
     *  switch to each stored account by id ("{n}" in the command) and ask agy itself (/usage) whether it has room. An unreadable account (not verified) is skipped. */
    override fun rotateAccount(spec: CliSpec, state: CliState, who: String): Boolean {
        val seen = mutableListOf<List<Window>>()                 // every account looked at, for the first reset among them
        fun room(): Boolean {
            val windows = windows() ?: return false
            seen += windows
            tightest(windows).let { state.usedPct = it.usedPct; state.resetAt = it.resetAt }
            return readyAt(windows) == 0L
        }
        state.nextReset = null
        if (room()) return true
        // by id, not by position: agy-auth reorders its list on every switch
        val listed = exec(spec.rotate.takeWhile { it != "switch" } + listOf("list", "--json"), 120_000).out
        val ids = runCatching { JSON.parseToJsonElement(listed.substring(listed.indexOf('{'))).jsonObject.sub("data")?.arr("accounts")?.mapNotNull { it.jsonObject.str("id") } }.getOrNull().orEmpty()
        for (id in ids) {
            val r = exec(spec.rotate.map { it.replace("{n}", id) }, 120_000)
            if (r.code != 0) { Log.note("ROTATE", who, "agy $id: switch failed, exit ${r.code}"); continue }
            if (room()) { Log.say("ROTATE agy: $id has room (${state.usedPct?.toInt()}% used), $who goes on"); return true }
        }
        state.nextReset = soonestReset(seen, System.currentTimeMillis())
        state.nextReset?.let { state.resetAt = it }              // show the first reset of any account, not the one looked at last
        Log.note("ROTATE", who, "agy: none of ${ids.size} stored accounts has room, ${seen.size} readings" + (state.nextReset?.let { ", first reset ${java.time.Instant.ofEpochMilli(it)}" } ?: ""))
        return false
    }
    @Volatile private var slugs: List<String> = emptyList(); @Volatile private var listedAt = 0L
    // AGY_BIN: an agy installed from inside the Claude app lives in the app package's private AppData, which a daemon started outside the app does not see at the usual path
    override fun binary(): File? = System.getenv("AGY_BIN")?.let { File(it) }?.takeIf { it.isFile }
        ?: File(System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.home") + "/AppData/Local"), "agy/bin").let { d -> listOf("agy.exe", "agy.cmd").map { File(d, it) }.firstOrNull { it.isFile } }
    /** newest Gemini the list offers, by the configured family preference (first family with a match wins, highest version inside it), at the wanted effort */
    override fun model(bin: File, s: CliSpec, effort: String): String? {
        if (s.model != null) return s.model
        if (System.currentTimeMillis() - listedAt > 3_600_000) {
            listedAt = System.currentTimeMillis()
            slugs = runCatching { val p = ProcessBuilder(bin.path, "models").directory(Config.REPO).redirectErrorStream(true).also { it.environment()["AGY_CLI_DISABLE_AUTO_UPDATE"] = "true" }.start(); p.outputStream.close()
                val out = p.inputStream.readBytes().toString(Charsets.UTF_8); p.waitFor(); out.lines().mapNotNull { Regex("^\\s*(gemini-[a-z0-9.\\-]+)").find(it)?.groupValues?.get(1) } }.getOrDefault(emptyList())
            if (slugs.isEmpty()) listedAt = 0
        }
        val version = Regex("gemini-(\\d+(?:\\.\\d+)?)")
        for (family in s.prefer) {
            val hit = slugs.filter { family in it }.groupBy { version.find(it)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0 }.maxByOrNull { it.key }?.value ?: continue
            return hit.find { it.endsWith("-$effort") } ?: hit.find { it.endsWith("-medium") } ?: hit.first()
        }
        return null
    }
    override fun usage(w: CliWorker): Pair<Double, Long>? = windows()?.let { tightest(it) }?.let { it.usedPct to it.resetAt }

    /** the fullest window; of several full ones, the one that empties last */
    private fun tightest(windows: List<Window>) = windows.sortedWith(compareByDescending<Window> { it.usedPct }.thenByDescending { it.resetAt }).first()

    /** the current account's quota windows: `agy -p /usage` is answered by the CLI itself, with no model request. One log file is overwritten each time, instead of a new one per call. */
    private fun windows(): List<Window>? {
        val bin = binary() ?: return null
        val log = File(System.getProperty("java.io.tmpdir"), "agy-usage-daemon.log").path
        val r = exec(listOf(bin.path, "--log-file", log, "-p", "/usage", "--output-format", "json"), 45_000)
        val json = r.out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") } ?: return null
        val buckets = runCatching { JSON.parseToJsonElement(json).jsonObject.sub("command")?.sub("data")?.arr("groups")?.flatMap { g -> g.jsonObject.arr("buckets") ?: JsonArray(emptyList()) } }.getOrNull() ?: return null
        return buckets.mapNotNull { b ->
            val left = (b.jsonObject["remaining_fraction"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            Window((1.0 - left) * 100.0, b.jsonObject.str("reset_time")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L)
        }.takeIf { it.isNotEmpty() }
    }

    override fun command(bin: File, w: CliWorker, s: CliSpec, message: String): Pair<List<String>, String> {
        val c = mutableListOf(bin.path, "-p", message, "--output-format", "stream-json", "--print-timeout", "${s.timeoutMin}m")
        w.model?.let { c += listOf("--model", it) }; w.conv?.let { c += listOf("--conversation", it) }; c += s.extraArgs
        return c to ""
    }
    override fun parse(o: JsonObject, w: CliWorker, t: CliTurn) {
        find(o, "conversation_id")?.let { w.conv = it }
        o.sub("step_update")?.let { u ->
            val state = u.str("state") ?: ""
            if (u.str("step_type") == "tool") { if (state == "ACTIVE") { w.toolOpen = u.str("tool_name") ?: "tool"; w.toolAt = System.currentTimeMillis() } else w.toolOpen = "" }
            if (u.str("step_type") == "agent_response" && state == "DONE") {
                val n = (u.sub("usage")?.long("output_tokens") ?: 0L) + (u.sub("usage")?.long("thinking_tokens") ?: 0L)
                val secs = (u["duration_seconds"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
                w.genTokens += n; if (secs > 0) { w.rate = n / secs; w.rateAt = System.currentTimeMillis() }
            }
        }
        val r = o.sub("result") ?: o.takeIf { it["status"] != null && it["conversation_id"] != null }
        if (r != null && r["status"] != null) {
            val st = r.str("status") ?: ""; t.ok = st == "SUCCESS"; if (!t.ok) t.error = (r.str("error") ?: "") + " [$st]"
            r.sub("usage")?.long("total_tokens")?.let { w.tokens += it }
        } else {
            w.note = (o.str("type") ?: o.str("event") ?: "") + " " + o.toString().take(120)
            val input = holder(o)
            if (input != null) { val (what, file) = ActivityLabels.describe(input); w.doing = what; if (file.isNotEmpty()) w.onFile = file } else w.doing = "thinking"
        }
    }
    /** the nested object that looks like a tool input */
    private fun holder(e: JsonElement): JsonObject? = when (e) {
        is JsonObject -> if (e.str("command") != null || e.str("path") != null || e.str("file_path") != null) e else e.values.firstNotNullOfOrNull { holder(it) }
        is JsonArray -> e.firstNotNullOfOrNull { holder(it) }
        else -> null
    }
    private fun find(e: JsonElement, key: String): String? = when (e) {
        is JsonObject -> e.str(key) ?: e.values.firstNotNullOfOrNull { find(it, key) }
        is JsonArray -> e.firstNotNullOfOrNull { find(it, key) }
        else -> null
    }
}
