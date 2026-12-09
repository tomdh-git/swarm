package swarm.controller.mcp.tool

import kotlinx.serialization.json.JsonNull
import toolkit.mcp.ToolBuilder
import toolkit.mcp.success
import toolkit.mcp.toolSet
import swarm.controller.mcp.view.TranscriptView
import swarm.service.session.SessionCommandService
import toolkit.json.jsonOf

private fun ToolBuilder.sessionId() = text("sessionID", "Session ID")

/** Working with single opencode sessions. */
fun sessionTools() = toolSet {
    tool("oc_create_session", "Create a new OpenCode session in a directory.") {
        val directory = text("directory", "Working directory for the session")
        val title = optionalText("title", "Session title")
        val agent = optionalText("agent", "Agent name to bind")
        val model = optionalText("model", "Model reference, e.g. providerID/modelID")
        handle {
            val id = SessionCommandService.create(directory(), title(), agent(), model())
            success("session" to SessionCommandService.get(id))
        }
    }

    tool("oc_list_sessions", "List OpenCode sessions.") {
        val limit = optionalNumber("limit")
        val order = optionalChoice("order", "asc", "desc")
        val search = optionalText("search")
        val parent = optionalText("parentID")
        val archived = optionalFlag("archived")
        val directory = optionalText("directory")
        val project = optionalText("project")
        val subpath = optionalText("subpath")
        val cursor = optionalText("cursor")
        handle {
            SessionCommandService.list(
                mapOf(
                    "order" to order(),
                    "search" to search(),
                    "parentID" to parent(),
                    "directory" to directory(),
                    "project" to project(),
                    "subpath" to subpath(),
                    "cursor" to cursor(),
                    "limit" to limit(),
                    "archived" to archived(),
                ),
            )
        }
    }

    tool("oc_get_session", "Get a session and its recent messages.") {
        val session = sessionId()
        handle {
            val id = session()
            jsonOf(
                "session" to SessionCommandService.get(id),
                "messages" to SessionCommandService.messages(id, 50, "desc"),
            )
        }
    }

    tool("oc_get_session_rendered", "Get a session's work rendered as readable text (thoughts, tool runs with their output and exit code, replies, errors) instead of raw JSON.") {
        val session = sessionId()
        handle {
            val id = session()
            TranscriptView.render(SessionCommandService.get(id), SessionCommandService.messages(id, 100, "asc"))
        }
    }

    tool("oc_switch_model", "Switch the model of a session.") {
        val session = sessionId()
        val model = text("model", "Model reference, e.g. providerID/modelID")
        handle {
            SessionCommandService.switchModel(session(), model())
            success("sessionID" to session(), "model" to model())
        }
    }

    tool("oc_switch_agent", "Switch the agent of a session.") {
        val session = sessionId()
        val agent = text("agent", "Agent name")
        handle {
            SessionCommandService.switchAgent(session(), agent())
            success("sessionID" to session(), "agent" to agent())
        }
    }

    tool("oc_interrupt_session", "Interrupt a running session.") {
        val session = sessionId()
        handle {
            val result = SessionCommandService.interrupt(session())
            success("sessionID" to session(), "result" to (result ?: JsonNull))
        }
    }

    tool("oc_delete_session", "Delete a session.") {
        val session = sessionId()
        handle {
            SessionCommandService.delete(session())
            success("sessionID" to session())
        }
    }
}
