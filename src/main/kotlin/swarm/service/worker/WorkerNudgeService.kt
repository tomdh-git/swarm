package swarm.service.worker

import swarm.client.opencode.OpenCodeSessionClient
import swarm.model.worker.Worker
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.support.Logger
import swarm.support.Settings

/** What a person (or the orchestrating tools) can tell running workers. */
class WorkerNudgeService(
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val turns: WorkerTurnService,
    private val providers: ProviderRegistry,
) {
    /** a message to one worker, or to all with the name ALL; `!retry` and `!restart` are commands */
    suspend fun nudge(jobName: String, text: String) {
        val match = Regex("^!(retry|restart)(?!\\w)\\s*").find(text)
        val command = match?.groupValues?.get(1)
        val message = if (match != null) text.removeRange(match.range) else text

        val targets = workers.live().filter { jobName == "ALL" || it.name == jobName }
        if (targets.isEmpty()) {
            saveAsHint(jobName, message)
            return
        }
        for (worker in targets) deliver(worker, command, message)
    }

    private suspend fun deliver(worker: Worker, command: String?, message: String) {
        resetCounters(worker)
        worker.automaticContinues = 0
        worker.lastSendAt = 0
        try {
            val session = OpenCodeSessionClient.session(worker.id)
            if (session != null && session.generating) lifecycle.stop(worker)   // a busy session only queues messages

            val justRestart = command == "restart" || (command == "retry" && message.isEmpty())
            if (justRestart) {
                turns.continueLater(worker, "nudge $command")
            } else {
                lifecycle.send(worker, "ORCHESTRATOR NUDGE (read, apply, continue the unit): $message ${Settings.RULES}")
            }
            Logger.note("NUDGE", worker.name, "${command ?: "message"}: ${message.take(100)}")
        } catch (e: Exception) {
            Logger.log(worker.name, "nudge failed", e.toString().take(100))
        }
    }

    /** the job is not running: its next worker gets the message */
    private fun saveAsHint(jobName: String, text: String) {
        try {
            val hint = ProjectFileRepository.hintFile(jobName)
            hint.parentFile.mkdirs()
            hint.appendText((if (hint.exists()) "\n" else "") + text)
            Logger.note("NUDGE", jobName, "unit not running: saved as hint")
        } catch (e: Exception) {
            Logger.log("nudge hint failed", e.toString().take(80))
        }
    }

    fun resetCounters() {
        for (worker in workers.live()) resetCounters(worker)
    }

    private fun resetCounters(worker: Worker) {
        worker.sendsWithoutProgress = 0
        worker.failuresInARow = 0
        worker.retryNotBefore = 0
        worker.stallKicks = 0
    }

    /** the account changed, so earlier failures say nothing about the next try */
    fun forgetFailures() {
        for (worker in workers.live()) {
            worker.sendsWithoutProgress = 0
            worker.failuresInARow = 0
            if (!providers.providerOf(worker.name).pacesRequests) worker.retryNotBefore = 0
        }
    }
}
