package swarm.service.provider.opencode.requesty

import swarm.client.opencode.OpenCodeCredentialClient
import swarm.support.ShadowMode
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import swarm.model.event.DaemonEvent
import swarm.repository.account.AccountRepository
import swarm.service.provider.limit.Limit
import swarm.service.provider.opencode.kilo.KiloKeyPool
import swarm.service.provider.opencode.kilo.UnitTarget
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings

/** Requesty key pool: same idea as KiloKeyPool but on a 24-hour rolling window with 200 requests per key per day.
 *  Probes keys with a real request against router.requesty.ai, tracks budget per key, switches proactively before
 *  the daily limit, and adjusts the number of units to what the keys can feed. */
object RequestyKeyPool : Limit {
    private const val URL = "https://router.requesty.ai/v1/chat/completions"
    private const val MODEL = "nvidia/nemotron-3-ultra-550b-a55b"
    private const val PROVIDER_ID = "requesty"
    private const val RETRY_MS = 120_000L
    private const val AUDIT_MS = 15 * 60_000L
    private const val DEAD_MS = 180_000L
    private const val SLOW = -1
    private const val MIN_ROOM = 10
    private class Key(val id: String, val label: String, val key: String, var coolUntil: Long = 0, var fails: Int = 0)
    private val keys = LinkedHashMap<String, Key>()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val picking = Mutex()
    @Volatile override var isPaused = false; private set
    @Volatile private var switchedAt = 0L
    @Volatile private var lastAudit = 0L
    private var wake: Job? = null
    private val budget = RequestyBudget()
    private val target = RequestyUnitTarget()
    @Volatile private var active: String? = null
    private val startedAt = System.currentTimeMillis()
    private val usageFile get() = File(Settings.STATE_DIRECTORY, "requesty-usage.json")

    override fun isOut(activeWorkers: Int) = isPaused
    override fun capacity(maximum: Int): Int = target.current.coerceAtMost(maximum)
    override suspend fun initialize() = init()
    override fun onModelRequest(fromWorker: Boolean) = request(fromWorker)
    override suspend fun maintain(activeWorkers: Int, maximum: Int) {
        if (auditDue) audit(if (Settings.SHADOW) "periodic (shadow)" else "periodic")
        retarget(activeWorkers, maximum)
    }
    override fun accountSummary(): JsonObject = summary()
    override fun note(): String = if (isPaused) "every Requesty key is cooling, re-probing"
        else "${usableKeys()} keys, ${target.perUnitDay} req/unit/day: ${target.current} units; ${active ?: "?"} has served ${active?.let { budget.served(it, System.currentTimeMillis()) } ?: 0} today"

    private fun usableKeys() = keys.count { (label, _) ->
        val stored = AccountRepository.findAll().find { it.label == label }
        stored == null || stored.lastStatus !in 401..403
    }

    fun request(fromUnit: Boolean) {
        target.request(fromUnit)
        val cur = active ?: return
        val now = System.currentTimeMillis()
        budget.record(cur, now)
        if (budget.room(cur, now) == 0 && !isPaused && now - switchedAt > 30_000 && keys.keys.any { it != cur && budget.room(it, now) >= MIN_ROOM }) {
            switchedAt = now
            Logger.say("REQUESTY $cur has served ${budget.served(cur, now)} requests today: switching before its limit")
            scope.launch { pick(cur) }
        }
    }

    fun retarget(units: Int, max: Int) {
        val was = target.current
        val now = target.update(System.currentTimeMillis(), units, usableKeys(), budget.perKey, max)
        if (now != was) Logger.say("REQUESTY units $was -> $now (${note()})")
    }

    private fun save() {
        if (Settings.SHADOW) return
        runCatching { usageFile.writeText(buildJsonObject { budget.export().forEach { (k, times) -> put(k, JsonArray(times.map { JsonPrimitive(it) })) } }.toString()) }
    }
    private fun load() {
        runCatching { Json.parseToJsonElement(usageFile.readText()).jsonObject.forEach { (k, v) -> budget.restore(k, v.jsonArray.map { it.jsonPrimitive.long }) } }
    }

    private suspend fun refresh() {
        val creds = try { OpenCodeCredentialClient.credentials().filter { it.integrationID == PROVIDER_ID && it.key != null } } catch (e: Exception) { Logger.log("requesty refresh failed", e.toString().take(100)); return }
        for (c in creds) if (c.label !in keys) keys[c.label] = Key(c.id, c.label, c.key!!)
    }

