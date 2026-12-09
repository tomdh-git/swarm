package swarm.model.provider.commandline

import java.io.File
import swarm.support.Settings

/** One job being done by a command-line tool. Every run of the program is one turn of one conversation. */
class CommandLineWorker(
    /** the job's name */
    val name: String,
    /** the tool's id */
    val provider: String,
) {
    @Volatile var conversationId: String? = null
    @Volatile var process: Process? = null
    @Volatile var turn = 0
    @Volatile var turnsWithoutProgress = 0
    @Volatile var effort = ""
    @Volatile var model: String? = null
    @Volatile var dropped = false
    /** added to the next message, then cleared */
    @Volatile var operatorNote = ""

    // ---- what it is doing ----
    val startedAt = System.currentTimeMillis()
    @Volatile var lastOutputAt = System.currentTimeMillis()
    /** the last output that was real work: a reconnect loop prints, but does not move this */
    @Volatile var lastWorkAt = System.currentTimeMillis()
    @Volatile var note = "starting"
    @Volatile var doing = "starting"
    @Volatile var currentFile = ""
    @Volatile var runningTool = ""
    @Volatile var toolStartedAt = 0L

    // ---- tokens ----
    @Volatile var tokens = 0L
    @Volatile var generatedTokens = 0L
    @Volatile var tokensPerSecond = 0.0
    @Volatile var speedMeasuredAt = 0L

    val progressFile get() = File(Settings.PROGRESS_DIRECTORY, "oc_$name.md")
    val promptFile get() = File(Settings.PROGRESS_DIRECTORY, "_p_$name.txt")
    val rva get() = name.removePrefix("U-E").substringAfter('.')
}
