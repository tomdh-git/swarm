package swarm.providers.opencode

import swarm.core.Bus
import swarm.core.BusEvent
import swarm.core.Config
import swarm.core.Log
import swarm.daemon.Store
import swarm.providers.KiloAccounts
import swarm.workers.Scheduler
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** The Kilo key pool: the single owner of Kilo key state. Knows nothing about units; talks to the rest through the Bus.
 *  Health = a REAL tiny chat request per key (2xx only). Every request is counted against the active key (KiloBudget): it is left just before its limit, and the key with the
 *  most room that answers is next; when none answers, `paused` until a re-probe succeeds. The number of units follows what the keys can feed without waiting (UnitTarget). */
object KiloKeyPool : LimitPolicy {
    private const val URL = "https://api.kilo.ai/api/gateway/chat/completions"
    /** asked when the usual model is rate-limited upstream, which says nothing about the key */
    private const val SECOND_MODEL = "nvidia/nemotron-3.5-super-vl:free"
    private const val RETRY_MS = 90_000L
    private const val AUDIT_MS = 15 * 60_000L
    private const val DEAD_MS = 120_000L
    /** probe result: connected but no answer in time. The model is busy; this says nothing against the key. */
    private const val SLOW = -1
    /** requests a key must have left to be worth switching to, or staying on */
    private const val MIN_ROOM = 40
    private class Key(val id: String, val label: String, val key: String, var coolUntil: Long = 0, var fails: Int = 0)
    private val keys = LinkedHashMap<String, Key>()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val picking = Mutex()
    @Volatile override var paused = false; private set
    @Volatile private var switchedAt = 0L
    @Volatile private var lastAudit = 0L
    private var wake: Job? = null
    private val budget = KiloBudget()
    private val target = UnitTarget()
    /** label of the key requests go to now */
    @Volatile private var active: String? = null
    private val startedAt = System.currentTimeMillis()
    private val usageFile get() = File(Config.DIR, "kilo-usage.json")

    override fun out(running: Int) = paused
    override fun cap(max: Int): Int = target.current.coerceAtMost(max)
    override fun note(): String = if (paused) "every key is cooling, re-probing"
        else "${usableKeys()} keys, ${target.perUnitHour} requests per unit an hour: ${target.current} units; ${active ?: "?"} has served ${active?.let { budget.served(it, System.currentTimeMillis()) } ?: 0}"

    /** keys that can come back; a refused (401-403) key cannot */
    private fun usableKeys() = Store.keys().count { it.label in keys && it.lastStatus !in 401..403 }

    /** one model request went out on the active key */
    fun request(fromUnit: Boolean) {
        target.request(fromUnit)
        val cur = active ?: return
        val now = System.currentTimeMillis()
        budget.record(cur, now)
        // leave the key just before its limit, so nothing has to fail and retry; only for a key that has real room
        if (budget.room(cur, now) == 0 && !paused && now - switchedAt > 30_000 && !File(Config.DIR, "norotate").exists() && keys.keys.any { it != cur && budget.room(it, now) >= MIN_ROOM }) {
            switchedAt = now
            Log.say("KEY $cur has served ${budget.served(cur, now)} requests this hour: switching before its limit")
            scope.launch { pick(cur) }
        }
    }

    /** `units` run on Kilo now: set how many may */
    fun retarget(units: Int, max: Int) {
        val was = target.current
        val now = target.update(System.currentTimeMillis(), units, usableKeys(), budget.perKey, max)
        if (now != was) Log.say("KILO units $was -> $now (${note()})")
    }

    private fun save() {
        if (Config.SHADOW) return
        runCatching { usageFile.writeText(buildJsonObject { budget.export().forEach { (k, times) -> put(k, JsonArray(times.map { JsonPrimitive(it) })) } }.toString()) }
    }
    private fun load() {
        runCatching { Json.parseToJsonElement(usageFile.readText()).jsonObject.forEach { (k, v) -> budget.restore(k, v.jsonArray.map { it.jsonPrimitive.long }) } }
    }

