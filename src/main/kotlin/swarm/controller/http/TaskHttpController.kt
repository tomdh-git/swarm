package swarm.controller.http

import toolkit.http.HttpAnswer
import toolkit.http.HttpCall
import toolkit.http.HttpController
import toolkit.http.Routes
import toolkit.http.fail
import toolkit.http.ok
import swarm.manager.WorkerManager
import swarm.model.task.DelegatedTask

/** Delegated tasks: supervised sessions that are not checklist jobs. */
class TaskHttpController(
    private val workerManager: WorkerManager,
) : HttpController {
    override fun Routes.routes() {
        // {"name", "prompt", "group"?, "file"?}
        post("/task") {
            val name = requiredName()
            val task = text("prompt")?.let { workerManager.createTask(name, group(), it, text("file")) }
            answer(task, name)
        }

        // {"name", "sessionId", "group"?, "file"?}
        post("/adopt") {
            val name = requiredName()
            val task = text("sessionId")?.let { workerManager.adoptTask(it, name, group(), text("file")) }
            answer(task, name)
        }
    }

    private fun HttpCall.requiredName(): String =
        text("name") ?: fail("name required (task: also prompt; adopt: also sessionId)")

    private fun HttpCall.group(): String = text("group") ?: "tasks"

    private fun HttpCall.answer(task: DelegatedTask?, name: String): HttpAnswer {
        if (task == null) fail("not started: missing field, duplicate name, or shadow mode")
        return ok("sessionId" to task.id, "group" to group(), "name" to name)
    }
}