    private suspend fun probe(k: Key): Int = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject { put("model", MODEL); put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "hi") }) }); put("max_tokens", 3) }
            val req = HttpRequest.newBuilder(URI(URL)).timeout(Duration.ofSeconds(15)).header("authorization", "Bearer " + k.key).header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
            val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
            val status = resp.statusCode()
            AccountRepository.save(k.label, k.coolUntil, k.fails, status); status
        } catch (_: HttpConnectTimeoutException) { AccountRepository.save(k.label, k.coolUntil, k.fails, 0); 0 }
        catch (_: HttpTimeoutException) { AccountRepository.save(k.label, k.coolUntil, k.fails, SLOW); SLOW }
        catch (_: Exception) { AccountRepository.save(k.label, k.coolUntil, k.fails, 0); 0 }
    }
    private fun healthy(status: Int) = status in 200..299

    suspend fun pick(after: String? = null): Boolean {
        if (!picking.tryLock()) return !isPaused
        try {
            refresh()
            val order = budget.order(keys.keys.filter { it != after }, System.currentTimeMillis()) + listOfNotNull(after?.takeIf { it in keys })
            for (k in order.mapNotNull { keys[it] }) {
                val status = probe(k)
                if (healthy(status) || status == SLOW && budget.room(k.label, System.currentTimeMillis()) >= MIN_ROOM) {
                    k.fails = 0; k.coolUntil = 0
                    if (!Settings.SHADOW) ShadowMode.act("activate requesty key ${k.label}") { OpenCodeCredentialClient.activateCredential(k.id) }
                    active = k.label; save()
                    switchedAt = System.currentTimeMillis(); val was = isPaused; isPaused = false
                    Logger.say("REQUESTY active ${k.label} (${if (status == SLOW) "slow, has room" else "probe ok"})"); EventBus.emit(DaemonEvent.KeyRotated(k.label)); if (was) EventBus.emit(DaemonEvent.KeysRecovered)
                    return true
                }
                k.fails++; k.coolUntil = System.currentTimeMillis() + DEAD_MS
            }
            isPaused = true; wake?.cancel(); wake = scope.launch { delay(RETRY_MS); wake = null; pick() }
            Logger.say("REQUESTY ALL KEYS COOLING: every key failed a probe, units paused, re-probing every ${RETRY_MS / 1000} s")
            // no KeysExhausted here: that event stops the default provider's units, and isPaused already holds ours
            return false
        } finally { picking.unlock() }
    }

    override suspend fun onLimitReached(why: String, force: Boolean) {
        if (File(Settings.STATE_DIRECTORY, "norotate").exists()) return
        if (!force && System.currentTimeMillis() - switchedAt < 8000) return
        val cur = active ?: return
        val now = System.currentTimeMillis()
        if (!force && budget.room(cur, now) >= MIN_ROOM) keys[cur]?.let { val s = probe(it); if (healthy(s) || s == SLOW) return }
        if (now - startedAt > RequestyBudget.DAY_MS && budget.served(cur, now) < MIN_ROOM) target.backoff(now)
        budget.limit(cur, now)
        Logger.say("REQUESTY $cur hit the limit ($why): probe for a working key")
        pick(cur)
    }

    suspend fun audit(reason: String) {
        lastAudit = System.currentTimeMillis()
        refresh()
        val creds = try { OpenCodeCredentialClient.credentials().filter { it.integrationID == PROVIDER_ID && it.key != null } } catch (_: Exception) { return }
        val activeCred = creds.find { it.active }
        active = activeCred?.label ?: active; save()
        val res = creds.filter { it.label in keys }.mapNotNull { c -> keys[c.label]?.let { k -> val s = probe(k); Triple(c, s, healthy(s)) } }
        val summary = res.joinToString(" ") { (c, s, ok) -> c.label + if (ok) ":ok" else ":$s" }
        Logger.log("requesty key audit ($reason): $summary")
        if (res.none { it.third }) { Logger.say("REQUESTY WATCHDOG ALL KEYS DOWN $summary"); return }
        val activeResult = res.find { it.first.active }
        if (activeResult != null && !activeResult.third && activeResult.second != SLOW && !isPaused) onLimitReached("audit: active key failed", true)
    }
    val auditDue get() = System.currentTimeMillis() - lastAudit > AUDIT_MS

    suspend fun init() { refresh(); load(); pick(); if (!Settings.SHADOW) scope.launch { delay(30_000); EventBus.emit(DaemonEvent.ModelsChanged) } }

    fun summary(): JsonObject = buildJsonObject {
        put("paused", isPaused)
        put("active", active)
        put("units", target.current)
        put("keys", buildJsonArray {
            keys.forEach { (label, _) ->
                val stored = AccountRepository.findAll().find { it.label == label }
                add(buildJsonObject {
                    put("label", label)
                    put("room", budget.room(label, System.currentTimeMillis()))
                    put("served", budget.served(label, System.currentTimeMillis()))
                    stored?.let { put("last_status", it.lastStatus); put("fails", it.fails) }
                })
            }
        })
    }
}

