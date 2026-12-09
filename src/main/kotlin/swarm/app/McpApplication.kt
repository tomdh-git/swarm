package swarm.app

import swarm.controller.mcp.tool.agentTools
import swarm.controller.mcp.tool.kiloTools
import swarm.controller.mcp.tool.sessionTools
import swarm.controller.mcp.tool.taskTools
import swarm.controller.mcp.tool.workerTools
import toolkit.mcp.McpServer
import toolkit.mcp.McpStdio
import toolkit.mcp.McpTool

fun allTools(): List<McpTool> = sessionTools() + agentTools() + kiloTools() + taskTools() + workerTools()

fun mcpServer() = McpServer(name = "swarm", version = "1.0.0", tools = allTools())

/** the MCP server Claude Code starts */
fun serveMcp() = McpStdio.serve(mcpServer())
