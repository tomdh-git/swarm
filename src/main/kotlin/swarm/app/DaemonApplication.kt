package swarm.app

import swarm.client.opencode.OpenCodeEventClient
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import swarm.controller.command.OperatorCommandController
import swarm.controller.file.FileCommandController
import swarm.controller.http.ProviderHttpController
import swarm.controller.http.ReviewHttpController
import swarm.controller.http.StatusHttpController
import swarm.controller.http.TaskHttpController
import swarm.controller.http.WorkerHttpController
import toolkit.http.JsonHttpServer
import swarm.controller.http.EventStreamController
import swarm.manager.JobManager
import swarm.manager.ProviderManager
import swarm.manager.ReviewManager
import swarm.manager.WorkerManager
import swarm.model.event.DaemonEvent
import swarm.repository.job.QueueRepository
import swarm.repository.worker.LiveWorkerRepository
import swarm.repository.worker.WorkerRepository
import swarm.service.job.JobQueueService
import swarm.service.job.JobStartService
import swarm.service.provider.ProviderRegistry
import swarm.service.provider.commandline.CommandLineWorkerService
import swarm.service.review.ReportJudgementService
import swarm.service.review.ReviewPassService
import swarm.service.review.ReviewWatchService
import swarm.service.review.TickService
import swarm.service.session.OutsideSessionService
import swarm.service.session.SessionEventService
import swarm.service.status.StatusMirrorService
import swarm.service.status.StatusService
import swarm.service.task.DelegatedTaskService
import swarm.service.worker.WorkerHealthService
import swarm.service.worker.WorkerLifecycleService
import swarm.service.worker.WorkerNudgeService
import swarm.service.worker.WorkerStatusService
import swarm.service.worker.WorkerTurnService
import swarm.support.EventBus
import toolkit.json.JSON
import swarm.support.Logger
import swarm.support.Settings
import toolkit.json.str

/**
 * The daemon keeps one worker per checklist item running. This class is the only place its parts are built, so the
 * constructor calls below are the map of who uses whom: repositories, then services, then managers, then controllers.
 *
 * SHADOW=1 OCD_PORT=4778 runs it observe-only: same events, decisions journalled as "would ...", no side effects.
 */
class DaemonApplication {
    // ---- repositories ----
    private val workers = LiveWorkerRepository()

    // ---- services: providers ----
    private val providers = ProviderRegistry()

    // the command-line pool and the job manager need each other: the pool only gets the two questions it asks
    private val commandLine: CommandLineWorkerService = CommandLineWorkerService(
        isSchedulerReady = { jobManager.isReady },
        claimJob = { take -> jobManager.claimJob(take) },
    )

    // ---- services: workers ----
    private val lifecycle = WorkerLifecycleService(workers, providers)
    private val turns = WorkerTurnService(workers, lifecycle, providers)
    private val health = WorkerHealthService(workers, lifecycle, turns, providers)
    private val operator = WorkerNudgeService(workers, lifecycle, turns, providers)
    private val delegatedTasks = DelegatedTaskService(providers)
    private val outsideSessions = OutsideSessionService(providers, workers)
    private val sessionEvents = SessionEventService(providers, workers, lifecycle, turns, health, outsideSessions)

    // ---- services: jobs and review ----
    private val jobStart = JobStartService(providers, workers, lifecycle, commandLine)
    private val queueFill = JobQueueService(providers, workers, jobStart, commandLine)
    private val ticks = TickService()
    private val reviewPasses = ReviewPassService(ticks, providers, workers, lifecycle, commandLine)

    // ---- managers ----
    private val providerManager = ProviderManager(providers, commandLine, workers)
    private val workerManager = WorkerManager(
        workers, lifecycle, turns, health, operator, sessionEvents, delegatedTasks,
    )
    private val jobManager: JobManager = JobManager(jobStart, queueFill, ReviewWatchService())
    private val reviewManager = ReviewManager(ticks, reviewPasses, ReportJudgementService(ticks), workerManager, jobManager)

    // ---- status and controllers ----
    private val statusService = StatusService(
        workerManager, jobManager, providerManager, reviewManager,
        providers, commandLine, WorkerStatusService(providers, workers), outsideSessions,
    )
    private val mirrors = StatusMirrorService(workerManager, jobManager, providerManager, commandLine)
    private val commands = OperatorCommandController(workerManager, jobManager, commandLine)
    private val eventStream = EventStreamController()
    private val httpServer = JsonHttpServer(
        port = Settings.PORT,
        controllers = listOf(
            StatusHttpController(statusService, eventStream),
            WorkerHttpController(commands, workerManager, jobManager),
            TaskHttpController(workerManager),
            ProviderHttpController(providerManager),
            ReviewHttpController(reviewManager),
        ),
    )
    private val fileController = FileCommandController(commands, workerManager, jobManager, providerManager)

