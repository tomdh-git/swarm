package swarm.model.provider

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import swarm.model.opencode.ModelRef
import swarm.service.provider.limit.Limit

/** A provider whose workers are opencode sessions. Most need only an entry in providers.json. */
class OpenCodeProvider(settings: ProviderSettings, val limit: Limit) : Provider {
    override val id = settings.id
    override val label = settings.label
    override val title = settings.title
    val model = ModelRef(settings.model, settings.openCodeProvider, settings.variant)
    val maximum = settings.maximum
    val stallMs = settings.stallMs
    /** a session over this many tokens is replaced; the progress file carries the state */
    val maxContextTokens = settings.maxContextTokens
    private val staggerMs = settings.staggerMs
    private val trialModel = settings.trialModel?.let { ModelRef(it, settings.openCodeProvider, settings.trialVariant) }
    private val trialPercent = settings.trialPercent

    /** workers allowed right now */
    val capacity: Int get() = limit.capacity(maximum)
    val pacesRequests: Boolean get() = limit.pacesRequests

    fun modelFor(job: String): ModelRef = if (isInTrial(job)) trialModel!! else model

    /** which side of a model trial the job is on, for the journal */
    fun trialArm(job: String): String = if (isInTrial(job)) "$id-ab" else id

    private fun isInTrial(job: String) =
        trialModel != null && WHOLE_FUNCTION_JOB.matches(job) && Math.floorMod(job.hashCode(), 100) < trialPercent

    private val sendLock = Mutex()
    private var lastSend = 0L

    /** sessions starting at the same instant read as a burst, which providers answer with 429: space them out */
    suspend fun waitForSendSlot() {
        if (staggerMs <= 0) return
        sendLock.withLock {
            val wait = lastSend + staggerMs - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastSend = System.currentTimeMillis()
        }
    }

    override fun status(activeWorkers: Int) = ProviderStatus(
        id = id,
        label = label,
        title = title,
        state = when {
            maximum == 0 -> ProviderState.OFF
            limit.isOut(activeWorkers) -> ProviderState.OUT
            else -> ProviderState.OK
        },
        running = activeWorkers,
        target = capacity,
        maximum = maximum,
        model = model.id,
        note = limit.note(),
        resetAt = limit.resetAt,
    )

    private companion object {
        val WHOLE_FUNCTION_JOB = Regex("^U-EX[0-9][.][0-9a-f]+$")
    }
}
