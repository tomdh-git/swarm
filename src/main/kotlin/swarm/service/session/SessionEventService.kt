package swarm.service.session

import swarm.client.opencode.OpenCodeSessionClient
import swarm.support.ShadowMode
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import swarm.model.opencode.OpenCodeEvent
import swarm.model.worker.Worker
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.worker.ActivityLabelService
import swarm.service.worker.WorkerHealthService
import swarm.service.worker.WorkerLifecycleService
import swarm.service.worker.WorkerTurnService
import swarm.support.Logger
import toolkit.json.str
import toolkit.json.sub

/** Every opencode event is acted on, recorded on its worker, noted in the log, or deliberately ignored. */
class SessionEventService(
    private val providers: ProviderRegistry,
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val turns: WorkerTurnService,
    private val health: WorkerHealthService,
    private val outsideSessions: OutsideSessionService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val belongsToWorker = ConcurrentHashMap<String, Boolean>()
    private val seenUnknownTypes = ConcurrentHashMap.newKeySet<String>()

    suspend fun onEvent(event: OpenCodeEvent) {
        val worker = event.sessionId?.let { workers.find(it) }
        if (worker != null) worker.activity.lastEventAt = now()
        if (event.type in OpenCodeEvent.QUIET) return
        if (worker == null) outsideSessions.onEvent(event)
        if (event is OpenCodeEvent.Activity) {
            if (worker != null) onActivity(worker, event)
            return
        }
        if (event.type == "session.step.started") countModelRequest(event, worker)
        val who = worker?.name ?: (event.sessionId ?: "global")
        if (worker != null) onWorkerEvent(worker, event)
        onAnyEvent(who, worker, event)
    }

    private fun now() = System.currentTimeMillis()
    private fun short(event: OpenCodeEvent) = event.data.toString().replace(Regex("\\s+"), " ").take(200)

    private fun onActivity(worker: Worker, event: OpenCodeEvent) {
        val seen = worker.activity
        seen.record(event)
        val type = event.type
        val input = event.data.sub("input")
        when {
            type.startsWith("session.reasoning.") -> seen.doing = "thinking"
            type.startsWith("session.text.") -> seen.doing = "replying"
            type == "session.tool.input.started" -> seen.doing = "preparing a tool call"
            type == "session.tool.called" && input != null -> {
                val (what, file) = ActivityLabelService.describe(input)
                seen.doing = what
                if (file.isNotEmpty()) seen.file = file
            }
        }
        when (type) {
            "session.step.ended" -> {
                worker.automaticContinues = 0
                worker.stallKicks = 0
                worker.failuresInARow = 0
                worker.retryNotBefore = 0
            }
            "session.tool.success" -> worker.toolFailuresInARow = 0
            "session.tool.called" -> seen.lastTool = (event.data.str("name") ?: "") + " " + input.toString().take(120)
            "session.tool.failed" -> noteToolFailure(worker, event)
        }
    }

    private fun noteToolFailure(worker: Worker, event: OpenCodeEvent) {
        val failures = ++worker.toolFailuresInARow
        if (failures != 3 && failures % 10 != 0) return
        val error = (event.data["error"] ?: event.data).toString().take(120)
        Logger.note("TOOL-FAILING", worker.name, "$failures tool failures in a row, last: ${worker.activity.lastTool.take(120)} :: $error")
    }

    /** every model step counts against the limit of the provider that served it, whoever's session it is */
    private fun countModelRequest(event: OpenCodeEvent, worker: Worker?) {
        val servedBy = event.data.sub("model")?.str("providerID")
            ?: worker?.let { providers.providerOf(it.name).model.providerID }
            ?: providers.default.model.providerID
        providers.byModelProvider(servedBy)?.limit?.onModelRequest(fromWorker = worker != null)
    }

    /** events that change a worker's turn */
    private suspend fun onWorkerEvent(worker: Worker, event: OpenCodeEvent) {
        when (event) {
            is OpenCodeEvent.StepStarted -> {
                worker.activity.stepStarted()
                worker.running = true
            }
            is OpenCodeEvent.ExecutionSucceeded -> {
                worker.running = false
                worker.failuresInARow = 0
                worker.automaticContinues = 0
                worker.stallKicks = 0
                turns.continueLater(worker, "succeeded")
                turns.continueIdleWorkers("slot free")
            }
            is OpenCodeEvent.ExecutionFailed -> onExecutionFailed(worker, event)
            is OpenCodeEvent.ExecutionInterrupted -> onExecutionInterrupted(worker)
            is OpenCodeEvent.RetryScheduled -> onRetryScheduled(worker, event)
            else -> {}
        }
    }

    private suspend fun onExecutionFailed(worker: Worker, event: OpenCodeEvent.ExecutionFailed) {
        worker.running = false
        worker.activity.retryError = ""
        Logger.note("EXECUTION-FAILED", worker.name, short(event))
        if (event.isQuota) providers.providerOf(worker.name).limit.onLimitReached("execution failed: quota " + event.data.toString())
        if (event.errorType == "provider.no-route") {
            runCatching {
                val model = providers.modelFor(worker.name)
                ShadowMode.act("switchModel") { OpenCodeSessionClient.switchModel(worker.id, model) }
                Logger.note("MODEL-RESET", worker.name, "no-route -> ${model.id}")
            }
        }
        health.onTurnFailed(worker, event.errorType.toString(), event.isQuota, event.isProviderOutage)
    }

    private fun onExecutionInterrupted(worker: Worker) {
        worker.running = false
        if (worker.stopping) return   // we interrupted it ourselves and drive the restart
        val times = ++worker.automaticContinues
        val finished = ProjectFileRepository.isDone(worker.progressFile)
        if (!finished && times <= 3) {
            Logger.note("INTERRUPTED", worker.name, "auto-continuing ($times/3)")
            turns.continueLater(worker, "interrupted")
        } else {
            val outcome = if (finished) "file is DONE, nothing to continue" else "3 auto-continues used, the 30 s reconcile decides"
            Logger.note("INTERRUPTED", worker.name, outcome)
        }
    }

    private fun onRetryScheduled(worker: Worker, event: OpenCodeEvent.RetryScheduled) {
        worker.activity.retryScheduled(event.data)
        Logger.note("RETRY", worker.name, short(event))
        if (!event.isQuota) return
        val provider = providers.providerOf(worker.name)
        scope.launch { provider.limit.onLimitReached("retry scheduled: quota " + event.data.toString()) }
        // opencode retries a 429 every few seconds, which is itself traffic against the limit: after 3 tries the daemon
        // takes over and waits 60-120 s (6 tries and 30-60 s gave about three times as many 429s)
        if (provider.pacesRequests && worker.activity.retryAttempt >= 3 && !worker.stopping) {
            worker.retryNotBefore = now() + 60_000L + (0..60_000).random()
            worker.activity.retryError = ""
            scope.launch { lifecycle.stop(worker) }
        }
    }

    /** events handled for workers, their subagents and everything else */
    private suspend fun onAnyEvent(who: String, worker: Worker?, event: OpenCodeEvent) {
        val sessionId = event.sessionId
        when (event) {
            is OpenCodeEvent.BudgetLimit -> {
                Logger.note("BUDGET-LIMIT", "global", event.type + " " + short(event))
                scope.launch { providers.default.limit.onLimitReached(event.type) }
            }
            is OpenCodeEvent.FormCreated -> {
                val form = event.data.sub("form")
                if (sessionId != null && isWorkerSession(sessionId)) {
                    UnattendedReplyService.cancelForm(sessionId, form?.str("id") ?: "", form?.str("title") ?: form.toString())
                } else {
                    Logger.note("FORM", who, "form in a session that is not a unit's (left alone) " + form.toString().take(120))
                }
            }
            is OpenCodeEvent.PermissionAsked -> {
                if (sessionId != null && isWorkerSession(sessionId)) {
                    UnattendedReplyService.rejectPermission(sessionId, event.data.str("id") ?: event.data.str("requestID") ?: "")
                } else {
                    Logger.note("PERMISSION", who, "request in a session that is not a unit's (left alone)")
                }
            }
            is OpenCodeEvent.StepFailed ->
                if (worker != null) Logger.note("STEP-FAILED", who, short(event).take(140))
                else Logger.log("step failed in non-unit session", who, short(event).take(100))
            is OpenCodeEvent.Synthetic -> {
                val text = short(event)
                if (Regex("error", RegexOption.IGNORE_CASE).containsMatchIn(text)) Logger.note("SUBAGENT-ERROR", who, text)
                else if (worker != null) Logger.note("SUBAGENT-RESULT", who, text.take(120))
            }
            is OpenCodeEvent.SessionCreated -> noteSubagent(event)
            is OpenCodeEvent.Compaction -> {
                if (worker == null && (sessionId == null || !isWorkerSession(sessionId))) return
                worker?.activity?.let {
                    it.isCompacting = event.type.endsWith("started")
                    it.lastActivityAt = now()
                }
                Logger.note(event.type.uppercase().removePrefix("SESSION."), who, short(event).take(120))
            }
            is OpenCodeEvent.Other -> when {
                event.type in OpenCodeEvent.NOTED -> Logger.note(event.type.uppercase(), who, short(event).take(160))
                event.type.startsWith("rpc.") -> {}
                seenUnknownTypes.add(event.type) -> Logger.note("UNKNOWN-EVENT", who, event.type + " (first occurrence) " + short(event).take(160))
                else -> Logger.log("unknown event", event.type)
            }
            else -> {}
        }
    }

    private suspend fun noteSubagent(event: OpenCodeEvent.SessionCreated) {
        val parentId = event.data.str("parentID") ?: return
        if (!isWorkerSession(parentId)) return
        val parent = workers.find(parentId) ?: return
        val count = ++parent.subagentsSpawned
        if (count == 1 || count % 10 == 0) {
            Logger.note("SUBAGENT-SPAWNED", parentId, "$count subagent(s) spawned by this unit so far (rules forbid it)")
        }
    }

    /** is this session a worker's, or a subagent (child) of one? */
    private suspend fun isWorkerSession(sessionId: String): Boolean {
        belongsToWorker[sessionId]?.let { return it }
        var id: String? = sessionId
        var found = false
        for (depth in 0 until 5) {
            val current = id ?: break
            if (workers.has(current)) {
                found = true
                break
            }
            id = runCatching { OpenCodeSessionClient.session(current)?.parentID }.getOrNull()
        }
        belongsToWorker[sessionId] = found
        return found
    }
}
