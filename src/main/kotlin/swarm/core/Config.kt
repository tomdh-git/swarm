package swarm.core

import java.io.File

/** Every setting in one typed place. Environment variables override the defaults (same names as the TypeScript daemon). */
object Config {
    private fun env(k: String) = System.getenv(k)
    private fun envLong(k: String, d: Long) = env(k)?.toLongOrNull() ?: d

    val SHADOW: Boolean = env("SHADOW") != null            // observe + journal only, never act
    val DIR: File = File(env("OCD_DIR") ?: "${System.getProperty("user.home")}/opencode-mcp-bridge")
    val REPO: File = File(env("OCD_REPO") ?: "${System.getProperty("user.home")}/Desktop/BlueySenseV2")
    val PROG: File = File(REPO, "docs/progress")
    val PORT: Int = envLong("OCD_PORT", 4777).toInt()
    val MAXRUN: Int = envLong("MAXRUN", 4).toInt()
    val TOPUP: Int = envLong("TOPUP", 3).toInt()
    val STALL_MS: Long = envLong("STALL_S", 240) * 1000
    val MIN_GAP_MS: Long = envLong("MIN_GAP_S", 20) * 1000
    val CTX_MAX: Long = envLong("CTX_MAX", 150_000)
    val MAX_ROT: Int = envLong("MAX_ROT", 3).toInt()
    const val NOPROG_MAX = 6
    const val FAIL_ROTATE = 6
    /** tick a finished unit's item as soon as it finishes (0 = only when a pass is asked for) */
    val AUTO_TICK: Boolean = env("AUTO_TICK") != "0"
    /** full tick pass over every finished report, this often (0 = off) */
    val TICK_EVERY_MS: Long = envLong("TICK_EVERY_S", 600) * 1000
    /** gate runs (MSVC compiles) at once */
    val GATE_PAR: Int = envLong("GATE_PAR", 2).toInt().coerceAtLeast(1)
    val GATE_TIMEOUT_MS: Long = envLong("GATE_TIMEOUT_S", 1200) * 1000
    const val KILO_PROVIDER = "kilo"
    val HOME: File = File(System.getProperty("user.home"))

    const val RULES = "Rules: never ask questions; do NOT spawn subagents (task tool: they hit rate limits); never use tools.rtools.* (use bash with python tools/sigs/*.py and rdis.exe); create/append your progress file after every step; when truly finished set ## NEXT to start with DONE. To syntax-check C++ run only `python tools/cppsyntax.py <file.cpp>`; never run cmd /c, vcvars, cl, start, explorer or open files with a program (it launches Visual Studio)."
    const val NOQ = "Orchestrator: do not ask questions, nobody answers during the run. Choose the most conservative reading of the unit prompt, write the assumption into your progress file as [UNVERIFIED: 0xrva question] if it matters, and continue the unit."
}
