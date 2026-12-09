package swarm.service.worker

import java.util.concurrent.ConcurrentHashMap
import swarm.model.worker.Worker
import swarm.repository.project.ProjectFileRepository
import swarm.support.Settings

/**
 * How much one run of a job may cost. A worker that keeps trying the same thing is never silent and never fails a turn,
 * so the stall and failure rules do not see it; these limits do.
 */
class JobBudgetService {
    /** behaviour failures the job already had when this run was first looked at */
    private val earlierFailures = ConcurrentHashMap<String, Int>()

    /** why this run must be given up, or null while it is within its budget */
    fun exceeded(worker: Worker): String? {
        val total = ProjectFileRepository.behaviourFailures(worker.name)
        val earlier = earlierFailures.getOrPut("${worker.name} ${worker.startedAt}") { total }
        return reason(worker.workedMs(System.currentTimeMillis()), total - earlier)
    }

    companion object {
        fun reason(
            runningMs: Long,
            behaviourFailures: Int,
            maxMs: Long = Settings.MAX_JOB_MS,
            maxFailures: Int = Settings.MAX_BEHAVIOUR_FAILURES,
        ): String? = when {
            maxFailures > 0 && behaviourFailures >= maxFailures -> "gave up: $behaviourFailures failed behaviour checks in one run"
            maxMs > 0 && runningMs >= maxMs -> "gave up: not finished after ${runningMs / 60_000} min"
            else -> null
        }
    }
}
