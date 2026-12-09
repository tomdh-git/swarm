package swarm.client.antigravity

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import swarm.model.provider.UsageWindow
import swarm.support.exec
import toolkit.json.JSON
import toolkit.json.arr
import toolkit.json.double
import toolkit.json.str
import toolkit.json.sub
import java.io.File
import java.time.Instant

/** The two command-line tools around Antigravity: agy itself, and agy-auth, which keeps several logins. */
class AntigravityClient(
    private val binary: () -> File?,
    /** extra environment for every call: what keeps agy from opening a sign-in page */
    private val environment: () -> Map<String, String>,
) {
    /**
     * The current account's quota windows. `agy -p /usage` is answered by the tool itself, with no model request.
     * One log file is overwritten each time, instead of a new one per call.
     */
    fun usage(): List<UsageWindow>? {
        val agy = binary() ?: return null
        val log = File(System.getProperty("java.io.tmpdir"), "agy-usage-daemon.log").path
        val result = exec(listOf(agy.path, "--log-file", log, "-p", "/usage", "--output-format", "json"), 45_000, environment())
        val json = result.out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") } ?: return null
        val buckets = runCatching {
            JSON.parseToJsonElement(json).jsonObject.sub("command")?.sub("data")?.arr("groups")
                ?.flatMap { group -> group.jsonObject.arr("buckets") ?: JsonArray(emptyList()) }
        }.getOrNull() ?: return null
        return buckets.mapNotNull { window(it.jsonObject) }.takeIf { it.isNotEmpty() }
    }

    /** the ids agy-auth has stored; `switchCommand` is the configured "... switch {n}" command */
    fun storedAccountIds(switchCommand: List<String>): List<String> {
        val output = exec(switchCommand.takeWhile { it != "switch" } + listOf("list", "--json"), 120_000, environment()).out
        return runCatching {
            JSON.parseToJsonElement(output.substring(output.indexOf('{'))).jsonObject.sub("data")?.arr("accounts")
                ?.mapNotNull { it.jsonObject.str("id") }
        }.getOrNull().orEmpty()
    }

    /** the exit code of the switch */
    fun switchTo(switchCommand: List<String>, id: String): Int? =
        exec(switchCommand.map { it.replace("{n}", id) }, 120_000, environment()).code

    private fun window(bucket: JsonObject): UsageWindow? {
        val remaining = bucket.double("remaining_fraction") ?: return null
        val resetAt = bucket.str("reset_time")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        return UsageWindow((1.0 - remaining) * 100.0, resetAt ?: 0L)
    }
}