/** What each Requesty key has served in the last 24 hours. Measured: a key stops at about 200 requests per day. */
class RequestyBudget(val perKey: Int = 190) {
    private val sent = HashMap<String, ArrayDeque<Long>>()
    private val limited = HashMap<String, Long>()

    @Synchronized fun record(key: String, now: Long) { sent.getOrPut(key) { ArrayDeque() }.addLast(now) }
    @Synchronized fun limit(key: String, now: Long) { limited[key] = now + REST_MS }
    @Synchronized fun served(key: String, now: Long): Int {
        val q = sent[key] ?: return 0
        while (q.isNotEmpty() && now - q.first() >= DAY_MS) q.removeFirst()
        return q.size
    }
    @Synchronized fun room(key: String, now: Long): Int = if (now < (limited[key] ?: 0)) 0 else (perKey - served(key, now)).coerceAtLeast(0)

    @Synchronized fun order(keys: List<String>, now: Long): List<String> =
        keys.sortedWith(compareByDescending<String> { room(it, now) }.thenBy { sent[it]?.lastOrNull() ?: 0L })

    @Synchronized fun export(): Map<String, List<Long>> = sent.mapValues { it.value.toList() }
    @Synchronized fun restore(key: String, times: List<Long>) { sent[key] = ArrayDeque(times.sorted()) }

    companion object {
        const val DAY_MS = 24 * 3_600_000L
        const val REST_MS = 2 * 3_600_000L
    }
}

/** How many units the Requesty keys can feed. Same approach as UnitTarget but on a daily window.
 *  perUnitDay is measured; starts conservative since the daily budget is small. */
class RequestyUnitTarget(start: Int = 1, private val floor: Int = 1) {
    var current = start; private set
    var perUnitDay = ASSUMED; private set
    private var grownAt = 0L
    private var holdUntil = 0L
    private class Sample(val at: Long, val units: Int, val requests: Int, val others: Int)
    private val samples = ArrayDeque<Sample>()
    private var unitRequests = 0
    private var otherRequests = 0

    @Synchronized fun request(fromUnit: Boolean) { if (fromUnit) unitRequests++ else otherRequests++ }

    @Synchronized fun update(now: Long, units: Int, keys: Int, perKey: Int, max: Int): Int {
        samples.addLast(Sample(now, units, unitRequests, otherRequests)); unitRequests = 0; otherRequests = 0
        while (samples.size > 1 && now - samples.first().at > WINDOW_MS) samples.removeFirst()
        val span = now - samples.first().at
        var othersDay = 0
        if (span >= MIN_SPAN_MS) {
            var unitDays = 0.0; var requests = 0; var others = 0; var prev: Sample? = null
            for (s in samples) { prev?.let { unitDays += it.units * (s.at - it.at) / RequestyBudget.DAY_MS.toDouble(); requests += s.requests; others += s.others }; prev = s }
            if (unitDays > 0.02 && requests > 0) perUnitDay = (requests / unitDays).toInt().coerceIn(200, 2000)
            othersDay = (others * RequestyBudget.DAY_MS / span).toInt()
        }
        val wanted = ((keys.toLong() * perKey - othersDay) / perUnitDay).toInt().coerceIn(minOf(floor, max), max)
        if (wanted < current) current = wanted
        else if (wanted > current && now >= holdUntil && now - grownAt >= GROW_MS) { current = minOf(wanted, current + 1); grownAt = now }
        return current
    }

    @Synchronized fun backoff(now: Long) { current = maxOf(floor, current - 1); holdUntil = now + HOLD_MS }

    companion object {
        const val ASSUMED = 700
        private const val WINDOW_MS = 60 * 60_000L
        private const val MIN_SPAN_MS = 15 * 60_000L
        private const val GROW_MS = 5 * 60_000L
        private const val HOLD_MS = 15 * 60_000L
    }
}
