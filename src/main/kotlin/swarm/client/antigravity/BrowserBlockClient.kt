package swarm.client.antigravity

import swarm.support.Settings
import swarm.support.exec
import java.io.File

/**
 * Keeps a program from opening a browser page on Windows. agy opens one with `rundll32`, which it looks up in PATH,
 * so a `rundll32.exe` of ours that does nothing, in a folder in front of PATH, takes the call. Each call it takes adds
 * a line to `rundll32.exe.blocked`. The login and everything else agy does is untouched.
 */
object BrowserBlockClient {
    private val folder = File(Settings.STATE_DIRECTORY, "no-browser")
    private val program = File(folder, "rundll32.exe")

    private const val SOURCE = "class Stub { static void Main() { System.IO.File.AppendAllText(" +
        "System.Reflection.Assembly.GetExecutingAssembly().Location + \".blocked\", " +
        "System.DateTime.Now.ToString(\"s\") + \"\\r\\n\"); } }"

    /** true when the stand-in is there; builds it with the compiler Windows ships on first use */
    @Synchronized
    fun ready(): Boolean {
        if (program.isFile) return true
        val compiler = File(System.getenv("SystemRoot") ?: "C:/Windows", "Microsoft.NET/Framework64/v4.0.30319/csc.exe")
        if (!compiler.isFile) return false
        folder.mkdirs()
        val source = File(folder, "stub.cs").apply { writeText(SOURCE) }
        exec(listOf(compiler.path, "/nologo", "/target:winexe", "/out:${program.path}", source.path), 60_000)
        return program.isFile
    }

    /** the environment that puts the stand-in in front */
    fun environment(): Map<String, String> =
        mapOf("PATH" to folder.path + File.pathSeparator + System.getenv("PATH").orEmpty())
}
