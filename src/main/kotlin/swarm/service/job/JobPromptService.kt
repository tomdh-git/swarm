package swarm.service.job

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.py

/** The first message of a job, written by the project's own tools. */
object JobPromptService {
    /** a whole-function item, as opposed to a plan or chunk item */
    private val WHOLE_FUNCTION = Regex("^X[0-9][.][0-9a-f]+$")

    fun isWholeFunction(itemId: String) = WHOLE_FUNCTION.matches(itemId)

    /** the prompt file for a checklist item, or null when the tools produced none */
    suspend fun build(itemId: String): File? {
        val promptFile = File(Settings.PROGRESS_DIRECTORY, "_p_U-E$itemId.txt")
        withContext(Dispatchers.IO) {
            py("tools/mkeasy.py", itemId)
            if (isWholeFunction(itemId) && promptFile.exists()) addStaticPack(itemId, promptFile)
        }
        if (!promptFile.exists()) {
            Logger.log("no prompt for", itemId)
            return null
        }
        return promptFile
    }

    /** whole-function items get facts computed by programs (tools/ctx/pack.py), which the agent reads first */
    private fun addStaticPack(itemId: String, promptFile: File) {
        val rva = itemId.substringAfter('.')
        py("tools/ctx/pack.py", "build", "0x$rva")
        // mkprompt rewrites the prompt with the pack inlined; only when it did not is the agent told to read the file
        val rewritten = py("tools/ctx/mkprompt.py", itemId).first.contains("prompt rewritten")
        if (rewritten || !File(Settings.PROJECT_DIRECTORY, "docs/progress/pack/$rva.md").exists()) return
        promptFile.appendText(System.lineSeparator() + packNote(rva) + System.lineSeparator())
    }

    private fun packNote(rva: String) =
        "PACK: docs/progress/pack/$rva.md was computed by programs from the exe (listing, callers, callee status, " +
            "strings, field accesses, closest finished lift). Read it FIRST and do not recompute what it states; " +
            "think only about its [open] decisions. Finish with python tools/ctx/gate.py 0x$rva (one line) before " +
            "writing CLOSES? YES. Keep reply text to 2 short lines between tool calls (no analysis in text); a small " +
            "function must take under 12 turns. See the Speed rules in docs/OPENCODE_BRIEF.md."
}
