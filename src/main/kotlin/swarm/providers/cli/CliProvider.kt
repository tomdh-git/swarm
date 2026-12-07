package swarm.providers.cli

import swarm.core.Config
import kotlinx.serialization.json.JsonObject
import java.io.File

/** A command-line tool that takes whole units: what is special about one tool lives in its subclass, everything else in CliWorkers.
 *  To add one: write the subclass in this folder and name it in CliWorkers.clis. */
abstract class CliProvider(val id: String, /** short name for a dashboard column */ val label: String, val title: String) {
    /** its entry in a new providers.json */
    abstract val defaults: JsonObject
    /** the installed program, or null */
    abstract fun binary(): File?
    /** command line for one turn, and the text to feed on stdin */
    abstract fun command(bin: File, w: CliWorker, s: CliSpec, message: String): Pair<List<String>, String>
    /** read one line of the tool's JSON stream into the worker and the turn */
    abstract fun parse(o: JsonObject, w: CliWorker, t: CliTurn)

    open val env: Map<String, String> = emptyMap()
    /** the message that starts a unit */
    open fun opening(w: CliWorker): String = w.prompt.readText()
    /** (percent of the usage window used, reset time in ms) */
    open fun usage(w: CliWorker): Pair<Double, Long>? = null
    open fun model(bin: File, s: CliSpec, effort: String): String? = s.model
    /** set when the tool cannot run without a model name: the reason to report when none is found */
    open val missingModel: String? = null

    // ---- several stored accounts (only used when providers.json gives a "rotate" command)
    /** switch to an account with room; true = the unit can go on */
    open fun rotateAccount(spec: CliSpec, state: CliState, who: String): Boolean = false
    /** this error means the account itself cannot be used */
    open fun accountRefused(error: String): Boolean = false
    open fun conversationLost(error: String): Boolean = false
    /** longest time to stay "out" before trying the accounts again; null = trust the reset time */
    open fun recheckMs(spec: CliSpec): Long? = null

    protected fun masked(text: String) = text.replace(Regex("[A-Za-z0-9._%+-]+@"), "***@")
}

/** one tool's entry in providers.json */
class CliSpec(val enabled: Boolean, val start: Int, val max: Int, val effort: String, val retryEffort: String, val model: String?, val timeoutMin: Long, val extraArgs: List<String>, val prefer: List<String>,
    /** the command that switches the tool to another stored account when this one's quota is gone (Antigravity: `agy-auth switch {n}`); empty = no rotation */
    val rotate: List<String>)

/** one usage window of an account: how full it is, and when it empties again (epoch ms, 0 = not told) */
data class Window(val usedPct: Double, val resetAt: Long)

const val FULL_PCT = 97.0

/** one account: 0 when no window is full; otherwise the time its LAST full window empties, or null when that is not told */
fun readyAt(windows: List<Window>): Long? {
    val full = windows.filter { it.usedPct >= FULL_PCT }
    if (full.isEmpty()) return 0
    return if (full.any { it.resetAt <= 0 }) null else full.maxOf { it.resetAt }
}

/** several accounts, none with room: the first time one of them can work again, or null when none says */
fun soonestReset(accounts: List<List<Window>>, now: Long): Long? = accounts.mapNotNull { readyAt(it) }.filter { it > now }.minOrNull()

/** when to try an out provider again: at its planned time, or right after a reset that comes sooner */
fun nextTry(now: Long, planned: Long, reset: Long?): Long = if (reset != null && reset > now) minOf(planned, reset + 5_000) else planned

class CliState {
    /** set by a rotation that found no account with room: the first reset among them */
    @Volatile var nextReset: Long? = null
    @Volatile var target = 0; @Volatile var outUntil = 0L; @Volatile var outWhy = ""; @Volatile var done = 0; @Volatile var failed = 0
    @Volatile var wins = 0; @Volatile var limitStreak = 0; @Volatile var failStreak = 0; @Volatile var usedPct: Double? = null; @Volatile var resetAt: Long? = null
    @Volatile var tokens = 0L; @Volatile var model: String? = null
}

class CliWorker(val name: String, val provider: String) {
    @Volatile var conv: String? = null; @Volatile var proc: Process? = null; @Volatile var turn = 0; @Volatile var noProg = 0
    @Volatile var effort = ""; @Volatile var model: String? = null; @Volatile var started = System.currentTimeMillis(); @Volatile var lastOut = System.currentTimeMillis()
    /** from the tool's stream: tokens/s and size of the last finished reply, tokens generated so far, the tool call now running */
    @Volatile var rate = 0.0; @Volatile var rateAt = 0L; @Volatile var genTokens = 0L; @Volatile var toolOpen = ""; @Volatile var toolAt = 0L
    /** the last time the tool produced real work (any output line that is not an error/reconnect line); a reconnect loop moves lastOut but not this */
    @Volatile var lastGood = System.currentTimeMillis()
    @Volatile var note = "starting"; @Volatile var doing = "starting"; @Volatile var onFile = ""
    @Volatile var tokens = 0L; @Volatile var dropped = false; @Volatile var extra = ""
    val file get() = File(Config.PROG, "oc_$name.md")
    val prompt get() = File(Config.PROG, "_p_$name.txt")
    val rva get() = name.removePrefix("U-E").substringAfter('.')
}

/** what one turn produced */
class CliTurn { var ok = false; var error = ""; var code = -1 }
