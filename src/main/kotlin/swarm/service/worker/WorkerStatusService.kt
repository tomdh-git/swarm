package swarm.service.worker

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry

/** The workers as /status reports them. The key names are read by the dashboard: keep them. */
class WorkerStatusService(
    private val providers: ProviderRegistry,
    private val workers: LiveWorkerRepository,
) {
    fun toJson(): JsonArray = buildJsonArray {
        val now = System.currentTimeMillis()
        fun secondsSince(time: Long) = if (time == 0L) -1 else (now - time) / 1000
        for (worker in workers.all()) {
            val seen = worker.activity
            val phase = worker.phase(providers.providerOf(worker.name))
            add(buildJsonObject {
                put("name", worker.name)
                put("id", worker.id)
                put("running", worker.running)
                put("busy", worker.lock.isLocked)
                put("done", worker.done)
                put("stuck", false)
                put("idleS", (now - seen.lastEventAt) / 1000)
                put("actIdleS", (now - maxOf(seen.lastActivityAt, ProjectFileRepository.mtime(worker.progressFile))) / 1000)
                put("doing", if (worker.running) seen.doing else "between turns")
                put("file", seen.file)
                put("noProg", worker.sendsWithoutProgress)
                put("stallKicks", worker.stallKicks)
                put("consFail", worker.failuresInARow)
                put("ctxK", worker.contextTokens / 1000)
                put("rotations", workers.replacementCount(worker.name))
                put("tokS", Math.round(seen.charactersPerSecond() / 4))
                put("tokK", seen.streamedCharacters / 4000.0)
                put("phase", phase.kind)
                put("phaseLabel", phase.label)
                put("usageRaw", seen.rawUsage)
                put("evR", seen.reasoningChunks)
                put("evT", seen.textChunks)
                put("evI", seen.toolInputChunks)
                put("lastEv", seen.lastActivityType)
                put("lastEvS", secondsSince(seen.lastActivityTypeAt))
                put("lastDeltaS", secondsSince(seen.lastChunkAt))
            })
        }
    }
}