    private fun refresh(): KiloAccounts.State {
        val st = KiloAccounts.load()
        for (a in st.accounts) if (a.apiKey != null && a.enabled && a.label !in keys) keys[a.label] = Key(a.id, a.label, a.apiKey)
        return st
    }
    private suspend fun probe(k: Key): Int = withContext(Dispatchers.IO) {
        fun ask(model: String): Pair<Int, String> = try {
            val body = buildJsonObject { put("model", model); put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "hi") }) }); put("max_tokens", 3) }
            val req = HttpRequest.newBuilder(URI(URL)).timeout(Duration.ofSeconds(10)).header("authorization", "Bearer " + k.key).header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
            http.send(req, HttpResponse.BodyHandlers.ofString()).let { it.statusCode() to it.body() }
        } catch (_: HttpConnectTimeoutException) { 0 to "" }
        catch (_: HttpTimeoutException) { SLOW to "" }
        catch (_: Exception) { 0 to "" }
        val first = ask(OpenCodeProviders.default.model.id)
        val status = if (first.first == 429 && "rate-limited upstream" in first.second) ask(SECOND_MODEL).first else first.first
        Store.saveKey(k.label, k.coolUntil, k.fails, status); status
    }
    private fun healthy(status: Int) = status in 200..299

    /** try the keys, most room first (`after`, the one being left, last), and activate the first that answers 2xx, or is only slow and has room;
     *  false (and paused) when none does */
    suspend fun pick(after: String? = null): Boolean {
        if (!picking.tryLock()) return !paused
        try {
            refresh()
            val order = budget.order(keys.keys.filter { it != after }, System.currentTimeMillis()) + listOfNotNull(after?.takeIf { it in keys })
            for (k in order.mapNotNull { keys[it] }) {
                val status = probe(k)
                if (healthy(status) || status == SLOW && budget.room(k.label, System.currentTimeMillis()) >= MIN_ROOM) {
                    k.fails = 0; k.coolUntil = 0
                    if (!Config.SHADOW) KiloAccounts.switchTo(k.id)
                    active = k.label; save()
                    switchedAt = System.currentTimeMillis(); val was = paused; paused = false
                    Log.say("KEY active ${k.label} (${if (status == SLOW) "slow to answer, has room" else "probe ok"})"); Bus.emit(BusEvent.KeyRotated(k.label)); if (was) Bus.emit(BusEvent.KeysRecovered)
                    return true
                }
                k.fails++; k.coolUntil = System.currentTimeMillis() + DEAD_MS
            }
            paused = true; wake?.cancel(); wake = scope.launch { delay(RETRY_MS); wake = null; pick() }
            Log.say("ALL KEYS COOLING: every key failed a real probe, units paused, re-probing every ${RETRY_MS / 1000} s")
            Bus.emit(BusEvent.KeysExhausted); return false
        } finally { picking.unlock() }
    }

    /** rotate off the active key. Debounced: failures within 8 s of a switch belong to the old key. */
    override suspend fun onQuota(why: String, force: Boolean) {
        if (File(Config.DIR, "norotate").exists()) return
        if (!force && System.currentTimeMillis() - switchedAt < 8000) return
        val st = refresh(); val cur = st.accounts.find { it.id == st.activeId }?.label ?: return
        val now = System.currentTimeMillis()
        // with many units, late errors of the previous key arrive after the switch: a key with room that still answers is kept
        if (!force && budget.room(cur, now) >= MIN_ROOM) keys[cur]?.let { val s = probe(it); if (healthy(s) || s == SLOW) return }
        // refused early although this key was rested (known only after an hour of counting): the limit is not the key's, so fewer units
        if (now - startedAt > KiloBudget.HOUR_MS && budget.served(cur, now) < MIN_ROOM) target.backoff(now)
        budget.limit(cur, now)
        Log.say("KEY $cur hit the limit ($why): probe for a working key (running units are not interrupted)")
        pick(cur)
    }

    /** audit every key with a real request; rotate when the ACTIVE one is bad. Writes watchdog-keys.json (read by the python tools). */
    suspend fun audit(reason: String) {
        lastAudit = System.currentTimeMillis(); val st = refresh()
        active = st.accounts.find { it.id == st.activeId }?.label ?: active; save()      // a switch made outside the daemon is picked up here
        val res = st.accounts.filter { it.apiKey != null && it.enabled }.mapNotNull { a -> keys[a.label]?.let { k -> val s = probe(k); Triple(a, s, healthy(s)) } }
        val summary = res.joinToString(" ") { (a, s, ok) -> a.label + if (ok) ":ok" else ":$s" }
        Log.log("key audit ($reason): $summary")
        try {
            File(Config.DIR, "watchdog-keys.json").writeText(buildJsonObject {
                put("at", java.time.Instant.now().toString()); put("reason", reason); put("activeId", st.activeId)
                put("results", buildJsonArray { res.forEach { (a, s, ok) -> add(buildJsonObject { put("label", a.label); put("id", a.id); put("status", s); put("ok", ok) }) } })
            }.toString())
        } catch (_: Exception) {}
        if (res.none { it.third }) { Log.say("WATCHDOG ALL KEYS DOWN $summary"); return }
        val active = res.find { it.first.id == st.activeId }
        if (active != null && !active.third && active.second != SLOW && !paused) onQuota("audit: active key failed", true)
    }
    val auditDue get() = System.currentTimeMillis() - lastAudit > AUDIT_MS
    suspend fun init() { refresh(); load(); pick();if (!Config.SHADOW) scope.launch { delay(30_000); Scheduler.remodel() } }
    fun summary(): JsonObject = buildJsonObject {
        put("paused", paused)
        put("keys", buildJsonArray { Store.keys().forEach { k -> add(buildJsonObject { put("label", k.label); put("cool_until", k.coolUntil); put("fails", k.fails); put("last_status", k.lastStatus); put("last_probe", k.lastProbe) }) } })
    }
}
