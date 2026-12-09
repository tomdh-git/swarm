package swarm.service.provider.opencode.kilo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject
import swarm.model.account.KeyProbe
import swarm.model.event.DaemonEvent
import swarm.repository.account.KiloAuditRepository
import swarm.repository.account.KiloUsageRepository
import swarm.service.provider.limit.Limit
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings
import toolkit.json.jsonOf
import java.io.File

/**
 * Decides when to move to another Kilo key. It knows nothing about units and talks to the rest through the EventBus.
 *
 * Every request is counted against the active key ([KiloBudget]). The key is left just before its limit, and the next
 * one is the key with the most room that answers a real request. When none answers, the pool pauses and tries again.
 * How many units may run follows what the keys can feed ([UnitTarget]).
 */
object KiloKeyPool : Limit {
    private const val RETRY_MS = 90_000L
    private const val AUDIT_EVERY_MS = 15 * 60_000L
    private const val FAILED_KEY_COOL_MS = 120_000L
    /** requests a key must have left to be worth switching to, or staying on */
    private const val MIN_ROOM = 40
    /** after a switch, errors this soon still belong to the old key */
    private const val LATE_ERROR_MS = 8_000L
    /** two switches for a full key are at least this far apart */
    private const val SWITCH_GAP_MS = 30_000L

    /** the model a key is tried with: the one the provider using this pool is set to */
    @Volatile var probeModel = ""

    private val health = KiloKeyHealthService { probeModel }
    private val budget = KiloBudget()
    private val target = UnitTarget()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val picking = Mutex()
    private val startedAt = System.currentTimeMillis()

    @Volatile override var isPaused = false; private set
    /** label of the key requests go to now */
    @Volatile private var active: String? = null
    @Volatile private var switchedAt = 0L
    @Volatile private var auditedAt = 0L
    private var retry: Job? = null

    /** the operator's switch: a file named "norotate" in the state directory */
    private val rotationIsOff: Boolean get() = File(Settings.STATE_DIRECTORY, "norotate").exists()

    // ---- what the daemon asks of a limit ----

    override suspend fun initialize() {
        health.refresh()
        KiloUsageRepository.load(budget::restore)
        pick()
        if (!Settings.SHADOW) scope.launch { delay(30_000); EventBus.emit(DaemonEvent.ModelsChanged) }
    }

    override fun isOut(activeWorkers: Int) = isPaused

    override fun capacity(maximum: Int): Int = target.current.coerceAtMost(maximum)

    override fun note(): String {
        if (isPaused) return "every key is cooling, re-probing"
        val served = active?.let { budget.served(it, System.currentTimeMillis()) } ?: 0
        return "${health.usableCount()} keys, ${target.perUnitHour} requests per unit an hour: ${target.current} units; " +
            "${active ?: "?"} has served $served"
    }

    override fun accountSummary(): JsonObject = jsonOf("paused" to isPaused, "keys" to health.report())

    override suspend fun maintain(activeWorkers: Int, maximum: Int) {
        if (System.currentTimeMillis() - auditedAt > AUDIT_EVERY_MS) {
            audit(if (Settings.SHADOW) "periodic (shadow)" else "periodic")
        }
        retarget(activeWorkers, maximum)
    }

    // ---- counting requests ----

    /** one model request went out on the active key; leave the key before its limit, so nothing has to fail first */
    override fun onModelRequest(fromWorker: Boolean) {
        target.request(fromWorker)
        val current = active ?: return
        val now = System.currentTimeMillis()
        budget.record(current, now)

        val isFull = budget.room(current, now) == 0
        val mayMove = !isPaused && now - switchedAt > SWITCH_GAP_MS && !rotationIsOff
        if (isFull && mayMove && health.labels.any { it != current && budget.room(it, now) >= MIN_ROOM }) {
            switchedAt = now
            Logger.say("KEY $current has served ${budget.served(current, now)} requests this hour: switching before its limit")
            scope.launch { pick(leaving = current) }
        }
    }

    /** set how many units may run, given how many do */
    private fun retarget(units: Int, maximum: Int) {
        val before = target.current
        val after = target.update(System.currentTimeMillis(), units, health.usableCount(), budget.perKey, maximum)
        if (after != before) Logger.say("KILO units $before -> $after (${note()})")
    }

