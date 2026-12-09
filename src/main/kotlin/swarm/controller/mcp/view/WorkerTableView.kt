package swarm.controller.mcp.view

import kotlinx.serialization.json.JsonObject
import toolkit.json.long
import toolkit.json.objects
import toolkit.json.str
import toolkit.json.sub

/** The daemon's status as a table: one line per provider and per worker. */
object WorkerTableView {
    fun render(status: JsonObject): String = buildString {
        val checklist = status.sub("checklist")
        val done = checklist?.long("done") ?: "?"
        val open = checklist?.long("open") ?: "?"
        appendLine("${status.long("running") ?: 0} workers running · checklist $done done, $open open")
        appendLine()
        for (provider in status.objects("providers")) appendLine(providerLine(provider))
        appendLine()
        for (worker in status.objects("units")) appendLine(workerLine(worker))
    }

    private fun providerLine(provider: JsonObject) = "%-14s %-7s %d/%d  %s".format(
        provider.str("label") ?: provider.str("id"),
        provider.str("state"),
        provider.long("running") ?: 0,
        provider.long("max") ?: 0,
        provider.str("note") ?: "",
    )

    private fun workerLine(worker: JsonObject): String {
        val file = worker.str("file")?.takeIf { it.isNotEmpty() }
        val activity = listOfNotNull(worker.str("phaseLabel"), worker.str("doing"), file).joinToString(" · ")
        return "%-28s %-8s %s".format(worker.str("name"), worker.str("provider"), activity)
    }
}
