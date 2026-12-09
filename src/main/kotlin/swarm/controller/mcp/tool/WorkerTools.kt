package swarm.controller.mcp.tool

import swarm.client.daemon.DaemonStatusClient
import swarm.client.opencode.OpenCodeServiceClient
import toolkit.mcp.success
import toolkit.mcp.toolSet
import swarm.controller.mcp.view.WorkerTableView
import swarm.repository.nudge.NudgeInboxRepository
import swarm.support.Settings
import toolkit.json.jsonOf
import java.io.File

/** Watching and steering the daemon's workers. */
fun workerTools() = toolSet {
    tool("oc_pipeline", "The daemon's full status as JSON: workers with idle seconds, queue, key pool, last journal lines. Cheaper than reading logs.") {
        handle { DaemonStatusClient.status() }
    }

    tool("oc_cpu_status", "A readable table of the providers and of what every worker is doing right now.") {
        handle { WorkerTableView.render(DaemonStatusClient.status()) }
    }

    tool("oc_service_status", "Check the OpenCode background service (address, process id, version), or start it.") {
        val ensureRunning = optionalFlag("ensureRunning", "If true, start the service when it is not running")
        handle {
            val started = if (ensureRunning() == true) OpenCodeServiceClient.ensure().second else false
            val service = OpenCodeServiceClient.registered()
            success(
                "headlessService" to jsonOf(
                    "running" to (service != null && OpenCodeServiceClient.alive(service)),
                    "url" to service?.url,
                    "pid" to service?.pid,
                    "version" to service?.version,
                    "spawned" to started,
                ),
            )
        }
    }

    tool("oc_digest", "Read docs/progress/DIGEST.md of the target project: the sorted summary of finished workers. Only its VERIFY and NEEDS HINT sections need you.") {
        handle {
            val digest = File(Settings.PROGRESS_DIRECTORY, "DIGEST.md")
            require(digest.isFile) { "no digest yet" }
            jsonOf("digest" to digest.readText())
        }
    }

    tool("oc_nudge", "Talk to a running worker, or to ALL of them. The message is sent now (or kept as the item's hint if it is not running); '!retry' clears STUCK and continues, '!restart' interrupts and continues, '!drop' removes it from the queue. hint=true writes the item's hint file instead.") {
        val unit = text("unit", "U-E<ID>, or ALL")
        val message = text("message", "text, or !retry / !restart / !drop")
        val asHint = optionalFlag("hint", "write the item's hint file instead of messaging the worker")
        handle {
            val name = unit()
            NudgeInboxRepository.requireValidName(name)
            if (asHint() == true) {
                success("hint" to NudgeInboxRepository.addHint(name, message()))
            } else {
                NudgeInboxRepository.send(name, message())
                success("queued" to name)
            }
        }
    }
}
