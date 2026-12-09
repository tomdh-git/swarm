package swarm.service.provider.commandline

import java.io.File
import kotlinx.serialization.json.JsonObject
import swarm.model.provider.Provider
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineTurn
import swarm.model.provider.commandline.CommandLineWorker

/**
 * The template for a command-line tool that takes whole jobs. What is special about one tool lives in its subclass;
 * everything else is in CommandLineWorkerService.
 *
 * To add one: write a subclass in this folder and list it in CommandLineWorkerService.tools. The four abstract members are
 * required; override the rest only if the tool needs it.
 */
abstract class CommandLineProvider(
    override val id: String,
    override val label: String,
    override val title: String,
) : Provider {
    /** the pool that runs this tool; set when the pool is built */
    internal lateinit var workers: CommandLineWorkerService

    override fun status(activeWorkers: Int) = workers.statusOf(this, activeWorkers)

    // ---- required ----

    /** its entry in a new providers.json */
    abstract val defaults: JsonObject

    /** the installed program, or null */
    abstract fun binary(): File?

    /** the command line for one turn, and the text to feed on stdin */
    abstract fun command(
        binary: File,
        worker: CommandLineWorker,
        settings: CommandLineSettings,
        message: String,
    ): Pair<List<String>, String>

    /** read one line of the tool's JSON output into the worker and the turn */
    abstract fun readLine(line: JsonObject, worker: CommandLineWorker, turn: CommandLineTurn)

    // ---- optional ----

    open val env: Map<String, String> = emptyMap()

    /** the message that starts a job */
    open fun openingMessage(worker: CommandLineWorker): String = worker.promptFile.readText()

    /** percent of the usage window used, and its reset time in ms */
    open fun usage(worker: CommandLineWorker): Pair<Double, Long>? = null

    open fun model(binary: File, settings: CommandLineSettings, effort: String): String? = settings.model

    /** set when the tool cannot run without a model name: the reason to report when none is found */
    open val missingModel: String? = null

    open fun conversationLost(error: String): Boolean = false

    // ---- several stored accounts (only used when providers.json gives a "rotate" command) ----

    /** switch to an account with room; true when the job can go on */
    open fun rotateAccount(settings: CommandLineSettings, state: CommandLineState, who: String): Boolean = false

    /** this error means the account itself cannot be used */
    open fun accountRefused(error: String): Boolean = false

    /** the longest to stay "out" before trying the accounts again; null = trust the reset time */
    open fun recheckMs(settings: CommandLineSettings): Long? = null
}
