package swarm.service.worker

import swarm.client.opencode.OpenCodeSessionClient
import swarm.support.ShadowMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import swarm.model.event.DaemonEvent
import swarm.model.job.QueuedJob
import swarm.model.provider.OpenCodeProvider
import swarm.model.worker.Worker
import swarm.repository.journal.JournalRepository
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.repository.worker.WorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.session.UnattendedReplyService
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.pyDetached

/**
 * Starting, stopping and ending workers.
 *
 * Every interruption is stop-then-send: interrupt, wait until the session really stopped, only then prompt, because a
 * prompt to a busy session only queues.
 */
class WorkerLifecycleService(
    private val workers: LiveWorkerRepository,
    private val providers: ProviderRegistry,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ---- starting ----

    /** take over the sessions that were running before the daemon restarted; rows are session id, job name, file */
    suspend fun adopt(rows: List<Triple<String, String, String>>) {
        for ((sessionId, jobName, path) in rows) {
            val progressFile = File(path)
            if (ProjectFileRepository.isDone(progressFile)) continue
            val session = runCatching { OpenCodeSessionClient.session(sessionId) }.getOrNull() ?: continue
            if (session.archived && !session.generating) continue
            val startedAt = System.currentTimeMillis() - WorkerRepository.workedMs(sessionId)
            workers.add(Worker(sessionId, jobName, progressFile, startedAt)).running = session.generating
        }
        Logger.log("adopted", workers.all().size, "units")
        cancelOpenQuestions()
    }

    private suspend fun cancelOpenQuestions() {
        for (worker in workers.live()) {
            runCatching {
                for ((formId, title) in OpenCodeSessionClient.forms(worker.id)) {
                    UnattendedReplyService.cancelForm(worker.id, formId, title)
                }
            }
        }
    }

    /** start a queued job in its prepared session */
    suspend fun start(job: QueuedJob) {
        ProjectFileRepository.archivePrevOutput(job.name, File(job.file))
        val older = workers.live().filter { it.name == job.name && it.id != job.id }
        for (worker in older) retire(worker, "replaced by a queued session of the same item")

        val worker = workers.add(Worker(job.id, job.name, File(job.file)))
        markSending(worker)
        ShadowMode.act("prompt ${job.id}") { OpenCodeSessionClient.prompt(job.id, File(job.promptFile).readText()) }
        EventBus.emit(DaemonEvent.UnitStarted(job.name))
    }

    // ---- sending and stopping ----

    /** prompt a worker, respecting the provider's pacing */
    suspend fun send(worker: Worker, text: String) {
        providers.providerOf(worker.name).waitForSendSlot()
        markSending(worker)
        ShadowMode.act("prompt ${worker.id}") { OpenCodeSessionClient.prompt(worker.id, text) }
    }

    private fun markSending(worker: Worker) {
        worker.running = true
        worker.lastSendAt = System.currentTimeMillis()
    }

    /** interrupt and wait until the session has really stopped */
    suspend fun stop(worker: Worker) {
        if (Settings.SHADOW) {
            JournalRepository.add("would", "", "stop ${worker.id}")
            return
        }
        worker.stopping = true
        runCatching { OpenCodeSessionClient.interrupt(worker.id) }
        for (second in 1..12) {
            delay(1000)
            val session = runCatching { OpenCodeSessionClient.session(worker.id) }.getOrNull()
            if (session == null || !session.generating) break
        }
        worker.running = false
        expectNoMoreInterrupts(worker, afterMs = 3000)
    }

    suspend fun interruptDefaultProviderWorkers() {
        for (worker in workers.live().filter { providers.isOnDefault(it.name) }) {
            worker.stopping = true
            ShadowMode.act("interrupt ${worker.id}") { OpenCodeSessionClient.interrupt(worker.id) }
            worker.running = false
            expectNoMoreInterrupts(worker, afterMs = 5000)
        }
        delay(2500)
        Logger.log("interrupted all unit chats")
    }

    /** the "interrupted" event of our own interrupt arrives a little later */
    private fun expectNoMoreInterrupts(worker: Worker, afterMs: Long) {
        scope.launch {
            delay(afterMs)
            worker.stopping = false
        }
    }

    // ---- ending ----

    /** the job is complete: record it, have the report triaged, archive the session a little later */
    fun finish(worker: Worker) {
        markEnded(worker, "done")
        Logger.say(worker.name, worker.id, "DONE (file says complete)")
        if (!Settings.SHADOW) pyDetached("tools/triage.py", worker.name)
        scope.launch {
            delay(30_000)
            archive(worker)
            workers.remove(worker)
        }
        EventBus.emit(DaemonEvent.UnitFinished(worker.name))
    }

    /** drop a worker. The progress file stays, so the job can queue again. */
    suspend fun retire(worker: Worker, why: String, archive: Boolean = true) {
        if (worker.done) return
        markEnded(worker, "retired")
        Logger.note("RETIRED", worker.name, why)
        if (archive) {
            ShadowMode.act("interrupt ${worker.id}") { OpenCodeSessionClient.interrupt(worker.id) }
            delay(1500)
            archive(worker)
        }
        workers.remove(worker)
        EventBus.emit(DaemonEvent.UnitFinished(worker.name))
    }

    private fun markEnded(worker: Worker, state: String) {
        worker.done = true
        worker.running = false
        WorkerRepository.setState(worker.id, state)
    }

    private suspend fun archive(worker: Worker) {
        runCatching { ShadowMode.act("archive ${worker.id}") { OpenCodeSessionClient.setArchived(worker.id, true) } }
    }

    /** a provider holds at most its maximum: retire the extra workers that have progressed least */
    suspend fun retireOverCapacity(provider: OpenCodeProvider) {
        val onProvider = workers.live().filter { providers.providerOf(it.name) === provider }
        val extra = onProvider.size - provider.maximum
        if (extra <= 0) return
        for (worker in onProvider.sortedBy { it.progressFile.length() }.take(extra)) {
            retire(worker, "the ${provider.id} provider holds ${provider.maximum} units, this one had progressed least")
        }
    }

    // ---- replacing the session ----

    /** a fresh session for the same job: the progress file and the sources already written carry the state */
    suspend fun replaceSession(worker: Worker, why: String) {
        if (worker.done) return
        val used = workers.replacementCount(worker.name)
        if (used >= Settings.MAX_REPLACEMENTS) {
            retire(worker, "rotation budget used (${Settings.MAX_REPLACEMENTS}/6h), last reason: $why")
            return
        }
        workers.recordReplacement(worker.name)
        Logger.note("ROTATE", worker.name, "$why: fresh session (${used + 1}/${Settings.MAX_REPLACEMENTS}), the progress file carries the state")
        if (Settings.SHADOW) return

        val prompt = runCatching { File(Settings.PROGRESS_DIRECTORY, "_p_${worker.name}.txt").readText() }.getOrDefault("")
        if (prompt.isEmpty()) {
            retire(worker, "rotate: no prompt file to restart from, retiring ($why)")
            return
        }
        val sessionId = try {
            OpenCodeSessionClient.create(worker.name, providers.modelFor(worker.name))
        } catch (e: Exception) {
            Logger.log(worker.name, "rotate: create failed", e.toString().take(100))
            return
        }
        discard(worker)

        val successor = workers.add(Worker(sessionId, worker.name, worker.progressFile, worker.startedAt))
        successor.pausedMs = worker.pausedMs
        markSending(successor)
        OpenCodeSessionClient.prompt(sessionId, prompt + continuation(worker, why))
        EventBus.emit(DaemonEvent.UnitStarted(worker.name))
    }

    /** end the old session without announcing the job as finished */
    private suspend fun discard(worker: Worker) {
        markEnded(worker, "retired")
        workers.remove(worker)
        runCatching { OpenCodeSessionClient.interrupt(worker.id) }
        scope.launch {
            delay(2000)
            runCatching { OpenCodeSessionClient.setArchived(worker.id, true) }
        }
    }

    private fun continuation(worker: Worker, why: String) =
        "\nCONTINUATION: an earlier session of this unit was replaced ($why). Do NOT start over: your progress file " +
            "${worker.progressFile.path} and the source files already written hold the state. Read the progress file " +
            "(## NEXT), check the source files it names, and continue exactly where it stops. ${Settings.RULES}"
}
