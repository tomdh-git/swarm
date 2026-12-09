package swarm.service.status

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import swarm.manager.JobManager
import swarm.manager.ProviderManager
import swarm.manager.ReviewManager
import swarm.manager.WorkerManager
import swarm.repository.checklist.ChecklistRepository
import swarm.repository.journal.JournalRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.provider.commandline.CommandLineWorkerService
import swarm.service.session.OutsideSessionService
import swarm.service.worker.WorkerStatusService
import swarm.support.Settings
import toolkit.json.str

/** Builds /status. The key names are read by the dashboard and other tools: keep them. */
class StatusService(
    private val workerManager: WorkerManager,
    private val jobManager: JobManager,
    private val providerManager: ProviderManager,
    private val reviewManager: ReviewManager,
    private val providers: ProviderRegistry,
    private val commandLine: CommandLineWorkerService,
    private val workerStatus: WorkerStatusService,
    private val outsideSessions: OutsideSessionService,
) {
    private val startedAt = System.currentTimeMillis()

    fun snapshot(): JsonObject {
        val workers = workerStatus.toJson()
        val external = commandLine.unitsJson()
        val generating = workers.count { it.jsonObject["running"]?.jsonPrimitive?.boolean == true }

        return buildJsonObject {
            put("ok", true)
            put("pid", ProcessHandle.current().pid())
            put("uptimeS", (System.currentTimeMillis() - startedAt) / 1000)
            put("shadow", Settings.SHADOW)
            put("maxrun", Settings.MAX_RUNNING)
            put("running", workerManager.live().size + external.size)   // slots in use
            put("generating", generating + external.size)
            put("providers", buildJsonArray { providerManager.statuses().forEach { add(it.toJson()) } })
            put("checklist", checklist())
            // tools that write the checklist ask the daemon instead when it owns the ticking
            if (!Settings.SHADOW) put("tickOwner", "ocd")
            put("tick", lastPass())
            put("groups", workerManager.taskGroups())
            put("units", JsonArray(workers.map { withProvider(it.jsonObject) } + external + outsideSessions.toJson()))
            put("queue", buildJsonArray { jobManager.queued().forEach { add(JsonPrimitive(it.name)) } })
            put("keys", providerManager.accountSummary())
            put("journal", journal(15))
        }
    }

    fun journal(limit: Int): JsonArray = buildJsonArray {
        for (row in JournalRepository.findRecent(limit)) {
            add(buildJsonObject {
                put("seq", row.seq)
                put("ts", row.ts)
                put("kind", row.kind)
                put("unit", row.unit)
                put("detail", row.detail)
            })
        }
    }

    private fun checklist(): JsonObject {
        val counts = ChecklistRepository.counts()
        return buildJsonObject {
            put("done", counts.done)
            put("open", counts.open)
        }
    }

    private fun lastPass(): JsonObject = buildJsonObject {
        put("running", reviewManager.isPassRunning)
        reviewManager.lastReport?.let {
            put("at", it.at)
            put("ticked", it.ticked.size)
            put("failing", it.failed.size)
            put("needLook", it.review.size)
        }
    }

    private fun withProvider(worker: JsonObject): JsonObject {
        val name = worker.str("name") ?: ""
        val added = mapOf(
            "provider" to JsonPrimitive(providers.providerOf(name).id),
            "model" to JsonPrimitive(providers.modelFor(name).id),
        )
        return JsonObject(worker + added)
    }
}
