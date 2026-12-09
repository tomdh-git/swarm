package swarm.client.opencode

import kotlinx.coroutines.delay
import swarm.support.Settings
import toolkit.json.JsonFile
import toolkit.json.long
import toolkit.json.str
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** The OpenCode background service: where it is registered, whether it answers, starting it when the desktop app is closed. */
object OpenCodeServiceClient {
    data class Registration(val url: String, val pid: Long, val version: String?)

    private val file = File(
        System.getenv("XDG_STATE_HOME") ?: File(Settings.HOME, ".local/state").path,
        "opencode/service.json",
    )

    fun registered(): Registration? = runCatching {
        val service = JsonFile(file).readObject()!!
        Registration(service.str("url")!!, service.long("pid")!!, service.str("version"))
    }.getOrNull()

    fun alive(service: Registration): Boolean =
        ProcessHandle.of(service.pid).map { it.isAlive }.orElse(false)

    /** the running service, started first when there is none; `second` is true when this call started it */
    suspend fun ensure(): Pair<Registration, Boolean> {
        running()?.let { return it to false }
        val command = commandLine()
        ProcessBuilder(command, "serve", "--service")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        repeat(30) {
            delay(400)
            running()?.let { return it to true }
        }
        error("Timed out waiting for the OpenCode service to start via $command")
    }

    /** OPENCODE_CLI_PATH, else the desktop app's bundled command line, else `opencode` on the PATH */
    fun commandLine(): String {
        System.getenv("OPENCODE_CLI_PATH")?.takeIf { File(it).isFile }?.let { return it }
        bundledWithDesktopApp()?.let { return it.path }
        val installed = File(
            folder("LOCALAPPDATA", "AppData/Local"),
            "Programs/@opencode-aidesktop/resources/opencode-cli.exe",
        )
        return if (installed.isFile) installed.path else "opencode"
    }

    private fun bundledWithDesktopApp(): File? =
        File(folder("APPDATA", "AppData/Roaming"), "ai.opencode.desktop/cli")
            .listFiles()
            ?.sortedByDescending { it.name }
            ?.map { File(it, "opencode-cli.exe") }
            ?.firstOrNull { it.isFile }

    private fun folder(variable: String, underHome: String): String =
        System.getenv(variable) ?: File(Settings.HOME, underHome).path

    private fun running(): Registration? = registered()?.takeIf { alive(it) && answers(it) }

    private fun answers(service: Registration): Boolean = runCatching {
        val timeout = Duration.ofMillis(1200)
        val client = HttpClient.newBuilder().connectTimeout(timeout).build()
        val request = HttpRequest.newBuilder(URI(service.url.trimEnd('/') + "/doc")).timeout(timeout).build()
        client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() in setOf(200, 401, 404)
    }.getOrDefault(false)
}
