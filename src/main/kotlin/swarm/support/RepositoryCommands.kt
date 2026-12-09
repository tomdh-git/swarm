package swarm.support

import toolkit.process.ProcessResult
import toolkit.process.ProcessRunner

/**
 * Programs run in the project, with what every tool of ours expects: UTF-8, OCD_DIRECT (a tool we start writes the
 * checklist itself instead of asking us to), and no background updater of agy (it opens its own console window).
 */
val projectRunner = ProcessRunner(
    directory = { Settings.PROJECT_DIRECTORY },
    environment = mapOf(
        "PYTHONUTF8" to "1",
        "OCD_DIRECT" to "1",
        "AGY_CLI_DISABLE_AUTO_UPDATE" to "true",
    ),
)

/** run to completion; no time limit when `timeoutMs` is 0 */
fun exec(command: List<String>, timeoutMs: Long = 0, extra: Map<String, String> = emptyMap()): ProcessResult =
    projectRunner.run(command, timeoutMs, extra)

/** run a python tool of the project: its output and exit code */
fun py(vararg arguments: String): Pair<String, Int?> =
    exec(listOf("python") + arguments).let { it.out to it.code }

fun pyDetached(vararg arguments: String) = projectRunner.startDetached(listOf("python") + arguments)
