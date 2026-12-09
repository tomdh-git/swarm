package swarm.service.provider.commandline

import java.io.File
import kotlinx.coroutines.delay
import swarm.client.commandline.CommandLineErrorClassifier
import swarm.client.commandline.CommandLineProcessClient
import swarm.client.gate.GateClient
import swarm.model.review.GateResult
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineTurn
import swarm.model.provider.commandline.CommandLineWorker
import swarm.repository.project.ProjectFileRepository
import swarm.support.Logger
import swarm.support.Settings

/** How a job ended. */
sealed interface JobEnd {
    data object Passed : JobEnd
    data class Failed(val why: String) : JobEnd
    /** handed back without counting a failure: the tool cannot work now, or the operator dropped the job */
    data object Released : JobEnd
}

/**
 * Turns of one job until it ends. Each turn runs the tool once; a turn that ends early (an error, a denied tool call,
 * a failing check) is continued in the same conversation.
 */
class CommandLineJobService(
    private val tool: CommandLineProvider,
    private val state: CommandLineState,
    private val worker: CommandLineWorker,
    private val settings: () -> CommandLineSettings,
    private val process: CommandLineProcessClient,
    private val tuning: CommandLineTuningService,
    private val switchAccount: (CommandLineSettings, String) -> Boolean,
    private val save: () -> Unit,
) {
    /** what happens after a turn */
    private sealed interface Next {
        data class Turn(val message: String?, val delayMs: Long = 0) : Next
        data class End(val end: JobEnd) : Next
    }

    private var accountSwitches = 0

    suspend fun run(resumeMessage: String?): JobEnd {
        var message = resumeMessage
        while (!worker.dropped) {
            val binary = tool.binary() ?: break
            val next = oneTurn(binary, message)
            if (next is Next.End) return next.end
            next as Next.Turn
            message = next.message
            delay(next.delayMs)
        }
        return JobEnd.Released
    }

    private suspend fun oneTurn(binary: File, message: String?): Next {
        val current = settings()
        prepareTurn(binary, current)
        if (tool.missingModel != null && worker.model == null) return noModel(current, message)

        val progressBefore = ProjectFileRepository.mtime(worker.progressFile)
        val turn = runTool(binary, current, composeMessage(message))
        if (worker.dropped) return Next.End(JobEnd.Released)

        val saysDone = ProjectFileRepository.isDone(worker.progressFile)
        val check = if (saysDone) GateClient.run("0x${worker.rva}") else null
        if (check?.result is GateResult.Passed) return Next.End(JobEnd.Passed)
        val checkOutput = check?.let { (it.result as? GateResult.Crashed)?.detail ?: it.stdout.trim() } ?: ""

        if (!turn.ok && turn.error.isNotEmpty()) afterError(current, turn)?.let { return it }
        if ((state.usedPercent ?: 0.0) >= 100.0) return afterUsageWindowFull(current)
        return afterUnfinishedTurn(turn, progressBefore, saysDone, checkOutput)
    }

    private fun prepareTurn(binary: File, current: CommandLineSettings) {
        worker.turn++
        worker.effort = if (worker.turn >= 3) current.retryEffort else current.effort
        worker.model = tool.model(binary, current, worker.effort)
        state.model = worker.model ?: "default"
    }

    private fun composeMessage(message: String?): String {
        val text =
            if (worker.conversationId != null) message ?: "Continue this unit."
            else tool.openingMessage(worker) + runRules()
        return (text + worker.operatorNote).also { worker.operatorNote = "" }
    }

    private fun runTool(binary: File, current: CommandLineSettings, message: String): CommandLineTurn {
        val tokensBefore = worker.tokens
        val turn = process.run(tool, binary, worker, current, message, onStarted = save)
        state.tokens += worker.tokens - tokensBefore
        tool.usage(worker)?.let { (percent, reset) ->
            state.usedPercent = percent
            state.resetAt = reset
        }
        save()
        return turn
    }

    // ---- when the turn went wrong ----

    /** try another stored account; the job keeps its turn number */
    private fun switched(current: CommandLineSettings): Boolean {
        if (accountSwitches >= MAX_ACCOUNT_SWITCHES || !switchAccount(current, worker.name)) return false
        accountSwitches++
        worker.turn--
        return true
    }

    private fun giveUp(reason: String, until: Long? = null): Next {
        tuning.takeOut(tool, state, reason, until)
        return Next.End(JobEnd.Released)
    }

    private fun noModel(current: CommandLineSettings, message: String?): Next =
        if (switched(current)) Next.Turn(message, delayMs = 5_000) else giveUp(tool.missingModel!!)

    /** null when the error needs nothing special */
    private fun afterError(current: CommandLineSettings, turn: CommandLineTurn): Next? {
        val error = turn.error
        val oneLine = error.replace('\n', ' ')
        Logger.note("EXT-ERROR", worker.name, "${tool.id}: ${oneLine.take(200)}")

        if (tool.accountRefused(error)) {
            if (!switched(current)) return giveUp("no stored account works: ${oneLine.take(120)}")
            return Next.Turn("The account was switched. ${reread()}", delayMs = 5_000)
        }
        if (CommandLineErrorClassifier.needsSignIn(error)) return giveUp("needs sign-in: ${error.take(120)}")
        if (worker.conversationId != null && tool.conversationLost(error)) {
            Logger.note("CONV-LOST", worker.name, "${tool.id}: conversation not found, starting it over from the progress file")
            worker.conversationId = null
            return Next.Turn(null)
        }
        if (CommandLineErrorClassifier.isUsedUp(error) && switched(current)) {
            return Next.Turn("The last run stopped because the account's quota ran out; the account was switched. ${reread()}")
        }
        if (CommandLineErrorClassifier.isLimit(error)) {
            if (tuning.onLimit(tool, state, error)) return Next.End(JobEnd.Released)
            return Next.Turn("The last run stopped on a rate limit. Re-read your progress file and continue.", delayMs = 120_000)
        }
        return null
    }

    private fun afterUsageWindowFull(current: CommandLineSettings): Next {
        if (!switched(current)) return giveUp("usage window used up", state.resetAt)
        return Next.Turn("The account's quota ran out and the account was switched. ${reread()}")
    }

    private fun afterUnfinishedTurn(turn: CommandLineTurn, progressBefore: Long, saysDone: Boolean, checkOutput: String): Next {
        val progressed = ProjectFileRepository.mtime(worker.progressFile) > progressBefore
        worker.turnsWithoutProgress = if (progressed) 0 else worker.turnsWithoutProgress + 1

        if (!progressed && CommandLineErrorClassifier.isDenied(turn.error)) {
            return giveUp("tool calls are denied in headless mode: it needs permission rules")
        }
        if (worker.turnsWithoutProgress >= 3 || worker.turn >= MAX_TURNS) {
            val why = "${worker.turn} turns, ${worker.turnsWithoutProgress} without progress: ${turn.error.take(120)}"
            return Next.End(JobEnd.Failed(why))
        }
        val message = when {
            saysDone -> "Your DONE was rejected, the gate does not pass. Fix this, run the gate again, and only then set DONE:\n${checkOutput.take(2000)}"
            !turn.ok -> "The last run ended with an error (${turn.error.take(200)}). ${reread()}"
            else -> "The unit is not finished. Re-read docs/progress/oc_${worker.name}.md (## NEXT), continue, and finish with the gate."
        }
        return Next.Turn(message, delayMs = minOf(60_000L, 5_000L * (worker.turnsWithoutProgress + 1)))
    }

    // ---- texts ----

    private fun reread() = "Re-read docs/progress/oc_${worker.name}.md and continue the unit where it stopped."

    private fun runRules(): String {
        val root = Settings.PROJECT_DIRECTORY.path.replace('\\', '/')
        return "\n\nRUN RULES: you run unattended from the repository root $root. Never ask questions. Do not start subagents. Run no git commands, no ninja or build.bat. " +
            "Edit only the files this unit needs; never edit docs/RENDER_CHECKLIST.md or tick items. Your progress file is docs/progress/oc_${worker.name}.md: create it first with '## NEXT' as its first line, and update it after each step. " +
            "Finish only when `python tools/ctx/gate.py 0x${worker.rva}` prints GATE OK: then the line after '## NEXT' must be DONE, followed by a '## LIFTCHECK' section with that GATE OK line and a line 'CLOSES? YES'."
    }

    private companion object {
        const val MAX_ACCOUNT_SWITCHES = 4
        const val MAX_TURNS = 8
    }
}
