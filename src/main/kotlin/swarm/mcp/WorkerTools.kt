package swarm.mcp

import kotlinx.serialization.json.*
import swarm.core.Config
import swarm.core.JSON
import swarm.core.arr
import swarm.core.long
import swarm.core.str
import swarm.core.sub
import swarm.opencode.Service
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** the daemon's /status, as it sends it */
private fun daemonStatus(): JsonObject = try {
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${Config.PORT}/status")).timeout(Duration.ofSeconds(5)).build()
    JSON.parseToJsonElement(client.send(request, HttpResponse.BodyHandlers.ofString()).body()).jsonObject
} catch (e: java.io.IOException) {
    error("the daemon is not answering on ${Config.PORT} (the keepalive restarts it within about a minute): $e")
}

/** one line per provider and per worker */
fun workerTable(status: JsonObject): String = buildString {
    val checklist = status.sub("checklist")
    appendLine("${status.long("running") ?: 0} workers running · checklist ${checklist?.long("done") ?: "?"} done, ${checklist?.long("open") ?: "?"} open")
    appendLine()
    for (p in status.arr("providers").orEmpty().mapNotNull { it as? JsonObject }) {
        appendLine("%-14s %-7s %d/%d  %s".format(p.str("label") ?: p.str("id"), p.str("state"), p.long("running") ?: 0, p.long("max") ?: 0, p.str("note") ?: ""))
    }
    appendLine()
    for (w in status.arr("units").orEmpty().mapNotNull { it as? JsonObject }) {
        val what = listOfNotNull(w.str("phaseLabel"), w.str("doing"), w.str("file")?.takeIf { it.isNotEmpty() }).joinToString(" · ")
        appendLine("%-28s %-8s %s".format(w.str("name"), w.str("provider"), what))
    }
}

fun workerTools(): List<Tool> = listOf(
    tool("oc_pipeline", "The daemon's full status as JSON: workers with idle seconds, queue, key pool, last journal lines. Cheaper than reading logs.") { daemonStatus() },
    tool("oc_cpu_status", "A readable table of the providers and of what every worker is doing right now.") { workerTable(daemonStatus()) },
    tool("oc_service_status", "Check the OpenCode background service (address, process id, version), or start it.",
        optionalFlag("ensureRunning", "If true, start the service when it is not running")) { a ->
        val started = if (a.flag("ensureRunning") == true) Service.ensure().second else false
        val service = Service.registered()
        ok("headlessService" to buildJsonObject {
            put("running", service != null && Service.alive(service))
            put("url", service?.url); put("pid", service?.pid); put("version", service?.version); put("spawned", started)
        })
    },
    tool("oc_digest", "Read docs/progress/DIGEST.md of the target project: the sorted summary of finished workers. Only its VERIFY and NEEDS HINT sections need you.") {
        val digest = File(Config.PROG, "DIGEST.md")
        require(digest.isFile) { "no digest yet" }
        buildJsonObject { put("digest", digest.readText()) }
    },
    tool("oc_nudge", "Talk to a running worker, or to ALL of them. The message is sent now (or kept as the item's hint if it is not running); '!retry' clears STUCK and continues, '!restart' interrupts and continues, '!drop' removes it from the queue. hint=true writes the item's hint file instead.",
        text("unit", "U-E<ID>, or ALL"), text("message", "text, or !retry / !restart / !drop"), optionalFlag("hint", "write the item's hint file instead of messaging the worker")) { a ->
        val unit = a.required("unit")
        // the name becomes a file name
        require(Regex("^(ALL|U-E[A-Za-z0-9.]+)$").matches(unit) && ".." !in unit) { "unit must be ALL or U-E<ID>" }
        if (a.flag("hint") == true) {
            val id = unit.removePrefix("U-E")
            File(Config.PROG, "hints").mkdirs()
            File(Config.PROG, "hints/$id.txt").appendText(a.required("message") + "\n")
            return@tool ok("hint" to json(id))
        }
        val inbox = File(Config.DIR, "nudge-inbox").apply { mkdirs() }
        val temporary = File(inbox, "$unit.${System.currentTimeMillis()}.tmp")
        temporary.writeText(a.required("message"))
        temporary.renameTo(File(inbox, temporary.nameWithoutExtension + ".txt"))
        ok("queued" to json(unit))
    },
)
