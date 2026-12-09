package swarm.service.provider.commandline.antigravity

import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import swarm.client.antigravity.BrowserBlockClient
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineTurn
import swarm.model.provider.commandline.CommandLineWorker
import swarm.service.provider.commandline.CommandLineProvider
import swarm.service.worker.ActivityLabelService
import swarm.support.Settings
import toolkit.json.long
import toolkit.json.str
import toolkit.json.sub

/** Gemini through Antigravity: `agy -p`. */
object AntigravityProvider : CommandLineProvider("agy", "Antigravity", "Antigravity (Gemini)") {
    private val accounts = AntigravityAccountService({ binary() }, { env })

    private val REFUSED = Regex(
        "eligibility check failed|not eligible for antigravity|authentication required|not logged in|\\b401\\b|please (sign|log) ?in",
        RegexOption.IGNORE_CASE,
    )
    private val CONVERSATION_LOST =
        Regex("conversation.{0,60}(not found|does not exist|no such|unknown|invalid)", RegexOption.IGNORE_CASE)
    private val GEMINI_VERSION = Regex("gemini-(\\d+(?:\\.\\d+)?)")

    @Volatile private var modelNames: List<String> = emptyList()
    @Volatile private var modelsListedAt = 0L

    // ---- setup ----

    override val defaults = buildJsonObject {
        put("enabled", true)
        put("signIn", false)
        put("start", 1)
        put("max", 4)
        put("effort", "medium")
        put("retryEffort", "high")
        put("model", JsonNull)
        put("timeoutMin", 45)
        put("prefer", buildJsonArray {
            add("hydrogen")
            add("flash")
        })
        put("extraArgs", buildJsonArray { })
    }

    /**
     * When a saved login cannot be reused, `agy -p` starts a sign-in by itself and opens a browser page. Until the
     * operator says they are ready to sign in ("signIn" in providers.json), no agy we start can open one.
     */
    override val env: Map<String, String>
        get() {
            val own = mapOf("AGY_CLI_DISABLE_AUTO_UPDATE" to "true")
            return if (maySignIn()) own else own + BrowserBlockClient.environment()
        }

    private fun maySignIn() = workers.settingsOf(id)?.signIn == true

    /** AGY_BIN: an agy installed from inside the Claude app lives in a folder only that app sees */
    override fun binary(): File? {
        // without the block in place agy is not run at all while the operator is away
        if (!maySignIn() && !BrowserBlockClient.ready()) return null
        val configured = System.getenv("AGY_BIN")?.let { File(it) }?.takeIf { it.isFile }
        if (configured != null) return configured
        val localData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            ?: (System.getProperty("user.home") + "/AppData/Local")
        return listOf("agy.exe", "agy.cmd").map { File(localData, "agy/bin/$it") }.firstOrNull { it.isFile }
    }

    // ---- the model ----

    /** no Gemini in `agy models` means the account is not signed in */
    override val missingModel = "no preferred Gemini model in `agy models` (not signed in?)"

    /** the newest Gemini of the first preferred family that has one, at the wanted effort */
    override fun model(binary: File, settings: CommandLineSettings, effort: String): String? {
        settings.model?.let { return it }
        refreshModelNames(binary)
        for (family in settings.prefer) {
            val newest = modelNames
                .filter { family in it }
                .groupBy { GEMINI_VERSION.find(it)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0 }
                .maxByOrNull { it.key }
                ?.value ?: continue
            return newest.find { it.endsWith("-$effort") } ?: newest.find { it.endsWith("-medium") } ?: newest.first()
        }
        return null
    }

    /** at most once an hour, unless the last try listed nothing */
    private fun refreshModelNames(binary: File) {
        if (System.currentTimeMillis() - modelsListedAt <= 3_600_000) return
        modelsListedAt = System.currentTimeMillis()
        modelNames = listModels(binary)
        if (modelNames.isEmpty()) modelsListedAt = 0
    }

    private fun listModels(binary: File): List<String> = runCatching {
        val builder = ProcessBuilder(binary.path, "models").directory(Settings.PROJECT_DIRECTORY).redirectErrorStream(true)
        builder.environment().putAll(env)
        val process = builder.start()
        process.outputStream.close()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        process.waitFor()
        output.lines().mapNotNull { Regex("^\\s*(gemini-[a-z0-9.\\-]+)").find(it)?.groupValues?.get(1) }
    }.getOrDefault(emptyList())

