package swarm.service.worker

import swarm.client.opencode.OpenCodeSessionClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import swarm.model.opencode.Message
import swarm.model.opencode.Role
import swarm.model.opencode.Session
import swarm.model.worker.Worker
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.support.Logger
import swarm.support.Settings

/** What to do when a worker's turn ends: finish it, replace it, answer it, or tell it to go on. */
class WorkerTurnService(
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val providers: ProviderRegistry,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun continueIdleWorkers(why: String) {
        for (worker in workers.live()) {
            if (!worker.running) continueLater(worker, why)
        }
    }

    fun continueLater(worker: Worker, why: String, delayMs: Long = 0) {
        scope.launch {
            delay(delayMs)
            continueWorker(worker, why)
        }
    }

    fun replaceLater(worker: Worker, why: String) {
        scope.launch { lifecycle.replaceSession(worker, why) }
    }

    suspend fun continueWorker(worker: Worker, why: String) {
        if (worker.done) return
        if (ProjectFileRepository.isDone(worker.progressFile)) {
            finishIfAccepted(worker)
            return
        }
        if (providers.providerOf(worker.name).limit.isPaused) {
            Logger.log(worker.name, "paused: keys cooling")
            return
        }
        oneAtATime(worker) { decide(worker, why) }
    }

    private suspend fun finishIfAccepted(worker: Worker) {
        if (!CoverageCheckService.accepts(worker) { lifecycle.send(worker, it) }) return
        if (!worker.done) lifecycle.finish(worker)
    }

    /** only one decision per worker runs; a request that arrives meanwhile is repeated afterwards */
    private suspend fun oneAtATime(worker: Worker, decision: suspend () -> Unit) {
        if (!worker.lock.tryLock()) {
            worker.decideAgain = true
            return
        }
        try {
            decision()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Logger.log(worker.name, "handle error", e.toString().take(120))
        } finally {
            worker.lock.unlock()
            if (worker.decideAgain) {
                worker.decideAgain = false
                continueLater(worker, "again", delayMs = 1000)
            }
        }
    }

    private suspend fun decide(worker: Worker, why: String) {
        if (postponeForBackoff(worker, why)) return
        val session = idleSessionOf(worker) ?: return
        if (postponeForPacing(worker)) return

        val messages = OpenCodeSessionClient.context(worker.id)
        if (isStillAnswering(worker, messages)) return
        if (replaceIfContextIsFull(worker, messages)) return
        if (replaceIfNotProgressing(worker, session)) return
        reply(worker, messages, why)
    }

    /** rate limit or failure backoff: later, not never */
    private fun postponeForBackoff(worker: Worker, why: String): Boolean {
        val earliest = maxOf(worker.retryNotBefore, worker.lastSendAt + Settings.MIN_GAP_MS)
        val wait = earliest - System.currentTimeMillis()
        if (wait <= 0) return false
        continueLater(worker, "$why (delayed)", delayMs = wait + 200)
        return true
    }

    /** the worker's session when it is waiting for us, otherwise null */
    private suspend fun idleSessionOf(worker: Worker): Session? {
        val session = try {
            OpenCodeSessionClient.session(worker.id)
        } catch (_: Exception) {
            return null
        }
        if (session == null) {
            lifecycle.retire(worker, "session gone", archive = false)
            return null
        }
        if (session.archived && !session.generating) {
            lifecycle.retire(worker, "session archived outside the daemon", archive = false)
            return null
        }
        if (session.generating) {
            worker.running = true
            return null
        }
        return session
    }

    /**
     * A paced provider's capacity bounds how many of its sessions generate at once: a resume is a request with the
     * whole context, so the others wait.
     */
    private fun postponeForPacing(worker: Worker): Boolean {
        val provider = providers.providerOf(worker.name)
        if (!provider.pacesRequests) return false
        val generating = workers.live().count {
            it !== worker && it.running && providers.providerOf(it.name) === provider
        }
        if (generating < provider.capacity) return false
        worker.retryNotBefore = System.currentTimeMillis() + 15_000L + (0..15_000).random()
        return true
    }

    private fun isStillAnswering(worker: Worker, messages: List<Message>): Boolean {
        val last = messages.lastOrNull() ?: return false
        val unanswered = last.role == Role.USER || (last.role == Role.ASSISTANT && last.completed == null)
        if (!unanswered || System.currentTimeMillis() - last.created >= 90_000) return false
        worker.running = true
        Logger.log(worker.name, "busy (${last.role}), no send")
        return true
    }

    private suspend fun replaceIfContextIsFull(worker: Worker, messages: List<Message>): Boolean {
        worker.contextTokens = messages.sumOf { it.approxTokens }
        val maximum = providers.providerOf(worker.name).maxContextTokens
        if (worker.contextTokens <= maximum) return false
        lifecycle.replaceSession(worker, "context ~${worker.contextTokens / 1000}k tokens (> ${maximum / 1000}k)")
        return true
    }

    /** progress = the session spent tokens or the progress file moved since the last send */
    private suspend fun replaceIfNotProgressing(worker: Worker, session: Session): Boolean {
        val tokens = session.tokens.total
        val fileTime = ProjectFileRepository.mtime(worker.progressFile)
        if (worker.lastSendAt != 0L) {
            val progressed = tokens - worker.tokensAtSend >= 1500 || fileTime > worker.progressFileAtSend
            if (progressed) worker.sendsWithoutProgress = 0 else worker.sendsWithoutProgress++
        }
        if (worker.sendsWithoutProgress >= Settings.MAX_SENDS_WITHOUT_PROGRESS) {
            lifecycle.replaceSession(worker, "${Settings.MAX_SENDS_WITHOUT_PROGRESS} sends without progress")
            return true
        }
        worker.tokensAtSend = tokens
        worker.progressFileAtSend = fileTime
        return false
    }

    private suspend fun reply(worker: Worker, messages: List<Message>, why: String) {
        val answer = messages.lastOrNull { it.role == Role.ASSISTANT }
        val text = answer?.text ?: ""
        val endsWithQuestion = answer != null &&
            messages.last() === answer && answer.completed != null && Regex("\\?\\s*$").containsMatchIn(text)
        if (answer != null && (answer.usedQuestionTool || endsWithQuestion)) {
            Logger.say("QUESTION", worker.name, text.takeLast(200).replace("\n", " "))
            lifecycle.send(worker, "${Settings.NO_QUESTIONS_REPLY} Your question was: ${text.takeLast(300)} ${Settings.RULES}")
            return
        }
        val advice = worker.stallAdvice
        worker.stallAdvice = ""
        lifecycle.send(
            worker,
            "Your turn ended but the unit is not finished (if your progress file ${worker.progressFile.path} is " +
                "missing, create it now). Re-read it (## NEXT) and continue. If you cannot get any further, end the " +
                "unit now: put ## NEXT and then DONE at the top of that file, and CLOSES? NO <why> at the end." +
                "$advice ${Settings.RULES}",
        )
        Logger.log(worker.name, "continue sent ($why)")
    }
}
