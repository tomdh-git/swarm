package swarm.support

import java.io.File

/** Every setting in one typed place. Environment variables override the defaults. */
object Settings {
    // ---- where things are ----
    val HOME: File = File(System.getProperty("user.home"))
    val STATE_DIRECTORY: File = File(text("OCD_DIR") ?: "$HOME/opencode-mcp-bridge")
    val PROJECT_DIRECTORY: File = File(text("OCD_REPO") ?: "$HOME/Desktop/BlueySenseV2")
    val PROGRESS_DIRECTORY: File = File(PROJECT_DIRECTORY, "docs/progress")
    val PORT: Int = number("OCD_PORT", 4777).toInt()

    /** observe and journal only, never act */
    val SHADOW: Boolean = text("SHADOW") != null

    // ---- how many workers ----
    val MAX_RUNNING: Int = number("MAXRUN", 4).toInt()
    val MIN_QUEUED_JOBS: Int = number("TOPUP", 3).toInt()

    // ---- when a worker is in trouble ----
    val STALL_MS: Long = number("STALL_S", 240) * 1000
    val MIN_GAP_MS: Long = number("MIN_GAP_S", 20) * 1000
    val MAX_CONTEXT_TOKENS: Long = number("CTX_MAX", 150_000)
    val MAX_REPLACEMENTS: Int = number("MAX_ROT", 3).toInt()
    const val MAX_SENDS_WITHOUT_PROGRESS = 6
    const val FAILURES_BEFORE_REPLACING = 6

    // ---- when a job is given up, however busy its worker looks (0 = no limit) ----
    val MAX_JOB_MS: Long = number("MAX_JOB_MIN", 60) * 60_000
    /** failed behaviour checks in one run; every lift that ever passed needed 20 or fewer */
    val MAX_BEHAVIOUR_FAILURES: Int = number("MAX_EQUIV_FAILS", 20).toInt()

    // ---- ticking finished items ----

    /** tick a finished unit's item as soon as it finishes (0 = only when a pass is asked for) */
    val AUTO_TICK: Boolean = text("AUTO_TICK") != "0"
    /** a pass over every finished report, this often (0 = off) */
    val TICK_EVERY_MS: Long = number("TICK_EVERY_S", 600) * 1000
    /** gate runs (compiles) at once */
    val PARALLEL_CHECKS: Int = number("GATE_PAR", 4).toInt().coerceAtLeast(1)
    val GATE_TIMEOUT_MS: Long = number("GATE_TIMEOUT_S", 1200) * 1000

    // ---- texts sent to workers ----
    const val RULES =
        "Rules: never ask questions; do NOT spawn subagents (task tool: they hit rate limits); never use tools.rtools.* " +
            "(use bash with python tools/sigs/*.py and rdis.exe); create/append your progress file after every step; " +
            "when truly finished set ## NEXT to start with DONE. To syntax-check C++ run only " +
            "`python tools/cppsyntax.py <file.cpp>`; never run cmd /c, vcvars, cl, start, explorer or open files with a " +
            "program (it launches Visual Studio)."

    const val NO_QUESTIONS_REPLY =
        "Orchestrator: do not ask questions, nobody answers during the run. Choose the most conservative reading of " +
            "the unit prompt, write the assumption into your progress file as [UNVERIFIED: 0xrva question] if it " +
            "matters, and continue the unit."

    private fun text(name: String): String? = System.getenv(name)

    private fun number(name: String, otherwise: Long): Long = text(name)?.toLongOrNull() ?: otherwise
}