    // ---- one turn ----

    /** the command line has a length limit, so the tool is told to read the prompt file instead */
    override fun openingMessage(worker: CommandLineWorker) =
        "Read the file docs/progress/_p_${worker.name}.txt completely and carry out the unit it describes."

    override fun command(binary: File, worker: CommandLineWorker, settings: CommandLineSettings, message: String): Pair<List<String>, String> {
        val command = mutableListOf(
            binary.path, "-p", message,
            "--output-format", "stream-json",
            "--print-timeout", "${settings.timeoutMin}m",
        )
        worker.model?.let { command += listOf("--model", it) }
        worker.conversationId?.let { command += listOf("--conversation", it) }
        command += settings.extraArgs
        return command to ""
    }

    // ---- reading its output ----

    override fun readLine(line: JsonObject, worker: CommandLineWorker, turn: CommandLineTurn) {
        findText(line, "conversation_id")?.let { worker.conversationId = it }
        line.sub("step_update")?.let { readStep(it, worker) }

        val result = line.sub("result") ?: line.takeIf { it["status"] != null && it["conversation_id"] != null }
        if (result != null && result["status"] != null) {
            readResult(result, worker, turn)
        } else {
            readActivity(line, worker)
        }
    }

    private fun readStep(step: JsonObject, worker: CommandLineWorker) {
        val state = step.str("state") ?: ""
        when (step.str("step_type")) {
            "tool" -> if (state == "ACTIVE") {
                worker.runningTool = step.str("tool_name") ?: "tool"
                worker.toolStartedAt = System.currentTimeMillis()
            } else {
                worker.runningTool = ""
            }
            "agent_response" -> if (state == "DONE") measureSpeed(step, worker)
        }
    }

    private fun measureSpeed(step: JsonObject, worker: CommandLineWorker) {
        val usage = step.sub("usage")
        val tokens = (usage?.long("output_tokens") ?: 0L) + (usage?.long("thinking_tokens") ?: 0L)
        val seconds = (step["duration_seconds"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        worker.generatedTokens += tokens
        if (seconds > 0) {
            worker.tokensPerSecond = tokens / seconds
            worker.speedMeasuredAt = System.currentTimeMillis()
        }
    }

    private fun readResult(result: JsonObject, worker: CommandLineWorker, turn: CommandLineTurn) {
        val status = result.str("status") ?: ""
        turn.ok = status == "SUCCESS"
        if (!turn.ok) turn.error = (result.str("error") ?: "") + " [$status]"
        result.sub("usage")?.long("total_tokens")?.let { worker.tokens += it }
    }

    private fun readActivity(line: JsonObject, worker: CommandLineWorker) {
        worker.note = (line.str("type") ?: line.str("event") ?: "") + " " + line.toString().take(120)
        val input = findToolInput(line)
        if (input == null) {
            worker.doing = "thinking"
            return
        }
        val (what, file) = ActivityLabelService.describe(input)
        worker.doing = what
        if (file.isNotEmpty()) worker.currentFile = file
    }

    /** the nested object that looks like a tool input */
    private fun findToolInput(element: JsonElement): JsonObject? = when (element) {
        is JsonObject ->
            if (element.str("command") != null || element.str("path") != null || element.str("file_path") != null) element
            else element.values.firstNotNullOfOrNull { findToolInput(it) }
        is JsonArray -> element.firstNotNullOfOrNull { findToolInput(it) }
        else -> null
    }

    private fun findText(element: JsonElement, key: String): String? = when (element) {
        is JsonObject -> element.str(key) ?: element.values.firstNotNullOfOrNull { findText(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findText(it, key) }
        else -> null
    }

    // ---- accounts ----

    override fun accountRefused(error: String) = REFUSED.containsMatchIn(error)

    override fun conversationLost(error: String) = CONVERSATION_LOST.containsMatchIn(error)

    override fun recheckMs(settings: CommandLineSettings): Long? = if (settings.rotate.isEmpty()) null else 30 * 60_000L

    override fun rotateAccount(settings: CommandLineSettings, state: CommandLineState, who: String) =
        accounts.rotateAccount(settings, state, who)

    override fun usage(worker: CommandLineWorker) = accounts.usage()
}
