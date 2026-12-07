package swarm

import kotlinx.coroutines.runBlocking
import swarm.daemon.daemon
import swarm.mcp.serveMcp
import kotlin.system.exitProcess

private const val USAGE = """usage: swarm <command>
  daemon   keep the workers running (HTTP status on 127.0.0.1:4777)
  mcp      the MCP server Claude Code talks to, over stdin and stdout"""

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "daemon" -> runBlocking { daemon() }
        "mcp" -> serveMcp()
        else -> { System.err.println(USAGE); exitProcess(2) }
    }
}