    // ---- switching ----

    /** a request was refused for quota or rate */
    override suspend fun onLimitReached(reason: String, force: Boolean) {
        if (rotationIsOff) return
        if (!force && System.currentTimeMillis() - switchedAt < LATE_ERROR_MS) return
        val current = health.refresh().active?.label ?: return
        val now = System.currentTimeMillis()

        // with many units, late errors of the previous key arrive after the switch: a key with room that still answers is kept
        if (!force && budget.room(current, now) >= MIN_ROOM && stillAnswers(current)) return

        // refused early although this key was rested (known only after an hour of counting): the limit is not the key's, so fewer units
        if (now - startedAt > KiloBudget.HOUR_MS && budget.served(current, now) < MIN_ROOM) target.backoff(now)

        budget.limit(current, now)
        Logger.say("KEY $current hit the limit ($reason): probe for a working key (running units are not interrupted)")
        pick(leaving = current)
    }

    private suspend fun stillAnswers(label: String): Boolean {
        val key = health[label] ?: return false
        val status = health.probe(key)
        return KeyProbe.answered(status) || status == KeyProbe.SLOW
    }

    /** try the keys, most room first (the one being left last), and use the first that answers or is only slow and has room */
    private suspend fun pick(leaving: String? = null) {
        if (!picking.tryLock()) return
        try {
            health.refresh()
            val others = budget.order(health.labels.filter { it != leaving }, System.currentTimeMillis())
            val order = others + listOfNotNull(leaving?.takeIf { it in health.labels })
            for (key in order.mapNotNull { health[it] }) {
                val status = health.probe(key)
                val isSlowWithRoom = status == KeyProbe.SLOW && budget.room(key.label, System.currentTimeMillis()) >= MIN_ROOM
                if (KeyProbe.answered(status) || isSlowWithRoom) {
                    use(key, status)
                    return
                }
                key.fails++
                key.coolUntil = System.currentTimeMillis() + FAILED_KEY_COOL_MS
            }
            pause()
        } finally {
            picking.unlock()
        }
    }

    private suspend fun use(key: KiloKeyHealthService.Key, status: Int) {
        key.fails = 0
        key.coolUntil = 0
        if (!Settings.SHADOW) KiloAccountService.activate(key.id)
        active = key.label
        saveUsage()
        switchedAt = System.currentTimeMillis()
        val wasPaused = isPaused
        isPaused = false

        Logger.say("KEY active ${key.label} (${if (status == KeyProbe.SLOW) "slow to answer, has room" else "probe ok"})")
        EventBus.emit(DaemonEvent.KeyRotated(key.label))
        if (wasPaused) EventBus.emit(DaemonEvent.KeysRecovered)
    }

    private fun pause() {
        isPaused = true
        retry?.cancel()
        retry = scope.launch {
            delay(RETRY_MS)
            retry = null
            pick()
        }
        Logger.say("ALL KEYS COOLING: every key failed a real probe, units paused, re-probing every ${RETRY_MS / 1000} s")
        EventBus.emit(DaemonEvent.KeysExhausted)
    }

    // ---- the regular audit ----

    /** try every key, and move off the active one when it is bad */
    private suspend fun audit(reason: String) {
        auditedAt = System.currentTimeMillis()
        val list = health.refresh()
        active = list.active?.label ?: active      // a switch made outside the daemon is picked up here
        saveUsage()

        val results = health.probeAll(list)
        val summary = results.joinToString(" ") { it.label + if (it.ok) ":ok" else ":${it.status}" }
        Logger.log("key audit ($reason): $summary")
        KiloAuditRepository.save(reason, list.activeId, results)

        if (results.none { it.ok }) {
            Logger.say("WATCHDOG ALL KEYS DOWN $summary")
            return
        }
        val inUse = results.find { it.id == list.activeId } ?: return
        if (!inUse.ok && inUse.status != KeyProbe.SLOW && !isPaused) onLimitReached("audit: active key failed", force = true)
    }

    private fun saveUsage() {
        if (!Settings.SHADOW) KiloUsageRepository.save(budget.export())
    }
}
