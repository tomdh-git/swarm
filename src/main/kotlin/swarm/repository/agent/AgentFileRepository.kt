package swarm.repository.agent

import java.io.File
import kotlinx.serialization.json.*
import swarm.support.Settings

/** Agent definition files: Markdown with a front matter block, in ~/.opencode/agents. */
object AgentFileRepository {
    private val directory = File(System.getenv("OCMCP_AGENTS_DIR") ?: File(Settings.HOME, ".opencode/agents").path)

    fun fileName(name: String): String = name.replace(Regex("[^a-zA-Z0-9._-]"), "-").replace(Regex("-{2,}"), "-").trim('-').ifEmpty { "agent" } + ".md"

    private fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun unquoted(value: String): String {
        val v = value.trim()
        if (v.length < 2 || v.first() !in "\"'" || v.last() != v.first()) return v
        return v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
    }

    fun format(name: String, model: String?, permission: String?, instructions: String): String =
        "---\n" +
            "name: ${quoted(name)}\n" +
            "model: ${quoted(model ?: "")}\n" +
            "permission: ${quoted(permission ?: "allow")}\n" +
            "instructions: |\n" +
            instructions.lines().joinToString("\n") { if (it.isEmpty()) "" else "  $it" } +
            "\n---\n"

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
