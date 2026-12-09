package swarm.service.task

import swarm.client.opencode.OpenCodeSessionClient
import swarm.support.ShadowMode
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.event.DaemonEvent
import swarm.model.opencode.OpenCodeEvent
import swarm.model.task.DelegatedTask
import swarm.repository.journal.JournalRepository
import swarm.repository.project.ProjectFileRepository
import swarm.repository.task.TaskRepository
import swarm.service.provider.ProviderRegistry
import swarm.support.Logger
import swarm.support.Settings
import toolkit.json.str
import toolkit.json.sub

/**
 * Keeping delegated tasks alive: a rate limit rotates the account and prompts again, a stall is stop-then-continue, a
 * wrong model is reset, a session that is gone is dropped.
 */
class DelegatedTaskService(
    private val providers: ProviderRegistry,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tasks = ConcurrentHashMap<String, DelegatedTask>()
    private val reconciling = Mutex()

    fun has(name: String): Boolean = find(name) != null

    private fun find(name: String): DelegatedTask? = live().find { it.name == name }

    private fun live(): List<DelegatedTask> = tasks.values.filter { !it.done }

    private fun now() = System.currentTimeMillis()

    // ---- starting ----

    /** a new session on the daemon's model, started with the prompt */
    suspend fun create(name: String, group: String, prompt: String, file: String?): DelegatedTask? {
        if (has(name)) return null
        val id = ShadowMode.act("create $name") { OpenCodeSessionClient.create("Task: $name", providers.default.model) }
            ?: return null
        val task = supervise(id, name, group, file)
        if (prompt.isNotBlank()) send(task, prompt)
        return task
    }

    /** put an existing session under supervision, on the daemon's model */
    suspend fun adopt(sessionId: String, name: String, group: String, file: String?): DelegatedTask? {
        if (has(name) || tasks.containsKey(sessionId)) return null
        useDefaultModel(sessionId)
        return supervise(sessionId, name, group, file)
    }

    /** after a restart */
    fun restore() {
        for (row in TaskRepository.findRunning()) {
            tasks[row.id] = DelegatedTask(row.id, row.name, row.group, resolve(row.file.takeIf { it.isNotEmpty() }))
        }
    }

    private fun supervise(sessionId: String, name: String, group: String, file: String?): DelegatedTask {
        val task = DelegatedTask(sessionId, name, group, resolve(file))
        tasks[sessionId] = task
        TaskRepository.save(sessionId, name, group, file ?: "", "running")
        Logger.say("TASK $group/$name $sessionId supervised")
        return task
    }

    /** relative paths are inside the project */
    private fun resolve(path: String?): File? {
        if (path == null) return null
        val file = File(path)
        return if (file.isAbsolute) file else File(Settings.PROJECT_DIRECTORY, path)
    }

    // ---- sending, stopping, ending ----

    private suspend fun send(task: DelegatedTask, text: String) {
        task.lastSendAt = now()
        task.running = true
        task.succeeded = false
        ShadowMode.act("prompt ${task.id}") { OpenCodeSessionClient.prompt(task.id, text) }
    }

    private suspend fun stop(task: DelegatedTask) {
        if (Settings.SHADOW) {
            JournalRepository.add("would", "", "stop ${task.id}")
            return
        }
        task.stopping = true
        runCatching { OpenCodeSessionClient.interrupt(task.id) }
        for (second in 1..12) {
            delay(1000)
            val session = runCatching { OpenCodeSessionClient.session(task.id) }.getOrNull()
            if (session == null || !session.generating) break
        }
        task.running = false
        scope.launch {
            delay(3000)
            task.stopping = false
        }
    }

    private fun drop(task: DelegatedTask, state: String, why: String) {
        if (task.done) return
        task.done = true
        task.running = false
        TaskRepository.setState(task.id, state)
        Logger.note("TASK-" + state.uppercase(), "${task.group}/${task.name}", why)
        scope.launch {
            delay(30_000)
            tasks.remove(task.id)
        }
    }

    private suspend fun useDefaultModel(sessionId: String) {
        runCatching {
            ShadowMode.act("switchModel $sessionId") { OpenCodeSessionClient.switchModel(sessionId, providers.default.model) }
        }
    }

    // ---- when a turn ends ----

    private fun continueLater(task: DelegatedTask, why: String, delayMs: Long = 0) {
        scope.launch {
            delay(delayMs)
            continueTask(task, why)
        }
    }

    private suspend fun continueTask(task: DelegatedTask, why: String) {
        if (task.done || dropIfFileIsDone(task)) return
        if (providers.default.limit.isPaused) return
        if (!task.lock.tryLock()) return
        try {
            decide(task, why)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Logger.log(task.name, "task handle error", e.toString().take(120))
        } finally {
            task.lock.unlock()
        }
    }

    private fun dropIfFileIsDone(task: DelegatedTask): Boolean {
        if (task.file == null || !ProjectFileRepository.isDone(task.file)) return false
        drop(task, "done", "file says DONE")
        return true
    }

    private suspend fun decide(task: DelegatedTask, why: String) {
        val wait = maxOf(task.retryNotBefore, task.lastSendAt + Settings.MIN_GAP_MS) - now()
        if (wait > 0) {
            continueLater(task, "$why (delayed)", delayMs = wait + 200)
            return
        }
        val session = try {
            OpenCodeSessionClient.session(task.id)
        } catch (_: Exception) {
            return
        }
        if (session == null) return drop(task, "gone", "session gone")
        if (session.archived && !session.generating) return drop(task, "gone", "session archived outside the daemon")
        if (session.generating) {
            task.running = true
            return
        }
        if (why == "succeeded" && task.failuresInARow == 0) {
            if (task.file == null) return drop(task, "done", "turn succeeded (no progress file tracked)")
            if (++task.reminders > 2) return drop(task, "done", "turn succeeded, ## NEXT never says DONE (check its file)")
        }
        send(task, continuePrompt(task))
        Logger.log(task.name, "task continue sent ($why)")
    }

    private fun continuePrompt(task: DelegatedTask): String {
        val file = task.file?.let { " (your progress file is ${it.path}; re-read its ## NEXT block)" } ?: ""
        return "Your turn ended but the task is not finished$file. Continue where you stopped; do not redo finished " +
            "work. When truly finished write ## NEXT starting with DONE. ${Settings.RULES}"
    }

    // ---- events ----

    suspend fun onEvent(event: OpenCodeEvent) {
        val task = event.sessionId?.let { tasks[it] } ?: return
        if (task.done) return
        when (event) {
            is OpenCodeEvent.Activity -> onActivity(task, event)
            is OpenCodeEvent.StepStarted -> {
                task.running = true
                task.lastActivityAt = now()
            }
            is OpenCodeEvent.ExecutionSucceeded -> {
                task.running = false
                task.failuresInARow = 0
                task.succeeded = true
                continueLater(task, "succeeded")
            }
            is OpenCodeEvent.ExecutionFailed -> onFailure(task, event)
            is OpenCodeEvent.ExecutionInterrupted -> {
                task.running = false
                if (!task.stopping) continueLater(task, "interrupted", delayMs = 2000)
            }
            is OpenCodeEvent.RetryScheduled -> if (event.isQuota) {
                scope.launch { providers.default.limit.onLimitReached("task ${task.name}: retry quota") }
            }
            else -> {}
        }
    }

    private fun onActivity(task: DelegatedTask, event: OpenCodeEvent) {
        task.lastActivityAt = now()
        if (event.type != "session.step.ended") return
        task.failuresInARow = 0
        task.stallKicks = 0
        task.retryNotBefore = 0
    }

    private suspend fun onFailure(task: DelegatedTask, event: OpenCodeEvent.ExecutionFailed) {
        task.running = false
        task.lastError = event.data.sub("error")?.str("message")?.take(100) ?: event.errorType
        val kind = if (event.isQuota) "rate limit/quota: " else ""
        Logger.note("TASK-FAILED", "${task.group}/${task.name}", kind + task.lastError)
        if (event.isQuota) providers.default.limit.onLimitReached("task ${task.name}: quota")
        if (event.errorType == "provider.no-route") useDefaultModel(task.id)

        val failures = ++task.failuresInARow
        task.retryNotBefore = now() + minOf(120_000L, 10_000L shl minOf(failures - 1, 4))
        continueLater(task, "failed")
    }

    fun onDaemonEvent(event: DaemonEvent) {
        if (event !is DaemonEvent.KeysRecovered && event !is DaemonEvent.KeyRotated) return
        for (task in live()) {
            task.failuresInARow = 0
            task.retryNotBefore = 0
        }
        scope.launch { reconcile(force = true) }
    }

    // ---- the regular check ----

    suspend fun reconcile(force: Boolean = false) {
        if (!reconciling.tryLock()) return
        try {
            for (task in live()) check(task, force)
        } finally {
            reconciling.unlock()
        }
    }

    private suspend fun check(task: DelegatedTask, force: Boolean) {
        if (dropIfFileIsDone(task) || task.lock.isLocked) return
        val answer = runCatching { OpenCodeSessionClient.session(task.id) }
        if (answer.isFailure) return
        val session = answer.getOrNull() ?: return drop(task, "gone", "session gone")
        if (session.archived && !session.generating) return drop(task, "gone", "session archived outside the daemon")

        task.running = session.generating
        if (session.generating) {
            kickIfStalled(task)
        } else if (!task.stopping && !task.succeeded && now() >= task.retryNotBefore) {
            if (force || now() - task.lastSendAt > Settings.MIN_GAP_MS) continueLater(task, "reconcile: idle after failure")
        }
    }

    private suspend fun kickIfStalled(task: DelegatedTask) {
        if (providers.default.limit.isPaused || task.stopping) return
        if (now() - lastSignOfLife(task) <= Settings.STALL_MS) return
        val kicks = ++task.stallKicks
        task.lastActivityAt = now()
        Logger.note("TASK-STALL", "${task.group}/${task.name}", "no model activity and no file write for ${Settings.STALL_MS / 1000}s+ (kick $kicks)")
        stop(task)
        continueLater(task, "stall")
    }

    private fun lastSignOfLife(task: DelegatedTask): Long =
        maxOf(task.lastActivityAt, task.file?.let { ProjectFileRepository.mtime(it) } ?: 0L)

    // ---- operator ----

    suspend fun nudge(name: String, text: String) {
        val task = find(name) ?: return
        task.failuresInARow = 0
        task.retryNotBefore = 0
        task.lastSendAt = 0
        val session = runCatching { OpenCodeSessionClient.session(task.id) }.getOrNull()
        if (session != null && session.generating) stop(task)
        send(task, "ORCHESTRATOR NUDGE (read, apply, continue the task): $text ${Settings.RULES}")
        Logger.note("TASK-NUDGE", "${task.group}/${task.name}", text.take(100))
    }

    /** by group; the key names are read by the dashboard and the MCP server */
    fun toJson(): JsonObject = buildJsonObject {
        for ((group, members) in tasks.values.groupBy { it.group }) {
            put(group, buildJsonObject {
                put("live", members.count { !it.done })
                put("generating", members.count { !it.done && it.running })
                put("tasks", buildJsonArray { members.forEach { add(toJson(it)) } })
            })
        }
    }

    private fun toJson(task: DelegatedTask) = buildJsonObject {
        put("name", task.name)
        put("id", task.id)
        put("running", task.running)
        put("done", task.done)
        put("consFail", task.failuresInARow)
        put("stallKicks", task.stallKicks)
        put("actIdleS", (now() - lastSignOfLife(task)) / 1000)
        put("lastErr", task.lastError)
    }
}
