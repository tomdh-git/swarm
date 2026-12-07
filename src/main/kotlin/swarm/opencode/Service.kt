package swarm.opencode

import kotlinx.coroutines.delay
import swarm.core.Config
import swarm.core.JSON
import swarm.core.long
import swarm.core.str
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** The OpenCode background service: where it is registered, whether it answers, and starting it when the desktop app is closed. */
object Service {
    data class Registration(val url: String, val pid: Long, val version: String?)

    private val file = File(System.getenv("XDG_STATE_HOME") ?: File(Config.HOME, ".local/state").path, "opencode/service.json")

    fun registered(): Registration? = runCatching {
        val o = JSON.parseToJsonElement(file.readText()).jsonObject
        Registration(o.str("url")!!, o.long("pid")!!, o.str("version"))
    }.getOrNull()

    fun alive(r: Registration): Boolean = ProcessHandle.of(r.pid).map { it.isAlive }.orElse(false)

    private fun answers(r: Registration): Boolean = runCatching {
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(1200)).build()
        val request = HttpRequest.newBuilder(URI(r.url.trimEnd('/') + "/doc")).timeout(Duration.ofMillis(1200)).build()
        client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() in setOf(200, 401, 404)
    }.getOrDefault(false)

    private fun running(): Registration? = registered()?.takeIf { alive(it) && answers(it) }

    /** OPENCODE_CLI_PATH, else the desktop app's bundled command line, else `opencode` on the PATH */
    fun commandLine(): String {
        System.getenv("OPENCODE_CLI_PATH")?.takeIf { File(it).isFile }?.let { return it }
        val roaming = File(System.getenv("APPDATA") ?: File(Config.HOME, "AppData/Roaming").path, "ai.opencode.desktop/cli")
        roaming.listFiles()?.sortedByDescending { it.name }?.map { File(it, "opencode-cli.exe") }?.firstOrNull { it.isFile }?.let { return it.path }
        val installed = File(System.getenv("LOCALAPPDATA") ?: File(Config.HOME, "AppData/Local").path, "Programs/@opencode-aidesktop/resources/opencode-cli.exe")
        return if (installed.isFile) installed.path else "opencode"
    }

    /** the running service, started first when there is none; `second` is true when this call started it */
    suspend fun ensure(): Pair<Registration, Boolean> {
        running()?.let { return it to false }
        val command = commandLine()
        ProcessBuilder(command, "serve", "--service").redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        repeat(30) {
            delay(400)
            running()?.let { return it to true }
        }
        error("Timed out waiting for the OpenCode service to start via $command")
    }
}
