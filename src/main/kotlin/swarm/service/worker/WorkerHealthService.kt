package swarm.service.worker

import swarm.client.opencode.OpenCodeSessionClient
import kotlinx.coroutines.sync.Mutex
import swarm.model.worker.Worker
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.repository.worker.WorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.support.Logger
import swarm.support.Settings

/**
 * Looking after workers: the regular comparison with the real sessions, stalls, and failed turns.
 */
class WorkerHealthService(
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val turns: WorkerTurnService,
    private val providers: ProviderRegistry,
) {
    private val reconciling = Mutex()
    private val budget = JobBudgetService()

    // ---- the regular check (every 30 s) ----

    /** compare every worker with its real session and repair: this catches stalls, ghosts and missed events */
    suspend fun reconcile() {
        if (!reconciling.tryLock()) return
        try {
            for (worker in workers.live()) check(worker)
        } finally {
            reconciling.unlock()
        }
    }

    private suspend fun check(worker: Worker) {
        if (worker.done) return
        if (ProjectFileRepository.isDone(worker.progressFile)) {
            Logger.log(worker.name, "reconcile: file is DONE")
            turns.continueLater(worker, "reconcile")
            return
        }
        countWorkedTime(worker)
        if (worker.lock.isLocked) return
        if (giveUpIfOverBudget(worker)) return

        val answer = runCatching { OpenCodeSessionClient.session(worker.id) }
        if (answer.isFailure) return   // opencode did not answer: decide nothing
        val session = answer.getOrNull()
        if (session == null) {
            lifecycle.retire(worker, "reconcile: session gone", archive = false)
            return
        }
        if (session.archived && !session.generating) {
            lifecycle.retire(worker, "reconcile: session archived outside the daemon", archive = false)
            return
        }
        if (session.generating != worker.running) {
            Logger.log(worker.name, "reconcile: running flag ${worker.running} -> ${session.generating}")
        }
        worker.running = session.generating
        if (session.generating) kickIfStalled(worker) else resumeIfIdle(worker)
    }

    private fun resumeIfIdle(worker: Worker) {
        val now = System.currentTimeMillis()
        val ready = now >= worker.retryNotBefore && now - worker.lastSendAt > Settings.MIN_GAP_MS
        if (!worker.stopping && ready) turns.continueLater(worker, "reconcile: idle")
    }

    // ---- jobs that take too long ----

    private fun countWorkedTime(worker: Worker) {
        val now = System.currentTimeMillis()
        if (providers.providerOf(worker.name).limit.isPaused) worker.pausedMs += now - worker.lookedAt
        worker.lookedAt = now
        if (!Settings.SHADOW) WorkerRepository.saveWorked(worker.id, worker.workedMs(now))
    }

    private suspend fun giveUpIfOverBudget(worker: Worker): Boolean {
        val why = budget.exceeded(worker) ?: return false
        if (Settings.SHADOW) {
            Logger.note("would", worker.name, why)
            return false
        }
        ProjectFileRepository.park(worker.name, worker.progressFile)
        lifecycle.retire(worker, why)
        return true
    }

    // ---- stalls ----

    private suspend fun kickIfStalled(worker: Worker) {
        val provider = providers.providerOf(worker.name)
        val allowance = StallDetectionService.allowanceFor(worker, provider) ?: return
        if (provider.limit.isPaused || worker.stopping) return

        // model activity, or the progress file written by a tool call
        val lastSignOfLife = maxOf(worker.activity.lastActivityAt, ProjectFileRepository.mtime(worker.progressFile))
        val silence = System.currentTimeMillis() - lastSignOfLife
        if (silence <= allowance.maxSilenceMs) return

        val kicks = ++worker.stallKicks
        Logger.note("STALL", worker.name, "[${allowance.doing}] silent ${silence / 1000}s, limit ${allowance.maxSilenceMs / 1000}s (kick $kicks)")
        worker.activity.lastActivityAt = System.currentTimeMillis()
        adviseSmallerSteps(worker, allowance)
        if (kicks >= STALL_KICKS_BEFORE_REPLACING) {
            lifecycle.replaceSession(worker, "stalled $kicks times")
            return
        }
        lifecycle.stop(worker)
        turns.continueLater(worker, "stall")
    }

    /** "continue" alone makes the model produce the same long reply again and get cut again */
    private fun adviseSmallerSteps(worker: Worker, allowance: Allowance) {
        val cutOff = allowance.doing == StallDetectionService.SILENT_AFTER_OUTPUT || allowance.doing == StallDetectionService.WRITING_TOOL_CALL
        if (cutOff) worker.stallAdvice = SMALL_STEPS_ADVICE
    }

    // ---- failed turns ----

    /** replace the session after too many failures in a row, otherwise back off and go on */
    fun onTurnFailed(worker: Worker, errorType: String, isQuota: Boolean, isProviderOutage: Boolean) {
        val failures = ++worker.failuresInARow
        if (failures >= Settings.FAILURES_BEFORE_REPLACING && !isQuota && !isProviderOutage) {
            turns.replaceLater(worker, "$failures failed executions in a row ($errorType)")
            return
        }
        // exponential backoff, so a failing provider is not hammered
        val paced = providers.providerOf(worker.name).pacesRequests
        val backoff = if (paced && !isQuota) 2_000L else minOf(120_000L, 5000L shl minOf(failures - 1, 5))
        worker.retryNotBefore = System.currentTimeMillis() + backoff
        turns.continueLater(worker, "failed")
        turns.continueIdleWorkers("slot free")
    }

    private companion object {
        const val STALL_KICKS_BEFORE_REPLACING = 3
        const val SMALL_STEPS_ADVICE =
            " Your last reply was cut off before it arrived, probably one very large tool call. Work in small pieces: " +
                "create a file with at most 120 lines, then add the rest with further edit calls of at most 120 lines each."
    }
}
