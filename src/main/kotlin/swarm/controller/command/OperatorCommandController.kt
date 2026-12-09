package swarm.controller.command

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.manager.JobManager
import swarm.manager.WorkerManager
import swarm.service.provider.commandline.CommandLineWorkerService

/** A text command for a name, however it arrived (HTTP or a dropped file): send it to whoever has that name. */
class OperatorCommandController(
    private val workerManager: WorkerManager,
    private val jobManager: JobManager,
    private val commandLine: CommandLineWorkerService,
) {
    suspend fun send(name: String, text: String): JsonObject {
        if (DROP.containsMatchIn(text)) {
            jobManager.dropQueued(name)
            return reply("dropped" to name)
        }
        if (commandLine.nudge(name, text)) return reply("external" to name)
        if (workerManager.nudgeTask(name, text)) return reply("task" to name)
        workerManager.nudge(name, text)
        return reply()
    }

    private fun reply(vararg fields: Pair<String, String>) = buildJsonObject {
        put("ok", true)
        for ((key, value) in fields) put(key, value)
    }

    private companion object {
        val DROP = Regex("^!drop(?!\\w)")
    }
}
