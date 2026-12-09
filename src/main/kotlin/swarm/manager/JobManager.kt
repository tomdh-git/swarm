package swarm.manager

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import swarm.model.event.DaemonEvent
import swarm.model.job.QueuedJob
import swarm.repository.job.QueueRepository
import swarm.service.job.JobQueueService
import swarm.service.job.JobStartService
import swarm.service.review.ReviewWatchService

/** Which job runs next. It wakes on daemon events; the services in service/job do the work. */
class JobManager(
    private val jobStart: JobStartService,
    private val queueFill: JobQueueService,
    private val reviewWatch: ReviewWatchService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val isReady: Boolean get() = jobStart.isReady

    /** call once, after the running workers have been adopted */
    fun allowStarting() {
        jobStart.isReady = true
        reviewWatch.watch()
    }

    // ---- the queue ----

    fun queued(): List<QueuedJob> = QueueRepository.findAll()

    suspend fun fillQueue() = queueFill.fillQueue()

    suspend fun startQueuedJobs() = jobStart.startQueuedJobs()

    fun dropQueued(jobName: String) = jobStart.dropQueued(jobName)

    suspend fun claimJob(take: (String) -> Unit): String? = queueFill.claimJob(take)

    fun triageUnreviewedReports() = reviewWatch.triageUnreviewedReports()

    // ---- events ----

    fun onDaemonEvent(event: DaemonEvent) {
        when (event) {
            // not QueueChanged: filling and starting emit that one, so listening to it loops forever
            is DaemonEvent.UnitStarted, DaemonEvent.ReviewRecorded -> scope.launch { fillQueue() }
            DaemonEvent.KeysRecovered, is DaemonEvent.KeyRotated -> scope.launch { startQueuedJobs() }
            DaemonEvent.ModelsChanged -> scope.launch { jobStart.applyAssignedModels() }
            is DaemonEvent.ProviderClosed -> scope.launch { jobStart.moveToDefaultProvider(event.providerId) }
            else -> {}
        }
    }
}
