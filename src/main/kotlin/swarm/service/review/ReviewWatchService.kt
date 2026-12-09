package swarm.service.review

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import swarm.model.event.DaemonEvent
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.py

/** The orchestrator's reviews and hints make items eligible again; this notices them. */
class ReviewWatchService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun watch() {
        scope.launch {
            try {
                watchProgressFolders()
            } catch (e: Exception) {
                Logger.log("watchReviews failed", e.toString().take(100))
            }
        }
    }

    private fun watchProgressFolders() {
        val watcher = FileSystems.getDefault().newWatchService()
        Settings.PROGRESS_DIRECTORY.toPath().register(watcher, ENTRY_MODIFY, ENTRY_CREATE)
        File(Settings.PROGRESS_DIRECTORY, "hints")
            .takeIf { it.isDirectory }
            ?.toPath()
            ?.register(watcher, ENTRY_MODIFY, ENTRY_CREATE)

        while (true) {
            val key = watcher.take()
            val inHints = key.watchable().toString().endsWith("hints")
            for (change in key.pollEvents()) {
                val file = change.context().toString()
                val isReview = file == "reviewed.txt" || file == "needs_hint.txt"
                val isHint = inHints && file.endsWith(".txt")
                if (isReview || isHint) EventBus.emit(DaemonEvent.ReviewRecorded)
            }
            key.reset()
        }
    }

    /** a finished report nobody triaged blocks its item as "awaiting review" and starves the slots */
    fun triageUnreviewedReports() {
        if (Settings.SHADOW) return
        scope.launch {
            py("tools/triage.py", "--sweep")
            EventBus.emit(DaemonEvent.ReviewRecorded)
        }
    }
}
