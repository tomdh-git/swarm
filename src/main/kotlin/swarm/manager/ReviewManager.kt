package swarm.manager

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import swarm.model.event.DaemonEvent
import swarm.model.review.TickReport
import swarm.repository.checklist.ChecklistRepository
import swarm.service.job.JobPromptService
import swarm.service.review.ReportJudgementService
import swarm.service.review.ReviewPassService
import swarm.service.review.TickService
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings

/** Whether finished work counts: judging reports, ticking the checklist, reopening what does not work. */
class ReviewManager(
    private val ticks: TickService,
    private val passes: ReviewPassService,
    private val reportJudge: ReportJudgementService,
    private val workerManager: WorkerManager,
    private val jobManager: JobManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val passing = Mutex()

    val isPassRunning: Boolean get() = passing.isLocked

    @Volatile
    var lastReport: TickReport? = null
        private set

    // ---- a finished job ----

    fun onDaemonEvent(event: DaemonEvent) {
        if (event is DaemonEvent.UnitFinished) scope.launch { onJobFinished(event.name) }
    }

    /** judge the report, refill the free slot, then tick the item if it passes */
    private suspend fun onJobFinished(jobName: String) {
        val itemId = jobName.removePrefix("U-E")
        if (!Settings.SHADOW && JobPromptService.isWholeFunction(itemId)) {
            runCatching { Logger.log("finish", itemId, reportJudge.run(itemId).line.take(160)) }
                .onFailure { Logger.log("finish failed", itemId, it.toString().take(160)) }
        }
        jobManager.startQueuedJobs()
        jobManager.fillQueue()
        if (!Settings.SHADOW && Settings.AUTO_TICK && jobName.startsWith("U-E")) {
            runCatching { ticks.tickOne(itemId) }
                .onFailure { Logger.log("tick failed", itemId, it.toString().take(160)) }
        }
    }

    // ---- a pass over everything ----

    suspend fun pass(asked: Boolean): TickReport = passing.withLock {
        var report = passes.run(asked)
        if (asked && passes.hasEmptySlots()) report = restartEmptySlots(report)
        lastReport = report
        if (!asked && report.lines.isNotEmpty()) Logger.say("TICK pass:", report.lines.joinToString(" ; ").take(600))
        report
    }

    private suspend fun restartEmptySlots(report: TickReport): TickReport {
        val running = passes.busyJobs().size
        workerManager.resetCounters()
        workerManager.reconcile()
        jobManager.startQueuedJobs()
        return report.copy(lines = report.lines + "kicked daemon (only $running running)")
    }

    // ---- operator ----

    suspend fun reopen(itemId: String, why: String): Boolean = ticks.reopen(itemId, why)

    /** record reviews and recompute the checklist's status block; returns its summary line */
    suspend fun recordReviews(note: String?, reviewed: List<String>): String {
        val line = ChecklistRepository.update(note, reviewed)
        if (reviewed.isNotEmpty()) EventBus.emit(DaemonEvent.ReviewRecorded)
        return line
    }
}
