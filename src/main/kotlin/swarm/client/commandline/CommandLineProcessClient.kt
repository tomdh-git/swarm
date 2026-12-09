package swarm.client.commandline

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import toolkit.process.daemonThread
import toolkit.process.killTree
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineTurn
import swarm.model.provider.commandline.CommandLineWorker
import swarm.service.provider.commandline.CommandLineProvider
import toolkit.json.JSON
import swarm.support.Settings
import toolkit.json.str

/** Running one turn of a command-line tool: start it, feed it, read its output until it ends. */
class CommandLineProcessClient(private val scope: CoroutineScope) {
    private val logDirectory = File(Settings.PROGRESS_DIRECTORY, "ext")

    fun prepare() {
        logDirectory.mkdirs()
    }

    /** blocks until the process ends; `onStarted` is called once it runs */
    fun run(
        tool: CommandLineProvider,
        binary: File,
        worker: CommandLineWorker,
        settings: CommandLineSettings,
        message: String,
        onStarted: () -> Unit,
    ): CommandLineTurn {
        val turn = CommandLineTurn()
        val log = File(logDirectory, "${worker.name}.${tool.id}.log")
        val (command, input) = tool.command(binary, worker, settings, message)
        val process = start(tool, command)
        log.appendText("\n--- turn ${worker.turn} ${java.time.Instant.now()} effort=${worker.effort} model=${worker.model ?: "default"}\n")
        worker.process = process
        worker.lastOutputAt = System.currentTimeMillis()
        onStarted()

        val errors = StringBuilder()
        val errorReader = daemonThread { readErrors(process, worker, log, errors) }
        val timeLimit = scope.launch {
            delay(settings.timeoutMin * 60_000 + 60_000)
            if (process.isAlive) process.toHandle().killTree()
        }
        try {
            daemonThread { runCatching { process.outputStream.use { it.write(input.toByteArray()) } } }
            process.inputStream.bufferedReader().forEachLine { readOutput(tool, it, worker, turn, log) }
            turn.exitCode = process.waitFor()
            errorReader.join(2000)
        } finally {
            timeLimit.cancel()
            if (process.isAlive) process.toHandle().killTree()
            worker.process = null
        }
        judge(turn, synchronized(errors) { errors.toString().takeLast(1500).trim() })
        return turn
    }

    private fun start(tool: CommandLineProvider, command: List<String>): Process {
        // not the project runner: a worker must not get OCD_DIRECT, which lets a tool write the checklist itself
        val builder = ProcessBuilder(command).directory(Settings.PROJECT_DIRECTORY)
        builder.environment()["PYTHONUTF8"] = "1"
        builder.environment().putAll(tool.env)
        return builder.start()
    }

    /** keep the end of the error output: it says why a turn failed */
    private fun readErrors(process: Process, worker: CommandLineWorker, log: File, errors: StringBuilder) {
        runCatching {
            process.errorStream.bufferedReader().forEachLine { line ->
                synchronized(errors) {
                    errors.appendLine(line)
                    if (errors.length > 8000) errors.delete(0, errors.length - 4000)
                }
                log.appendText("ERR $line\n")
                worker.lastOutputAt = System.currentTimeMillis()
            }
        }
    }

    private fun readOutput(tool: CommandLineProvider, line: String, worker: CommandLineWorker, turn: CommandLineTurn, log: File) {
        worker.lastOutputAt = System.currentTimeMillis()
        log.appendText(line.take(4000) + "\n")
        val json: JsonObject? =
            if (line.startsWith("{")) runCatching { JSON.parseToJsonElement(line).jsonObject }.getOrNull() else null
        if (json == null || json.str("type") != "error") worker.lastWorkAt = System.currentTimeMillis()
        if (json != null) tool.readLine(json, worker, turn)
    }

    private fun judge(turn: CommandLineTurn, errorTail: String) {
        if (turn.exitCode != 0) {
            turn.ok = false
            if (turn.error.isEmpty()) turn.error = errorTail.ifEmpty { "exit ${turn.exitCode}" }
        } else if (CommandLineErrorClassifier.isDenied(errorTail)) {
            turn.error = (turn.error + " " + errorTail).trim()
        }
    }
}
