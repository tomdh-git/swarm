package swarm.mcp

import kotlinx.serialization.json.*
import swarm.core.Config
import swarm.core.str
import swarm.core.sub
import java.io.File

/** Agent definition files: Markdown with a front matter block, in ~/.opencode/agents. */
object AgentFiles {
    private val directory = File(System.getenv("OCMCP_AGENTS_DIR") ?: File(Config.HOME, ".opencode/agents").path)

    fun fileName(name: String): String = name.replace(Regex("[^a-zA-Z0-9._-]"), "-").replace(Regex("-{2,}"), "-").trim('-').ifEmpty { "agent" } + ".md"

    private fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun unquoted(value: String): String {
        val v = value.trim()
        if (v.length < 2 || v.first() !in "\"'" || v.last() != v.first()) return v
        return v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
    }

    fun format(name: String, model: String?, permission: String?, instructions: String): String =
        "---\nname: ${quoted(name)}\nmodel: ${quoted(model ?: "")}\npermission: ${quoted(permission ?: "allow")}\ninstructions: |\n" +
            instructions.lines().joinToString("\n") { if (it.isEmpty()) "" else "  $it" } + "\n---\n"

    /** name, model, permission and instructions from a file's front matter */
    fun parse(content: String): Map<String, String> {
        val block = Regex("^---\\r?\\n([\\s\\S]*?)\\r?\\n---").find(content)?.groupValues?.get(1) ?: return emptyMap()
        val fields = LinkedHashMap<String, String>()
        var literal: String? = null
        for (line in block.lines()) {
            if (literal != null && (line.startsWith("  ") || line.isEmpty())) {
                fields[literal] = (fields[literal]?.plus("\n") ?: "") + line.removePrefix("  ")
                continue
            }
            literal = null
            val (key, value) = Regex("^([A-Za-z_]\\w*)\\s*:\\s*(.*)$").find(line)?.destructured ?: continue
            if (value.trim() == "|") literal = key else fields[key] = unquoted(value)
        }
        return fields.filterValues { it.isNotEmpty() }
    }

    fun write(name: String, model: String?, permission: String?, instructions: String): File {
        directory.mkdirs()
        return File(directory, fileName(name)).also { it.writeText(format(name, model, permission, instructions)) }
    }

    fun list(): JsonArray = JsonArray(directory.listFiles { f -> f.name.endsWith(".md") }.orEmpty().sortedBy { it.name }.map { file ->
        val fields = parse(file.readText()).mapValues { JsonPrimitive(it.value) }
        JsonObject(fields + mapOf("source" to JsonPrimitive("file"), "filePath" to JsonPrimitive(file.path)))
    })
}

fun agentTools(): List<Tool> = listOf(
    tool("oc_create_agent", "Write an OpenCode agent definition file to ~/.opencode/agents/<name>.md.",
        text("name", "Agent name (used for the file name)"), text("instructions", "Agent system instructions"),
        optionalText("model", "Default model reference"), optionalText("permission", "Permission ruleset name, e.g. allow")) { a ->
        val name = a.required("name").trim()
        require(name.isNotEmpty()) { "Agent name must not be empty" }
        val file = AgentFiles.write(name, a.optional("model"), a.optional("permission"), a.required("instructions"))
        ok("name" to json(name), "path" to json(file.path))
    },
    tool("oc_create_subagent", "Create a child session bound to an agent and send it a first prompt.",
        text("parentSessionID", "Parent session ID"), text("agent", "Agent name to bind to the child"), text("instructions", "First prompt for the subagent")) { a ->
        val parent = a.required("parentSessionID")
        // the child works in the parent's folder
        val directory = session(parent).sub("location")?.str("directory") ?: error("the parent session has no directory")
        val child = createSession(directory, "Subagent of $parent", a.required("agent"), model = null, parent = parent)
        prompt(child, a.required("instructions"))
        ok("sessionId" to json(child), "parentSessionID" to json(parent), "agent" to json(a.required("agent")))
    },
    tool("oc_list_agents", "List OpenCode agents (the files in ~/.opencode/agents and the service's own).", optionalText("directory", "Directory scope for the service's list")) { a ->
        val fromService = runCatching { openCode("GET", "/api/agent" + query("location[directory]" to a.optional("directory"))).data() }.getOrDefault(JsonArray(emptyList()))
        buildJsonObject { put("agents", AgentFiles.list()); put("api", fromService) }
    },
)
