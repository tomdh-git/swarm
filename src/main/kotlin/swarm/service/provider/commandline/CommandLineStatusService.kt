package swarm.service.provider.commandline

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.provider.ProviderState
import swarm.model.provider.ProviderStatus
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineWorker
import swarm.model.worker.WorkerPhase
import swarm.repository.project.ProjectFileRepository

/** What the dashboard shows for the command-line tools and their workers. */
object CommandLineStatusService {
    fun of(tool: CommandLineProvider, state: CommandLineState, settings: CommandLineSettings?, running: Int): ProviderStatus {
        val now = System.currentTimeMillis()
        return ProviderStatus(
            id = tool.id,
            label = tool.label,
            title = tool.title,
            // the reason stays set until a check finds room, so a tool being checked still reads as out
            state = when {
                settings?.enabled != true -> ProviderState.OFF
                tool.binary() == null -> ProviderState.MISSING
                state.outUntil > now || state.outReason.isNotEmpty() -> ProviderState.OUT
                else -> ProviderState.OK
            },
            running = running,
            target = state.target,
            maximum = settings?.max ?: 0,
            done = state.done,
            failed = state.failed,
            tokens = state.tokens,
            model = state.model,
            usedPercent = state.usedPercent,
            resetAt = state.resetAt,
            retryAt = state.outUntil.takeIf { it > now },
            note = state.outReason.ifEmpty { null },
        )
    }

    /** one worker in the shape of /status "units" */
    fun toJson(worker: CommandLineWorker): JsonObject {
        val now = System.currentTimeMillis()
        val fileTime = ProjectFileRepository.mtime(worker.progressFile)
        val speedIsFresh = worker.speedMeasuredAt > 0 && now - worker.speedMeasuredAt < 20_000
        val phase = phaseOf(worker, speedIsFresh)
        return buildJsonObject {
            put("name", worker.name)
            put("id", "ext_${worker.provider}_${worker.conversationId ?: worker.name}")
            put("provider", worker.provider)
            put("model", (worker.model ?: "default") + "/" + worker.effort)
            put("running", true)
            put("busy", worker.process != null)
            put("done", false)
            put("stuck", false)
            put("idleS", (now - worker.lastOutputAt) / 1000)
            put("actIdleS", (now - maxOf(worker.lastOutputAt, fileTime)) / 1000)
            put("stalledS", (now - maxOf(worker.lastWorkAt, fileTime)) / 1000)
            put("doing", if (worker.process != null) worker.doing else "waiting to continue")
            put("file", worker.currentFile)
            put("phase", phase.kind)
            put("phaseLabel", phase.label)
            put("tokS", if (speedIsFresh) Math.round(worker.tokensPerSecond) else 0L)
            put("tokK", worker.generatedTokens / 1000.0)
            put("noProg", 0)
            put("stallKicks", 0)
            put("consFail", worker.turnsWithoutProgress)
            put("turn", worker.turn)
            put("tokens", worker.tokens)
            put("ageS", (now - worker.startedAt) / 1000)
            put("note", worker.note)
        }
    }

    private fun phaseOf(worker: CommandLineWorker, speedIsFresh: Boolean): WorkerPhase {
        val now = System.currentTimeMillis()
        val quiet = now - worker.lastOutputAt
        val speed = "last reply ${Math.round(worker.tokensPerSecond)} t/s"
        return when {
            worker.process == null -> WorkerPhase("idle", "waiting to continue")
            worker.runningTool.isNotEmpty() ->
                WorkerPhase("tool", "running ${worker.runningTool} ${(now - worker.toolStartedAt) / 1000}s")
            speedIsFresh -> WorkerPhase("stream", speed)
            quiet < 180_000 ->
                WorkerPhase("think", "generating ${quiet / 1000}s" + if (worker.tokensPerSecond > 0) ", $speed" else "")
            else -> WorkerPhase("silent", "no output for ${quiet / 1000}s")
        }
    }
}
