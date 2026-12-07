package swarm.core

import swarm.review.TextFile
import java.io.File

/** one finished process; `code` null = it could not start or was killed at the time limit */
data class ProcResult(val out: String, val err: String, val code: Int?)

/** a process in the repo, with what every tool of ours expects: UTF-8, and OCD_DIRECT (a tool we start writes the checklist itself instead of asking us to) */
private fun tool(cmd: List<String>) = ProcessBuilder(cmd).directory(Config.REPO).also { it.environment()["PYTHONUTF8"] = "1"; it.environment()["OCD_DIRECT"] = "1"; it.environment()["AGY_CLI_DISABLE_AUTO_UPDATE"] = "true" }   // agy's background updater opens its own console window

/** run a repo tool to completion (no time limit when `timeoutMs` is 0) */
fun exec(cmd: List<String>, timeoutMs: Long = 0): ProcResult = try {
    val p = tool(cmd).start(); p.outputStream.close()
    fun drain(s: java.io.InputStream, into: java.io.ByteArrayOutputStream) = Thread { runCatching { s.copyTo(into) } }.also { it.isDaemon = true; it.start() }
    val out = java.io.ByteArrayOutputStream(); val err = java.io.ByteArrayOutputStream()
    val readers = listOf(drain(p.inputStream, out), drain(p.errorStream, err))
    val done = if (timeoutMs <= 0) { p.waitFor(); true } else p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    if (!done) { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() }
    readers.forEach { it.join(if (done) 10_000 else 2_000) }
    ProcResult(TextFile.newlines(out.toString("UTF-8")), TextFile.newlines(err.toString("UTF-8")), if (done) p.exitValue() else null)
} catch (e: Exception) { ProcResult("", e.toString(), null) }

/** run a python tool of the repo, return stdout + exit code */
fun py(vararg args: String): Pair<String, Int?> = exec(listOf("python") + args).let { it.out to it.code }
fun pyDetached(vararg args: String) { try { tool(listOf("python") + args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().outputStream.close() } catch (_: Exception) {} }
