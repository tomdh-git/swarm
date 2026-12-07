package swarm

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import swarm.mcp.AgentFiles
import swarm.mcp.McpServer
import swarm.mcp.Secrets
import swarm.mcp.allTools
import swarm.mcp.parseModel
import swarm.mcp.requireAllowedDirectory
import swarm.opencode.ModelRef

private fun request(method: String, params: String = "{}") =
    swarm.core.JSON.parseToJsonElement("""{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}""").jsonObject

internal fun mcp() = runBlocking {
    val server = McpServer(allTools())
    val tools = server.reply(request("tools/list"))!!["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject }
    val names = tools.map { it["name"]!!.jsonPrimitive.content }
    expect("every tool is listed once", names.size to names.toSet().size, 24 to 24)
    expect("every tool describes itself", tools.all { it["description"]!!.jsonPrimitive.content.length > 10 && "inputSchema" in it }, true)

    suspend fun failure(params: String) = server.reply(request("tools/call", params))!!["result"]!!.jsonObject.let { r ->
        (r["isError"]?.jsonPrimitive?.boolean == true) to r["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
    }
    expect("an unknown tool is an error result", failure("""{"name":"nope"}""").first, true)
    expect("a missing argument is named", failure("""{"name":"oc_get_session","arguments":{}}"""), true to "missing argument: sessionID")
    expect("a unit name cannot leave the inbox", failure("""{"name":"oc_nudge","arguments":{"unit":"../x","message":"m"}}""").first, true)
    expect("a notification gets no reply", server.reply(swarm.core.JSON.parseToJsonElement("""{"method":"notifications/initialized"}""").jsonObject), null)
    expect("an unknown method is refused", "error" in server.reply(request("sampling/create"))!!, true)

    expect("a model with provider and variant", parseModel("kilo/vendor/m:free"), ModelRef("vendor/m", "kilo", "free"))
    expect("a bare model", parseModel("m"), ModelRef("m", "m"))
    expect("keys are redacted", Secrets.redact("Bearer abc.def and api_key=hunter2"), "Bearer [redacted] and api_key=[redacted]")
    expect("a masked key keeps only its ends", Secrets.mask("1234567890abcdef"), "1234...cdef")
    expect("no allow list allows all", runCatching { requireAllowedDirectory("C:/anything", null) }.isSuccess, true)
    expect("inside the allow list", runCatching { requireAllowedDirectory("C:/work/a", "C:/work") }.isSuccess, true)
    expect("a sibling is outside", runCatching { requireAllowedDirectory("C:/workshop", "C:/work") }.isSuccess, false)

    val agent = AgentFiles.parse(AgentFiles.format("my \"agent\"", "kilo/m", null, "line one\n\nline three"))
    expect("an agent file reads back", Triple(agent["name"], agent["permission"], agent["instructions"]), Triple("my \"agent\"", "allow", "line one\n\nline three"))
    expect("an agent file name is safe", AgentFiles.fileName("../My Agent!"), "..-My-Agent.md")
}
