package swarm.service.status

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import swarm.manager.JobManager
import swarm.manager.ProviderManager
import swarm.manager.WorkerManager
import swarm.model.event.DaemonEvent
import swarm.service.provider.commandline.CommandLineWorkerService
import swarm.support.Logger
import swarm.support.Settings

/**
 * Copies of the daemon's state for readers of the older files: keeper-units.json, keeper-queue.json and
 * watchdog-status.json. Written only; the database is the truth.
 */
class StatusMirrorService(
    private val workerManager: WorkerManager,
    private val jobManager: JobManager,
    private val providerManager: ProviderManager,
    private val commandLine: CommandLineWorkerService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var pending = false

    fun onDaemonEvent(event: DaemonEvent) {
        val changed = event is DaemonEvent.UnitStarted || event is DaemonEvent.UnitFinished ||
            event == DaemonEvent.QueueChanged || event is DaemonEvent.KeyRotated
        if (changed) writeSoon()
    }

    /** one write per burst of changes */
    fun writeSoon() {
        if (Settings.SHADOW || pending) return
        pending = true
        scope.launch {
            delay(300)
            pending = false
            write()
        }
    }

    private fun write() {
        try {
            replace("keeper-units.json", workers())
            replace("keeper-queue.json", queue())
            File(Settings.STATE_DIRECTORY, "watchdog-status.json").writeText(watchdog())
        } catch (e: Exception) {
            Logger.log("mirror write failed", e.toString().take(80))
        }
    }

    private fun workers(): String = buildJsonArray {
        for (worker in workerManager.live()) {
            add(entry(worker.id, worker.name, worker.progressFile))
        }
        for (worker in commandLine.workers.values) {
            add(entry("ext_${worker.provider}_${worker.name}", worker.name, worker.progressFile))
        }
    }.toString()

    private fun entry(id: String, name: String, file: File) = buildJsonObject {
        put("id", id)
        put("name", name)
        put("file", file.path.replace('\\', '/'))
    }

    private fun queue(): String = buildJsonArray {
        for (job in jobManager.queued()) {
            add(buildJsonObject {
                put("id", job.id)
                put("name", job.name)
                put("file", job.file)
                put("promptFile", job.promptFile)
            })
        }
    }.toString()

    private fun watchdog(): String = buildJsonObject {
        val running = workerManager.live().size
        put("at", java.time.Instant.now().toString())
        put("running", running)
        put("target", providerManager.defaultCapacity)
        put("cores", running)
        put("quota", 0)
        put("zeroTps", 0)
        put("by", "ocd")
    }.toString()

    /** write beside the file, then swap, so a reader never sees half of it */
    private fun replace(name: String, text: String) {
        val file = File(Settings.STATE_DIRECTORY, name)
        val temporary = File(file.path + ".tmp")
        temporary.writeText(text)
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
