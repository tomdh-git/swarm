package swarm.service.job

import swarm.client.opencode.OpenCodeSessionClient
import swarm.support.ShadowMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import swarm.model.event.DaemonEvent
import swarm.model.job.QueuedJob
import swarm.model.provider.OpenCodeProvider
import swarm.repository.job.QueueRepository
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.provider.commandline.CommandLineWorkerService
import swarm.service.worker.WorkerLifecycleService
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings

/** Moving jobs from the front of the queue into free slots, and keeping each session on the right model. */
class JobStartService(
    private val providers: ProviderRegistry,
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val commandLine: CommandLineWorkerService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val starting = Mutex()
    @Volatile private var startAgain = false

    /** false until the running workers are adopted; starting earlier would start every queued job a second time */
    @Volatile var isReady = false

    // ---- starting ----

    suspend fun startQueuedJobs() {
        if (Settings.SHADOW || !isReady) return
        if (!starting.tryLock()) {
            startAgain = true
            return
        }
        try {
            while (startNextJob()) continue
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Logger.log("pump error", e.toString().take(120))
        } finally {
            starting.unlock()
            if (startAgain) {
                startAgain = false
                scope.launch { startQueuedJobs() }
            }
        }
    }

    /** false when there is no free slot or nothing queued */
    private suspend fun startNextJob(): Boolean {
        prepareProviders()
        val provider = providerWithFreeSlot() ?: return false
        val job = QueueRepository.takeFirst() ?: return false
        if (dropIfStale(job)) return true

        providers.assign(job.name, provider)
        switchToAssignedModel(job.id, job.name, why = null)
        lifecycle.start(job)
        Logger.say("STARTED ${job.name} from queue (${QueueRepository.findAll().size} left)")
        EventBus.emit(DaemonEvent.QueueChanged)
        return true
    }

    private suspend fun prepareProviders() {
        for (provider in providers.all) provider.limit.startBackgroundWork()
        for (provider in providers.all.drop(1)) {
            if (provider.maximum > 0) lifecycle.retireOverCapacity(provider)
        }
    }

    /** the first provider with room takes the next job: the default one, then in configured order */
    private fun providerWithFreeSlot(): OpenCodeProvider? =
        providers.all.firstOrNull { !it.limit.isPaused && runningOn(it) < it.capacity }

    fun runningOn(provider: OpenCodeProvider): Int =
        workers.live().count { providers.providerOf(it.name) === provider }

    /** a queued job can have gone stale while it waited */
    private fun dropIfStale(job: QueuedJob): Boolean {
        // adopted from another controller: starting it again re-prompts it and archives its output file
        if (workers.has(job.id)) {
            Logger.log("queue entry dropped, session already a live unit:", job.name)
            return true
        }
        val reason = when {
            job.name !in ProjectFileRepository.openItems() -> "checklist item already ticked"
            job.name in commandLine.names() -> "an external worker has the item"
            workers.live().any { it.name == job.name && it.id != job.id } -> "unit already running"
            else -> return false
        }
        Logger.log("queue entry dropped, $reason:", job.name)
        archiveLater(job.id)
        return true
    }

    // ---- changing what is queued or running ----

    fun dropQueued(jobName: String) {
        for (job in QueueRepository.remove(jobName)) {
            Logger.note("QUEUE", job.name, "dropped")
            EventBus.emit(DaemonEvent.QueueChanged)
            archiveLater(job.id)
        }
    }

    fun archiveLater(sessionId: String) {
        scope.launch {
            runCatching { ShadowMode.act("archive $sessionId") { OpenCodeSessionClient.setArchived(sessionId, true) } }
        }
    }

    /** move every running and queued session to the model its job maps to now */
    suspend fun applyAssignedModels() {
        val sessions = workers.live().map { it.id to it.name } + QueueRepository.findAll().map { it.id to it.name }
        for ((sessionId, jobName) in sessions) switchToAssignedModel(sessionId, jobName, why = "remodel")
    }

    /** a provider ran out of accounts: its running workers finish on the default provider */
    suspend fun moveToDefaultProvider(providerId: String) {
        for (worker in workers.live().filter { providers.providerOf(it.name).id == providerId }) {
            providers.assign(worker.name, providers.default)
            switchToAssignedModel(worker.id, worker.name, why = "$providerId closed")
        }
        EventBus.emit(DaemonEvent.KeysRecovered)
    }

    private suspend fun switchToAssignedModel(sessionId: String, jobName: String, why: String?) {
        runCatching {
            val model = providers.modelFor(jobName)
            ShadowMode.act("switchModel $sessionId") { OpenCodeSessionClient.switchModel(sessionId, model) }
            val reason = why?.let { "$it -> " } ?: (providers.armOf(jobName) + " ")
            Logger.note("ARM", jobName, reason + model.id)
        }.onFailure { Logger.log(jobName, "remodel failed", it.toString().take(100)) }
    }
}
