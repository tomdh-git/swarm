package toolkit.process

import toolkit.files.TextFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** one finished process; `code` null = it could not start or was killed at the time limit */
data class ProcessResult(val out: String, val err: String, val code: Int?)

/** Runs programs in one folder with one set of extra environment variables. */
class ProcessRunner(
    private val directory: () -> File,
    private val environment: Map<String, String> = emptyMap(),
) {
    /** a process ready to start */
    fun builder(command: List<String>, extra: Map<String, String> = emptyMap()): ProcessBuilder =
        ProcessBuilder(command).directory(directory()).also { it.environment().putAll(environment + extra) }

    /** run to completion; no time limit when `timeoutMs` is 0. Never throws. */
    fun run(command: List<String>, timeoutMs: Long = 0, extra: Map<String, String> = emptyMap()): ProcessResult = try {
        val process = builder(command, extra).start()
        process.outputStream.close()
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val readers = listOf(drain(process.inputStream, out), drain(process.errorStream, err))

        val finished = waitFor(process, timeoutMs)
        if (!finished) process.toHandle().killTree()
        readers.forEach { it.join(if (finished) 10_000 else 2_000) }

        ProcessResult(text(out), text(err), if (finished) process.exitValue() else null)
    } catch (e: Exception) {
        ProcessResult("", e.toString(), null)
    }

    /** start and forget: the output is thrown away */
    fun startDetached(command: List<String>) {
        runCatching {
            val process = builder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
            process.outputStream.close()
        }
    }

    private fun waitFor(process: Process, timeoutMs: Long): Boolean {
        if (timeoutMs > 0) return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        process.waitFor()
        return true
    }

    private fun drain(from: InputStream, into: ByteArrayOutputStream): Thread =
        daemonThread { runCatching { from.copyTo(into) } }

    private fun text(bytes: ByteArrayOutputStream) = TextFile.newlines(bytes.toString("UTF-8"))
}

/** the process and everything it started */
fun ProcessHandle.killTree() {
    descendants().forEach { it.destroyForcibly() }
    destroyForcibly()
}

/** a started thread that does not keep the program alive */
fun daemonThread(work: () -> Unit): Thread =
    Thread(work).also {
        it.isDaemon = true
        it.start()
    }
