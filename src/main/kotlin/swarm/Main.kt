package swarm

import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import swarm.app.DaemonApplication
import swarm.app.serveMcp

private const val USAGE = """usage: swarm <command>
  daemon   keep the workers running (HTTP status on 127.0.0.1:4777)
  mcp      the MCP server Claude Code talks to, over stdin and stdout"""

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "daemon" -> runBlocking { DaemonApplication().run() }
        "mcp" -> serveMcp()
        else -> { System.err.println(USAGE); exitProcess(2) }
    }
}
