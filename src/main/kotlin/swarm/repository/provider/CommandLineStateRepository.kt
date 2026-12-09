package swarm.repository.provider

import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineWorker
import toolkit.json.JsonFile
import toolkit.json.double
import toolkit.json.jsonOf
import toolkit.json.objects
import swarm.support.Settings
import toolkit.json.long
import toolkit.json.str
import toolkit.json.sub

/** ocd-ext-state.json: the tools' state and the processes running, so a restart can pick them up. */
class CommandLineStateRepository {
    private val store = JsonFile(File(Settings.STATE_DIRECTORY, "ocd-ext-state.json"))

    /** a worker that was running when the file was written */
    data class SavedWorker(
        val name: String,
        val provider: String,
        val conversationId: String?,
        val turn: Int,
        val processId: Long?,
        val processStartedAt: Long?,
    )

    @Synchronized
    fun save(states: Map<String, CommandLineState>, workers: Collection<CommandLineWorker>) {
        val saved = jsonOf(
            "providers" to states.mapValues { toJson(it.value) },
            "workers" to workers.map { toJson(it) },
        )
        runCatching { store.write(saved) }
    }

    /** fill the states from the file and return the workers it lists */
    fun load(states: Map<String, CommandLineState>): List<SavedWorker> {
        val root = store.readObject() ?: return emptyList()
        for ((id, state) in states) root.sub("providers")?.sub(id)?.let { restore(state, it) }
        return root.objects("workers").mapNotNull { parseWorker(it) }
    }

    private fun toJson(state: CommandLineState) = buildJsonObject {
        put("target", state.target)
        put("outUntil", state.outUntil)
        put("outWhy", state.outReason)
        put("done", state.done)
        put("failed", state.failed)
        state.usedPercent?.let { put("usedPct", it) }
        state.resetAt?.let { put("resetAt", it) }
        put("tokens", state.tokens)
    }

    private fun toJson(worker: CommandLineWorker) = buildJsonObject {
        put("name", worker.name)
        put("provider", worker.provider)
        worker.conversationId?.let { put("conv", it) }
        put("turn", worker.turn)
        worker.process?.let { process ->
            put("pid", process.pid())
            process.info().startInstant().ifPresent { put("pidStart", it.toEpochMilli()) }
        }
    }

    private fun restore(state: CommandLineState, saved: JsonObject) {
        state.target = (saved.long("target") ?: 0).toInt()
        state.outUntil = saved.long("outUntil") ?: 0
        state.outReason = saved.str("outWhy") ?: ""
        state.done = (saved.long("done") ?: 0).toInt()
        state.failed = (saved.long("failed") ?: 0).toInt()
        state.usedPercent = saved.double("usedPct")
        state.resetAt = saved.long("resetAt")
        state.tokens = saved.long("tokens") ?: 0
    }

    private fun parseWorker(saved: JsonObject): SavedWorker? {
        val name = saved.str("name") ?: return null
        val provider = saved.str("provider") ?: return null
        return SavedWorker(
            name = name,
            provider = provider,
            conversationId = saved.str("conv"),
            turn = (saved.long("turn") ?: 1).toInt(),
            processId = saved.long("pid"),
            processStartedAt = saved.long("pidStart"),
        )
    }
}
