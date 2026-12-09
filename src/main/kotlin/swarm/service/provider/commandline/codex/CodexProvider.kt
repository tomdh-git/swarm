package swarm.service.provider.commandline.codex

import java.io.File
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineTurn
import swarm.model.provider.commandline.CommandLineWorker
import swarm.service.provider.commandline.CommandLineProvider
import swarm.service.worker.ActivityLabelService
import swarm.support.Settings
import toolkit.json.arr
import toolkit.json.long
import toolkit.json.str
import toolkit.json.sub

/** ChatGPT through Codex: `codex exec`. */
object CodexProvider : CommandLineProvider("codex", "ChatGPT", "ChatGPT (Codex)") {
    private val accounts = CodexAccountService()
    private val RATE_LIMIT = Regex("\"used_percent\":([0-9.]+),\"window_minutes\":\\d+,\"resets_at\":(\\d+)")

    // ---- setup ----

    override val defaults = buildJsonObject {
        put("enabled", true)
        put("start", 1)
        put("max", 3)
        put("effort", "medium")
        put("retryEffort", "high")
        put("model", JsonNull)
        put("timeoutMin", 45)
    }

    override fun binary(): File? =
        File(System.getenv("LOCALAPPDATA") ?: "", "OpenAI/Codex/bin")
            .listFiles()
            ?.map { File(it, "codex.exe") }
            ?.filter { it.isFile }
            ?.maxByOrNull { it.lastModified() }

    // ---- one turn ----

    override fun command(binary: File, worker: CommandLineWorker, settings: CommandLineSettings, message: String): Pair<List<String>, String> {
        val command = mutableListOf(
            binary.path, "exec", "--json",
            "-C", Settings.PROJECT_DIRECTORY.path,
            "-s", "workspace-write",
            "-c", "model_reasoning_effort=${worker.effort}",
        )
        worker.model?.let { command += listOf("-m", it) }
        command += settings.extraArgs
        worker.conversationId?.let { command += listOf("resume", it) }
        command += "-"
        return command to message   // the message goes in on stdin
    }

    // ---- reading its output ----

    override fun readLine(line: JsonObject, worker: CommandLineWorker, turn: CommandLineTurn) {
        when (line.str("type")) {
            "thread.started" -> line.str("thread_id")?.let { worker.conversationId = it }
            "turn.completed" -> {
                turn.ok = true
                countTokens(line, worker)
            }
            "turn.failed" -> {
                turn.ok = false
                turn.error = line.sub("error")?.str("message") ?: line.toString()
            }
            "error" -> if (turn.error.isEmpty()) turn.error = line.str("message") ?: line.toString()
            "item.started" -> line.sub("item")?.let { readItem(it, worker, finished = false) }
            "item.completed" -> line.sub("item")?.let { readItem(it, worker, finished = true) }
        }
    }

    private fun countTokens(line: JsonObject, worker: CommandLineWorker) {
        val usage = line.sub("usage") ?: return
        val input = usage.long("input_tokens") ?: 0
        val output = usage.long("output_tokens") ?: 0
        worker.tokens += input + output - (usage.long("cached_input_tokens") ?: 0)
    }

    private fun readItem(item: JsonObject, worker: CommandLineWorker, finished: Boolean) {
        val summary = (item.str("command") ?: item.str("text") ?: "").replace('\n', ' ').take(120)
        worker.note = (item.str("type") ?: "") + " " + summary
        when (item.str("type")) {
            "command_execution" -> {
                val command = item.str("command") ?: ""
                worker.doing = if (finished) "thinking" else ActivityLabelService.verb(command)
                val file = ActivityLabelService.file(command)
                if (file.isNotEmpty()) worker.currentFile = file
            }
            "file_change" -> {
                worker.doing = if (finished) "thinking" else "editing"
                (item.arr("changes")?.lastOrNull() as? JsonObject)?.str("path")
                    ?.let { worker.currentFile = ActivityLabelService.base(it) }
            }
            "reasoning" -> worker.doing = "thinking"
            "agent_message" -> worker.doing = "replying"
        }
    }

    /** the plan's usage window, from the session file codex itself writes */
    override fun usage(worker: CommandLineWorker): Pair<Double, Long>? {
        val id = worker.conversationId ?: return null
        val session = File(Settings.HOME, ".codex/sessions").walkBottomUp()
            .firstOrNull { it.isFile && it.name.endsWith("$id.jsonl") } ?: return null
        val line = session.useLines { lines -> lines.lastOrNull { "\"rate_limits\":{" in it } } ?: return null
        return RATE_LIMIT.findAll(line)
            .map { it.groupValues[1].toDouble() to it.groupValues[2].toLong() * 1000 }
            .maxByOrNull { it.first }
    }

    // ---- accounts ----

    override fun recheckMs(settings: CommandLineSettings): Long? = if (settings.rotate.isEmpty()) null else 30 * 60_000L

    override fun rotateAccount(settings: CommandLineSettings, state: CommandLineState, who: String) =
        accounts.rotateAccount(settings, state, who)
}
