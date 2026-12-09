package swarm.repository.worker

import java.util.concurrent.ConcurrentHashMap
import swarm.model.worker.Worker

/** The workers the daemon is running now, in memory, and how often each job's session was replaced. */
class LiveWorkerRepository {
    private val bySessionId = ConcurrentHashMap<String, Worker>()
    private val replacements = ConcurrentHashMap<String, MutableList<Long>>()

    /** everything still held, including finished workers waiting to be archived */
    fun all(): Collection<Worker> = bySessionId.values

    fun live(): List<Worker> = bySessionId.values.filter { !it.done }

    fun find(sessionId: String): Worker? = bySessionId[sessionId]

    fun has(sessionId: String): Boolean = bySessionId.containsKey(sessionId)

    fun add(worker: Worker): Worker {
        bySessionId[worker.id] = worker
        WorkerRepository.saveRunning(worker.id, worker.name, worker.progressFile.path, worker.startedAt)
        return worker
    }

    fun remove(worker: Worker) {
        bySessionId.remove(worker.id)
    }

    fun replacementCount(jobName: String): Int {
        val oldest = System.currentTimeMillis() - REPLACEMENT_WINDOW_MS
        return replacements[jobName].orEmpty().count { it > oldest }
    }

    fun recordReplacement(jobName: String) {
        replacements.getOrPut(jobName) { mutableListOf() }.add(System.currentTimeMillis())
    }

    private companion object {
        const val REPLACEMENT_WINDOW_MS = 6 * 3600_000L
    }
}
