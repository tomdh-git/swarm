package swarm.service.session

import swarm.client.opencode.OpenCodeSessionClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.opencode.OpenCodeEvent
import swarm.model.worker.Worker
import swarm.service.worker.phase
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.support.Settings

/**
 * Sessions the daemon does not run (model trials, delegated tasks): watched and never touched, so the dashboard shows
 * every session that is working.
 */
class OutsideSessionService(
    private val providers: ProviderRegistry,
    private val workers: LiveWorkerRepository,
) {
    private class Outside(val worker: Worker, val providerId: String)

    private val sessions = ConcurrentHashMap<String, Outside>()

    suspend fun onEvent(event: OpenCodeEvent) {
        val sessionId = event.sessionId ?: return
        if (event is OpenCodeEvent.ExecutionSucceeded || event is OpenCodeEvent.ExecutionFailed || event is OpenCodeEvent.ExecutionInterrupted) {
            sessions.remove(sessionId)
            return
        }
        if (event !is OpenCodeEvent.Activity && event !is OpenCodeEvent.StepStarted) return
        val outside = sessions[sessionId] ?: watch(sessionId) ?: return
        outside.worker.running = true
        outside.worker.activity.lastEventAt = System.currentTimeMillis()
        if (event is OpenCodeEvent.StepStarted) outside.worker.activity.stepStarted()
        else outside.worker.activity.record(event)
    }

    private suspend fun watch(sessionId: String): Outside? {
        val session = runCatching { OpenCodeSessionClient.session(sessionId) }.getOrNull() ?: return null
        val title = session.title.ifBlank { sessionId.takeLast(8) }
        val name = if (title.startsWith("trial ")) "trial:" + title.substringAfterLast('.') else title
        val providerId = providers.byModelProvider(session.provider)?.id ?: session.provider.ifEmpty { "other" }
        return Outside(Worker(sessionId, name, File(Settings.PROGRESS_DIRECTORY, "oc_$name.md")), providerId).also { sessions[sessionId] = it }
    }

    fun toJson(): List<JsonObject> {
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { now - it.value.worker.activity.lastEventAt > 900_000 || workers.has(it.key) }
        return sessions.values.map { outside ->
            val worker = outside.worker
            val seen = worker.activity
            val phase = worker.phase(providers.providerOf(worker.name))
            buildJsonObject {
                put("name", worker.name)
                put("id", worker.id)
                put("provider", outside.providerId)
                put("outside", true)
                put("running", true)
                put("busy", true)
                put("done", false)
                put("stuck", false)
                put("idleS", (now - seen.lastEventAt) / 1000)
                put("actIdleS", (now - seen.lastActivityAt) / 1000)
                put("doing", "outside the daemon")
                put("file", "")
                put("tokS", Math.round(seen.charactersPerSecond() / 4))
                put("tokK", seen.streamedCharacters / 4000.0)
                put("phase", phase.kind)
                put("phaseLabel", phase.label)
            }
        }
    }
}
