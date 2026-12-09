package swarm.service.job

import swarm.client.opencode.OpenCodeSessionClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import swarm.model.event.DaemonEvent
import swarm.repository.checklist.ChecklistRepository
import swarm.repository.job.QueueRepository
import swarm.repository.journal.JournalRepository
import swarm.repository.project.ProjectFileRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.service.provider.ProviderRegistry
import swarm.service.provider.commandline.CommandLineWorkerService
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.py

/**
 * Preparing jobs before a slot is free.
 *
 * The policy for choosing items (tiers, retry backoff, parked items, the review gate) stays in the project's
 * tools/nextitems.py and tools/mkeasy.py, which other tools share; this only calls them.
 */
class JobQueueService(
    private val providers: ProviderRegistry,
    private val workers: LiveWorkerRepository,
    private val jobStart: JobStartService,
    private val commandLine: CommandLineWorkerService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val filling = Mutex()
    @Volatile private var fillAgain = false

    /** job names whose prompt is being built now, so one item is never handed out twice */
    private val reserved = ConcurrentHashMap.newKeySet<String>()

    // ---- for the opencode workers ----

    suspend fun fillQueue() {
        if (Settings.SHADOW || !jobStart.isReady) return
        if (!filling.tryLock()) {
            fillAgain = true
            return
        }
        try {
            addJobs()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Logger.log("refill error", e.toString().take(200))
        } finally {
            filling.unlock()
            if (fillAgain) {
                fillAgain = false
                scope.launch { fillQueue() }
            } else {
                scope.launch { jobStart.startQueuedJobs() }
            }
        }
    }

    private suspend fun addJobs() {
        val open = ProjectFileRepository.openItems()
        val queued = QueueRepository.findAll().filter { it.name in open }.map { it.name }.toMutableSet()
        var needed = wantedQueueLength() - queued.size
        if (needed <= 0) return
        val active = activeSessionTitles() ?: return

        for (itemId in nextItems(needed + 8)) {
            val jobName = "U-E$itemId"
            if (needed <= 0) break
            if (jobName in queued || jobName in active || !reserved.add(jobName)) continue
            try {
                if (jobName !in commandLine.names() && addJob(itemId, jobName)) {
                    queued.add(jobName)
                    needed--
                }
            } finally {
                reserved.remove(jobName)
            }
        }
    }

    /** the configured minimum, or one job for every empty slot and two more when that is larger */
    private fun wantedQueueLength(): Int {
        val emptySlots = providers.all.sumOf { (it.capacity - jobStart.runningOn(it)).coerceAtLeast(0) }
        return maxOf(Settings.MIN_QUEUED_JOBS, emptySlots + 2)
    }

    /** the titles of sessions that are working, ours or not; null when opencode did not answer */
    private suspend fun activeSessionTitles(): Set<String>? {
        val sessions = try {
            OpenCodeSessionClient.sessions()
        } catch (e: Exception) {
            Logger.log("session list failed, not refilling", e.toString().take(100))
            return null
        }
        val now = System.currentTimeMillis()
        val working = sessions.filter {
            val recentlyStarted = it.outcome == null && now - it.updated < 600_000
            !it.archived && (it.outcome == "running" || it.generating || recentlyStarted)
        }
        return (working.map { it.title } + workers.live().map { it.name }).toSet()
    }

    private suspend fun nextItems(count: Int): List<String> =
        withContext(Dispatchers.IO) { py("tools/nextitems.py", count.toString()).first }
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /** prepare a session and a prompt for one item; true when it is now queued */
    private suspend fun addJob(itemId: String, jobName: String): Boolean {
        val prompt = JobPromptService.build(itemId) ?: return false
        val model = providers.modelFor(jobName)
        val sessionId = OpenCodeSessionClient.create(jobName, model)
        JournalRepository.add("ARM", jobName, providers.armOf(jobName) + " " + model.id + "/" + model.variant)

        val progressFile = File(Settings.PROGRESS_DIRECTORY, "oc_$jobName.md").path
        if (!QueueRepository.add(sessionId, jobName, progressFile, prompt.path)) {
            jobStart.archiveLater(sessionId)   // a duplicate was refused: never keep the orphan session
            return false
        }
        Logger.say(java.time.Instant.now().toString(), "queued", jobName, sessionId)
        EventBus.emit(DaemonEvent.QueueChanged)
        // start it now: building a prompt takes seconds, and a long fill must not hold the others back
        scope.launch { jobStart.startQueuedJobs() }
        return true
    }

    // ---- for the command-line workers ----

    /** hand over the next free whole-function item; `take` registers it. Returns the job name. */
    suspend fun claimJob(take: (String) -> Unit): String? {
        // command-line agents take the largest functions first and opencode workers start from the smallest, so they
        // meet in the middle and the limited quota is not spent on small ones. Plan and chunk items fill the front of
        // the list, so many are asked for.
        val itemIds = nextItems(400)
            .filter { JobPromptService.isWholeFunction(it) }
            .sortedByDescending { ChecklistRepository.sizeOf(it) ?: 0L }

        for (itemId in itemIds) {
            val jobName = "U-E$itemId"
            if (!reserved.add(jobName)) continue
            try {
                if (!isTaken(jobName) && JobPromptService.build(itemId) != null) {
                    take(jobName)
                    return jobName
                }
            } finally {
                reserved.remove(jobName)
            }
        }
        return null
    }

    private fun isTaken(jobName: String): Boolean =
        QueueRepository.findAll().any { it.name == jobName } ||
            workers.live().any { it.name == jobName } ||
            jobName in commandLine.names()
}
