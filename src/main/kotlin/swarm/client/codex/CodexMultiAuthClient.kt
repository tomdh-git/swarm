package swarm.client.codex

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import swarm.model.provider.UsageWindow
import swarm.support.exec
import toolkit.json.JSON
import toolkit.json.arr
import toolkit.json.bool
import toolkit.json.double
import toolkit.json.long
import toolkit.json.sub
import java.io.File

/** The codex-multi-auth command-line tool, which keeps several Codex logins. */
object CodexMultiAuthClient {
    /** the usage windows of every enabled account (refreshed live), null when the tool does not answer */
    fun usageByAccount(): List<List<UsageWindow>>? {
        val tool = File(System.getenv("APPDATA") ?: "", "npm/codex-multi-auth.cmd").path
        val output = exec(listOf("cmd", "/c", tool, "limits", "--json", "--refresh"), 90_000).out
        val start = output.indexOf('{')
        if (start < 0) return null
        val accounts = runCatching {
            JSON.parseToJsonElement(output.substring(start)).jsonObject.arr("accounts")
                ?.map { it.jsonObject }
                ?.filter { it.bool("enabled") != false }
                ?.mapNotNull(::windows)
        }.getOrNull()
        return accounts?.takeIf { it.isNotEmpty() }
    }

    private fun windows(account: JsonObject): List<UsageWindow>? {
        val quota = account.sub("quota") ?: return null
        return listOf("primary", "secondary")
            .mapNotNull { quota.sub(it) }
            .mapNotNull { window ->
                window.double("usedPercent")?.let { UsageWindow(it, window.long("resetAtMs") ?: 0L) }
            }
            .takeIf { it.isNotEmpty() }
    }
}
