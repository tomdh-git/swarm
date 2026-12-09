package swarm.controller.http

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import swarm.controller.command.OperatorCommandController
import toolkit.http.HttpController
import toolkit.http.Routes
import toolkit.http.fail
import toolkit.http.json
import toolkit.http.ok
import swarm.manager.JobManager
import swarm.manager.WorkerManager

/** Talking to workers. */
class WorkerHttpController(
    private val commands: OperatorCommandController,
    private val workerManager: WorkerManager,
    private val jobManager: JobManager,
) : HttpController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun Routes.routes() {
        // {"unit": "...", "message": "..."}
        post("/nudge") {
            val unit = text("unit")
            val message = text("message")
            if (unit == null || message == null) fail("unit and message required")
            json(commands.send(unit, message))
        }

        // forget failure counts, then check every worker and fill the free slots
        post("/kick") {
            workerManager.resetCounters()
            scope.launch {
                workerManager.reconcile()
                jobManager.startQueuedJobs()
            }
            ok()
        }
    }
}