    // ---- startup ----

    suspend fun run(): Unit = coroutineScope {
        claimThePort()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> Logger.log("UNCAUGHT", e.stackTraceToString().take(400)) }
        val shadow = if (Settings.SHADOW) " (SHADOW: no side effects)" else ""
        Logger.say("OCD started$shadow port ${Settings.PORT} maxrun ${Settings.MAX_RUNNING} (kotlin)")

        providerManager.start()
        adoptWhatWasRunning()
        jobManager.allowStarting()
        providerManager.restoreCommandLineWorkers()
        workerManager.restoreTasks()

        listen()
        launch(Dispatchers.Default) { everyThirtySeconds() }

        workerManager.continueIdle("start")
        startWork()
        awaitCancellation()
    }

    /** only one daemon runs: the bind fails when another copy holds the port */
    private fun claimThePort() {
        try {
            httpServer.serve()
        } catch (e: java.net.BindException) {
            println("ocd: port ${Settings.PORT} busy, another ocd runs; exiting")
            exitProcess(0)
        }
        if (Settings.SHADOW) {
            Logger.log("shadow: HTTP only, no file adapters, no mirrors")
            return
        }
        File(Settings.STATE_DIRECTORY, "ocd.lock").writeText(ProcessHandle.current().pid().toString())
        fileController.start()
        mirrors.writeSoon()
    }

    /** live workers from the database, plus what the older daemon and keeper left in their files */
    private suspend fun adoptWhatWasRunning() {
        val seen = LinkedHashMap<String, Triple<String, String, String>>()
        for (row in WorkerRepository.findLive()) seen[row.id] = Triple(row.id, row.name, row.file)
        for (entry in keeperFile("keeper-units.json")) {
            val id = entry.str("id") ?: continue
            if (id !in seen) seen[id] = Triple(id, entry.str("name") ?: "", entry.str("file") ?: "")
        }
        workerManager.adopt(seen.values.filterNot { it.first.startsWith("ext_") })

        if (!Settings.SHADOW) {
            for (entry in keeperFile("keeper-queue.json")) {
                val id = entry.str("id") ?: continue
                val name = entry.str("name") ?: continue
                QueueRepository.add(id, name, entry.str("file") ?: "", entry.str("promptFile") ?: "")
            }
        }
        // queue rows for sessions that are already running
        for (job in jobManager.queued()) if (workerManager.has(job.id)) QueueRepository.remove(job.name)
    }

    private fun keeperFile(name: String) =
        runCatching { JSON.parseToJsonElement(File(Settings.STATE_DIRECTORY, name).readText()).jsonArray.map { it.jsonObject } }
            .getOrDefault(emptyList())

    // ---- events ----

    private fun CoroutineScope.listen() {
        launch(Dispatchers.Default) {
            EventBus.flow.collect { event ->
                workerManager.onDaemonEvent(event)
                jobManager.onDaemonEvent(event)
                reviewManager.onDaemonEvent(event)
                mirrors.onDaemonEvent(event)
                eventStream.onDaemonEvent(event)
            }
        }
        launch(Dispatchers.Default) {
            OpenCodeEventClient.listen(
                { workerManager.onSessionEvent(it) },
                { shutdown -> EventBus.emit(if (shutdown) DaemonEvent.OcShutdown else DaemonEvent.OcReconnected) },
            )
        }
    }

    // ---- the 30 second round ----

    private suspend fun CoroutineScope.everyThirtySeconds() {
        var round = 0
        var lastPassAt = System.currentTimeMillis()
        while (true) {
            delay(30_000)
            try {
                val passDue = Settings.TICK_EVERY_MS > 0 && System.currentTimeMillis() - lastPassAt >= Settings.TICK_EVERY_MS
                if (!Settings.SHADOW && passDue && !reviewManager.isPassRunning) {
                    lastPassAt = System.currentTimeMillis()
                    launch(Dispatchers.Default) { reviewEverything() }   // on its own: it compiles for minutes
                }
                if (!Settings.SHADOW && ++round % 10 == 0) jobManager.triageUnreviewedReports()
                workerManager.reconcile()
                providerManager.maintain()
                startWork()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.log("tick error", e.toString().take(100))
            }
        }
    }

    private suspend fun startWork() {
        jobManager.fillQueue()
        jobManager.startQueuedJobs()
        providerManager.runCommandLineWorkers()
    }

    private suspend fun reviewEverything() {
        try {
            reviewManager.pass(asked = false)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Logger.log("tick pass error", e.toString().take(160))
        }
    }
}
