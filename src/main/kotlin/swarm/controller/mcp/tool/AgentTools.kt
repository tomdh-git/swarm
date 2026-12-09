package swarm.controller.mcp.tool

import kotlinx.serialization.json.JsonArray
import toolkit.mcp.success
import toolkit.mcp.toolSet
import swarm.repository.agent.AgentFileRepository
import swarm.service.session.SessionCommandService
import toolkit.json.jsonOf
import toolkit.json.str
import toolkit.json.sub

/** Agent definitions, and child sessions bound to them. */
fun agentTools() = toolSet {
    tool("oc_create_agent", "Write an OpenCode agent definition file to ~/.opencode/agents/<name>.md.") {
        val name = text("name", "Agent name (used for the file name)")
        val instructions = text("instructions", "Agent system instructions")
        val model = optionalText("model", "Default model reference")
        val permission = optionalText("permission", "Permission ruleset name, e.g. allow")
        handle {
            val agent = name().trim()
            require(agent.isNotEmpty()) { "Agent name must not be empty" }
            val file = AgentFileRepository.write(agent, model(), permission(), instructions())
            success("name" to agent, "path" to file.path)
        }
    }

    tool("oc_create_subagent", "Create a child session bound to an agent and send it a first prompt.") {
        val parent = text("parentSessionID", "Parent session ID")
        val agent = text("agent", "Agent name to bind to the child")
        val instructions = text("instructions", "First prompt for the subagent")
        handle {
            // the child works in the parent's folder
            val directory = SessionCommandService.get(parent()).sub("location")?.str("directory")
                ?: error("the parent session has no directory")
            val child = SessionCommandService.create(directory, "Subagent of ${parent()}", agent(), model = null, parent = parent())
            SessionCommandService.prompt(child, instructions())
            success("sessionId" to child, "parentSessionID" to parent(), "agent" to agent())
        }
    }

    tool("oc_list_agents", "List OpenCode agents (the files in ~/.opencode/agents and the service's own).") {
        val directory = optionalText("directory", "Directory scope for the service's list")
        handle {
            val fromService = runCatching { SessionCommandService.agents(directory()) }.getOrDefault(JsonArray(emptyList()))
            jsonOf("agents" to AgentFileRepository.list(), "api" to fromService)
        }
    }
}
