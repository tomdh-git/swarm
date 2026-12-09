package swarm.controller.mcp.tool

import toolkit.mcp.success
import toolkit.mcp.toolSet
import swarm.repository.task.DelegatedTaskFileRepository
import swarm.service.session.SessionCommandService
import swarm.service.task.TaskStatusService

/** Handing a piece of work to a worker model and asking about it later. */
fun taskTools() = toolSet {
    tool("oc_delegate_task", "Delegate a task: create a session with the given agent and model and send it the instructions.") {
        val directory = text("directory", "Working directory")
        val instructions = text("instructions", "Task instructions")
        val agent = optionalText("agent", "Agent name to bind")
        val model = optionalText("model", "Model reference")
        handle {
            val folder = directory()
            val work = instructions()
            val session = SessionCommandService.create(folder, "Task: " + work.take(60), agent(), model())
            SessionCommandService.prompt(session, work)
            val task = DelegatedTaskFileRepository.add(session, folder)
            success("taskId" to task, "sessionId" to session, "status" to "created")
        }
    }

    tool("oc_task_status", "Check a delegated task through its session. A failed one rotates the Kilo key once, since the usual cause is a rate limit.") {
        val task = text("taskId", "Task ID returned by oc_delegate_task")
        handle { TaskStatusService.report(task()) }
    }
}
