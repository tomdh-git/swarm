package swarm.repository.account

import swarm.model.account.KeyAuditResult
import swarm.support.Settings
import toolkit.json.JsonFile
import toolkit.json.jsonOf
import java.io.File
import java.time.Instant

/** watchdog-keys.json: the last key audit, read by the python tools. */
object KiloAuditRepository {
    private val auditFile get() = JsonFile(File(Settings.STATE_DIRECTORY, "watchdog-keys.json"))

    fun save(reason: String, activeId: String?, results: List<KeyAuditResult>) {
        val report = jsonOf(
            "at" to Instant.now().toString(),
            "reason" to reason,
            "activeId" to activeId,
            "results" to results.map { jsonOf("label" to it.label, "id" to it.id, "status" to it.status, "ok" to it.ok) },
        )
        runCatching { auditFile.write(report) }
    }
}
