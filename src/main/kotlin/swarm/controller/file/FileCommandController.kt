package swarm.controller.file

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import swarm.controller.command.OperatorCommandController
import swarm.manager.JobManager
import swarm.manager.ProviderManager
import swarm.manager.WorkerManager
import swarm.support.Logger
import swarm.support.Settings

/**
 * Commands dropped as files in the state folder, for the older orchestrator tools:
 * nudge-inbox/<unit>.txt (tools/nudge.py), queue-drop.txt, and touching keeper.kick, keeper.sweep or keeper.rotate.
 */
class FileCommandController(
    private val commands: OperatorCommandController,
    private val workerManager: WorkerManager,
    private val jobManager: JobManager,
    private val providerManager: ProviderManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbox = File(Settings.STATE_DIRECTORY, "nudge-inbox")

    fun start() {
        inbox.mkdirs()
        scope.launch { deliverInbox() }
        scope.launch {
            try {
                watch()
            } catch (e: Exception) {
                Logger.log("file adapter failed", e.toString().take(100))
            }
        }
    }

    private suspend fun watch() {
        val watcher = FileSystems.getDefault().newWatchService()
        inbox.toPath().register(watcher, ENTRY_CREATE, ENTRY_MODIFY)
        Settings.STATE_DIRECTORY.toPath().register(watcher, ENTRY_CREATE, ENTRY_MODIFY)
        while (true) {
            val key = watcher.take()
            val inInbox = key.watchable().toString().endsWith("nudge-inbox")
            for (change in key.pollEvents()) {
                val file = change.context().toString()
                if (!inInbox) onStateFile(file) else if (file.endsWith(".txt")) deliverInbox()
            }
            key.reset()
        }
    }

    private suspend fun onStateFile(name: String) {
        when (name) {
            "queue-drop.txt" -> dropListedJobs()
            "keeper.kick" -> {
                workerManager.resetCounters()
                workerManager.reconcile()
                jobManager.startQueuedJobs()
            }
            "keeper.sweep" -> {
                workerManager.continueIdle("sweep")
                jobManager.startQueuedJobs()
            }
            "keeper.rotate" -> providerManager.rotateAccount("rotate requested")
        }
    }

    private suspend fun deliverInbox() {
        val files = inbox.listFiles { file -> file.name.endsWith(".txt") } ?: return
        for (file in files) {
            val text = try {
                file.readText().trim().also { file.delete() }
            } catch (_: Exception) {
                continue
            }
            // "U-E1.txt" and "U-E1.2.txt" both address U-E1
            if (text.isNotEmpty()) commands.send(file.name.replace(Regex("(\\.\\d+)?\\.txt$"), ""), text)
        }
    }

    private fun dropListedJobs() {
        runCatching {
            val file = File(Settings.STATE_DIRECTORY, "queue-drop.txt")
            val names = file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            if (names.isNotEmpty()) {
                file.writeText("")
                names.forEach { jobManager.dropQueued(it) }
            }
        }
    }
}
