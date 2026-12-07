package swarm.providers.cli

import swarm.core.Config
import swarm.core.JSON
import swarm.core.Log
import swarm.core.arr
import swarm.core.exec
import swarm.core.long
import swarm.core.str
import swarm.core.sub
import swarm.workers.ActivityLabels
import kotlinx.serialization.json.*
import java.io.File

object Codex : CliProvider("codex", "ChatGPT", "ChatGPT (Codex)") {
    override val defaults = buildJsonObject { put("enabled", true); put("start", 1); put("max", 3); put("effort", "medium"); put("retryEffort", "high"); put("model", JsonNull); put("timeoutMin", 45) }

    /** the codex-multi-auth pool: only switch when some enabled account still has room */
    override fun rotateAccount(spec: CliSpec, state: CliState, who: String): Boolean {
        if (room() != true) return false
        val r = exec(spec.rotate, 120_000)
        Log.note("ROTATE", who, "codex: exit ${r.code} ${masked(r.out + r.err).replace('\n', ' ').trim().takeLast(160)}")
        return r.code == 0
    }
    override fun binary(): File? = File(System.getenv("LOCALAPPDATA") ?: "", "OpenAI/Codex/bin").listFiles()?.map { File(it, "codex.exe") }?.filter { it.isFile }?.maxByOrNull { it.lastModified() }
    override fun command(bin: File, w: CliWorker, s: CliSpec, message: String): Pair<List<String>, String> {
        val c = mutableListOf(bin.path, "exec", "--json", "-C", Config.REPO.path, "-s", "workspace-write", "-c", "model_reasoning_effort=${w.effort}")
        w.model?.let { c += listOf("-m", it) }; c += s.extraArgs
        w.conv?.let { c += listOf("resume", it) }; c += "-"
        return c to message
    }
    override fun parse(o: JsonObject, w: CliWorker, t: CliTurn) {
        when (o.str("type")) {
            "thread.started" -> o.str("thread_id")?.let { w.conv = it }
            "turn.completed" -> { t.ok = true; o.sub("usage")?.let { w.tokens += (it.long("input_tokens") ?: 0) + (it.long("output_tokens") ?: 0) - (it.long("cached_input_tokens") ?: 0) } }
            "turn.failed" -> { t.ok = false; t.error = o.sub("error")?.str("message") ?: o.toString() }
            "error" -> if (t.error.isEmpty()) t.error = o.str("message") ?: o.toString()
            "item.started", "item.completed" -> o.sub("item")?.let { i ->
                w.note = (i.str("type") ?: "") + " " + (i.str("command") ?: i.str("text") ?: "").replace('\n', ' ').take(120)
                val done = o.str("type") == "item.completed"
                when (i.str("type")) {
                    "command_execution" -> { val c = i.str("command") ?: ""; w.doing = if (done) "thinking" else ActivityLabels.verb(c); ActivityLabels.file(c).let { if (it.isNotEmpty()) w.onFile = it } }
                    "file_change" -> { w.doing = if (done) "thinking" else "editing"; (i.arr("changes")?.lastOrNull() as? JsonObject)?.str("path")?.let { w.onFile = ActivityLabels.base(it) } }
                    "reasoning" -> w.doing = "thinking"
                    "agent_message" -> w.doing = "replying"
                }
            }
        }
    }
    /** true when some enabled account of the codex-multi-auth pool has room (refreshed live), false when all are used up, null when the tool does not answer */
    private fun room(): Boolean? {
        val cmd = File(System.getenv("APPDATA") ?: "", "npm/codex-multi-auth.cmd").path
        val r = exec(listOf("cmd", "/c", cmd, "limits", "--json", "--refresh"), 90_000)
        val json = r.out.substring(r.out.indexOf('{').takeIf { it >= 0 } ?: return null)
        val used = runCatching { JSON.parseToJsonElement(json).jsonObject.arr("accounts")?.map { it.jsonObject }?.filter { (it["enabled"] as? JsonPrimitive)?.booleanOrNull != false }
            ?.mapNotNull { it.sub("quota")?.sub("primary")?.let { p -> (p["usedPercent"] as? JsonPrimitive)?.doubleOrNull } } }.getOrNull() ?: return null
        return if (used.isEmpty()) null else used.min() < 97.0
    }
    /** the plan's usage window, from the session file codex itself writes */
    override fun usage(w: CliWorker): Pair<Double, Long>? {
        val id = w.conv ?: return null
        val f = File(Config.HOME, ".codex/sessions").walkBottomUp().firstOrNull { it.isFile && it.name.endsWith("$id.jsonl") } ?: return null
        val line = f.useLines { ls -> ls.lastOrNull { "\"rate_limits\":{" in it } } ?: return null
        return Regex("\"used_percent\":([0-9.]+),\"window_minutes\":\\d+,\"resets_at\":(\\d+)").findAll(line).map { it.groupValues[1].toDouble() to it.groupValues[2].toLong() * 1000 }.maxByOrNull { it.first }
    }
}
