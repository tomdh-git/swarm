package swarm.manager

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import swarm.model.event.DaemonEvent
import swarm.model.job.QueuedJob
import swarm.model.opencode.OpenCodeEvent
import swarm.model.task.DelegatedTask
import swarm.model.worker.Worker
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.session.SessionEventService
import swarm.service.task.DelegatedTaskService
import swarm.service.worker.WorkerHealthService
import swarm.service.worker.WorkerLifecycleService
import swarm.service.worker.WorkerNudgeService
import swarm.service.worker.WorkerTurnService
import swarm.support.Logger

/** Everything that can happen to a worker, one line each. The services in service/worker do the work. */
class WorkerManager(
    private val workers: LiveWorkerRepository,
    private val lifecycle: WorkerLifecycleService,
    private val turns: WorkerTurnService,
    private val health: WorkerHealthService,
    private val operator: WorkerNudgeService,
    private val sessionEvents: SessionEventService,
    private val tasks: DelegatedTaskService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ---- what is running ----

    fun live(): List<Worker> = workers.live()

    fun has(sessionId: String): Boolean = workers.has(sessionId)

    // ---- starting and ending ----

    suspend fun adopt(rows: List<Triple<String, String, String>>) = lifecycle.adopt(rows)

    suspend fun start(job: QueuedJob) = lifecycle.start(job)

    // ---- keeping them going ----

    fun continueIdle(why: String) = turns.continueIdleWorkers(why)

    suspend fun reconcile() {
        health.reconcile()
        tasks.reconcile()
    }

    // ---- delegated tasks ----

    fun restoreTasks() = tasks.restore()

    /** null when it was not started: a duplicate name, or shadow mode */
    suspend fun createTask(name: String, group: String, prompt: String, file: String?): DelegatedTask? =
        tasks.create(name, group, prompt, file)

    suspend fun adoptTask(sessionId: String, name: String, group: String, file: String?): DelegatedTask? =
        tasks.adopt(sessionId, name, group, file)

    fun taskGroups(): JsonObject = tasks.toJson()

    // ---- operator ----

    /** true when the name was a delegated task's */
    suspend fun nudgeTask(name: String, text: String): Boolean {
        if (!tasks.has(name)) return false
        tasks.nudge(name, text)
        return true
    }

    suspend fun nudge(jobName: String, text: String) = operator.nudge(jobName, text)

    fun resetCounters() = operator.resetCounters()

    // ---- events ----

    suspend fun onSessionEvent(event: OpenCodeEvent) {
        tasks.onEvent(event)
        sessionEvents.onEvent(event)
    }

    fun onDaemonEvent(event: DaemonEvent) {
        tasks.onDaemonEvent(event)
        when (event) {
            // nothing keeps firing into dead accounts
            DaemonEvent.KeysExhausted -> scope.launch { lifecycle.interruptDefaultProviderWorkers() }
            DaemonEvent.KeysRecovered -> {
                operator.forgetFailures()
                Logger.say("KEY recovered, continuing units")
                turns.continueIdleWorkers("keys back")
            }
            is DaemonEvent.KeyRotated -> {
                operator.forgetFailures()
                turns.continueIdleWorkers("rotated")
            }
            DaemonEvent.OcReconnected -> scope.launch { health.reconcile() }
            DaemonEvent.OcShutdown -> scope.launch { recoverFromServerRestart() }
            else -> {}
        }
    }

    private suspend fun recoverFromServerRestart() {
        delay(6000)
        Logger.say("server restarted: interrupting dead in-flight calls, then reconciling units")
        lifecycle.interruptDefaultProviderWorkers()
        health.reconcile()
    }
}
