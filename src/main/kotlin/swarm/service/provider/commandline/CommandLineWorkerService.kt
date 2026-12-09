package swarm.service.provider.commandline

import toolkit.process.killTree
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import swarm.client.commandline.CommandLineProcessClient
import swarm.model.event.DaemonEvent
import swarm.model.provider.ProviderStatus
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.commandline.CommandLineWorker
import swarm.model.provider.nextTry
import swarm.repository.project.ProjectFileRepository
import swarm.repository.provider.CommandLineSettingsRepository
import swarm.repository.provider.CommandLineStateRepository
import swarm.service.provider.commandline.antigravity.AntigravityProvider
import swarm.service.provider.commandline.codex.CodexProvider
import swarm.support.EventBus
import swarm.support.Logger
import swarm.support.Settings
import swarm.support.pyDetached

/**
 * The workers that run through command-line tools, beside the opencode ones: same jobs, prompts, report files and
 * check. This class decides which run; CommandLineJobService does the turns and CommandLineTuningService sets how many.
 */
class CommandLineWorkerService(
    /** false until the daemon has adopted what was already running */
    private val isSchedulerReady: () -> Boolean,
    /** hands over the next free job; the argument registers it. Returns its name. */
    private val claimJob: suspend ((String) -> Unit) -> String?,
) {
    /** the tools that can take jobs */
    private val tools = listOf<CommandLineProvider>(CodexProvider, AntigravityProvider)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states: Map<String, CommandLineState> = tools.associate { it.id to CommandLineState() }
    private val settings = CommandLineSettingsRepository(tools.associate { it.id to it.defaults })
    private val savedState = CommandLineStateRepository()
    private val process = CommandLineProcessClient(scope)
    private val tuning = CommandLineTuningService(settings, ::save)

    val workers = ConcurrentHashMap<String, CommandLineWorker>()

    /** jobs claimed with their prompt built, waiting for a slot, so a finished worker is replaced at once */
    private val ready = ConcurrentLinkedQueue<String>()
    private val ticking = Mutex()
    private val claiming = Mutex()
    private val accountLock = Any()

    init {
        for (tool in tools) tool.workers = this
    }

    fun names(): Set<String> = workers.keys.toSet() + ready

    private fun save() = savedState.save(states, workers.values)

    private fun runningOn(tool: CommandLineProvider) = workers.values.count { it.provider == tool.id }

    // ---- after a restart ----

    /** kill the processes the previous daemon left behind and continue their conversations */
    fun restore() {
        settings.reload()
        process.prepare()
        val saved = savedState.load(states)
        if (Settings.SHADOW) return
        for (entry in saved) {
            killLeftover(entry)
            val conversation = entry.conversationId ?: continue
            if (entry.name !in ProjectFileRepository.openItems() || states[entry.provider] == null) continue
            val worker = CommandLineWorker(entry.name, entry.provider)
            worker.conversationId = conversation
            worker.turn = entry.turn
            workers[entry.name] = worker
            launchJob(worker, "The orchestrator restarted while you were working. Re-read your progress file and continue this unit.")
        }
    }

    private fun killLeftover(entry: CommandLineStateRepository.SavedWorker) {
        val processId = entry.processId ?: return
        ProcessHandle.of(processId).ifPresent { running ->
            // the start time tells our process from a later one that got the same id
            val startedAt = running.info().startInstant().map { it.toEpochMilli() }.orElse(-1)
            if (startedAt == entry.processStartedAt) running.killTree()
        }
    }

    // ---- the regular round ----

    /** start workers up to each tool's current count */
    suspend fun tick() {
        if (Settings.SHADOW || !isSchedulerReady()) return
        ticking.withLock {
            try {
                settings.reload()
                killStalled()
                for (tool in tools) fillSlots(tool)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.log("ext tick error", e.toString().take(160))
            }
        }
        claimAhead()
    }

    private fun killStalled() {
        for (worker in workers.values) {
            val running = worker.process ?: continue
            val lastSignOfLife = maxOf(worker.lastOutputAt, ProjectFileRepository.mtime(worker.progressFile))
            if (running.isAlive && System.currentTimeMillis() - lastSignOfLife > STALL_MS) {
                Logger.note("STALL", worker.name, "${worker.provider}: silent ${STALL_MS / 60_000} min, turn killed")
                running.toHandle().killTree()
            }
        }
    }

    private suspend fun fillSlots(tool: CommandLineProvider) {
        val current = settings.of(tool.id) ?: return
        val state = states.getValue(tool.id)
        if (!current.enabled || tool.binary() == null) return
        if (!isBackIn(tool, current, state)) return
        adjustTarget(current, state)

        var running = runningOn(tool)
        while (running < minOf(state.target, current.max)) {
            if (!tuning.machineHasRoom(tool, running)) break
            val jobName = ready.peek() ?: break
            if (jobName !in ProjectFileRepository.openItems()) {
                ready.poll()
                continue
            }
            startWorker(tool, jobName)
            running++
            delay(500)   // one start at a time: the memory reading has to see the previous one
        }
    }

    /** false while the tool is out; probes it again with one worker when its time has come */
    private fun isBackIn(tool: CommandLineProvider, current: CommandLineSettings, state: CommandLineState): Boolean {
        val now = System.currentTimeMillis()
        if (state.outUntil > now) return false
        if (state.outReason.isEmpty()) return true

        val recheck = tool.recheckMs(current)
        if (recheck != null && !switchAccount(tool, current, "probe")) {
            state.outUntil = nextTry(now, now + recheck, state.nextReset)
            save()
            return false
        }
        state.outReason = ""
        state.target = 1
        state.limitStreak = 0
        state.failureStreak = 0
        tuning.announce("${tool.title}: probing again with one worker")
        return true
    }

    private fun adjustTarget(current: CommandLineSettings, state: CommandLineState) {
        if (state.target <= 0) state.target = current.start
        // `start` is what a healthy tool runs; only limits and failures take it below that
        if (state.limitStreak == 0 && state.failureStreak < 3) state.target = maxOf(state.target, current.start)
        state.target = state.target.coerceIn(1, maxOf(1, current.max))
    }

    private fun startWorker(tool: CommandLineProvider, jobName: String) {
        val worker = CommandLineWorker(jobName, tool.id)
        workers[jobName] = worker
        ready.remove(jobName)
        ProjectFileRepository.archivePrevOutput(worker.name, worker.progressFile)
        launchJob(worker, resumeMessage = null)
    }

    // ---- claiming jobs ahead ----

    /** how many prompts to keep ready: one per slot of the tools that can work now */
    private fun wantedReady(): Int {
        val now = System.currentTimeMillis()
        val slots = tools.sumOf { tool ->
            val current = settings.of(tool.id)
            val usable = current != null && current.enabled && tool.binary() != null && states.getValue(tool.id).outUntil <= now
            if (usable) current!!.max else 0
        }
        return slots.coerceAtMost(4)
    }

    private fun claimAhead() {
        scope.launch {
            if (!claiming.tryLock()) return@launch
            var added = false
            try {
                if (wantedReady() == 0) ready.clear()
                while (ready.size < wantedReady()) {
                    claimJob { ready.add(it) } ?: break
                    added = true
                    scope.launch { tick() }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.log("ext fill error", e.toString().take(160))
            } finally {
                claiming.unlock()
            }
            if (added) tick()
        }
    }

    // ---- one job ----

    private fun launchJob(worker: CommandLineWorker, resumeMessage: String?) {
        scope.launch {
            val tool = tools.first { it.id == worker.provider }
            try {
                Logger.say("STARTED ${worker.name} on ${tool.id}")
                EventBus.emit(DaemonEvent.UnitStarted(worker.name))
                EventBus.emit(DaemonEvent.QueueChanged)
                when (val end = runnerFor(tool, worker).run(resumeMessage)) {
                    JobEnd.Passed -> succeed(tool, worker)
                    is JobEnd.Failed -> fail(tool, worker, end.why)
                    JobEnd.Released -> release(worker, "released")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.log(worker.name, "ext worker error", e.toString().take(200))
                release(worker, "worker error")
            }
        }
    }

    private fun runnerFor(tool: CommandLineProvider, worker: CommandLineWorker) = CommandLineJobService(
        tool = tool,
        state = states.getValue(tool.id),
        worker = worker,
        settings = { settings.of(tool.id)!! },
        process = process,
        tuning = tuning,
        switchAccount = { current, who -> switchAccount(tool, current, who) },
        save = ::save,
    )

    /**
     * Use another stored account. One at a time, because every process of a tool shares the credential; a worker that
     * finds room already (another one switched first) just goes on.
     */
    private fun switchAccount(tool: CommandLineProvider, current: CommandLineSettings, who: String): Boolean =
        synchronized(accountLock) {
            current.rotate.isNotEmpty() && tool.rotateAccount(current, states.getValue(tool.id), who)
        }

    // ---- how jobs end ----

    private fun succeed(tool: CommandLineProvider, worker: CommandLineWorker) {
        tuning.onSuccess(tool, states.getValue(tool.id))
        Logger.say("${worker.name} DONE on ${tool.id} after ${worker.turn} turn(s)")
        workers.remove(worker.name)
        save()
        pyDetached("tools/triage.py", worker.name)
        EventBus.emit(DaemonEvent.UnitFinished(worker.name))
        scope.launch { tick() }
    }

    private fun fail(tool: CommandLineProvider, worker: CommandLineWorker, why: String) {
        val state = states.getValue(tool.id)
        tuning.onFailure(tool, state)
        Logger.note("EXT-FAILED", worker.name, "${tool.id}: $why")
        workers.remove(worker.name)
        save()
        EventBus.emit(DaemonEvent.UnitFinished(worker.name))
        if (state.failureStreak >= 6) tuning.takeOut(tool, state, "6 items failed in a row, last: $why", null)
        scope.launch { tick() }
    }

    /** hand the job back; a partial report is renamed so it does not look like a dead worker */
    private fun release(worker: CommandLineWorker, why: String) {
        if (workers.remove(worker.name) == null) return
        if (worker.progressFile.exists() && !ProjectFileRepository.isDone(worker.progressFile)) {
            ProjectFileRepository.archivePrevOutput(worker.name, worker.progressFile)
        }
        Logger.log(worker.name, worker.provider, why)
        save()
        EventBus.emit(DaemonEvent.QueueChanged)
        scope.launch { tick() }
    }

    // ---- operator ----

    /** `!drop` and `!restart` act now; other text joins the next turn. False when the name is not one of ours. */
    fun nudge(name: String, text: String): Boolean {
        val worker = workers[name] ?: return false
        when {
            text.startsWith("!drop") -> worker.dropped = true
            text.startsWith("!restart") || text.startsWith("!retry") -> {}
            else -> worker.operatorNote = "\nORCHESTRATOR NOTE: $text"
        }
        worker.process?.let { it.toHandle().killTree() }
        Logger.note("NUDGE", name, text.take(100))
        return true
    }

    internal fun settingsOf(id: String) = settings.of(id)

    /** switch a tool on or off, say whether it may open sign-in pages, or change its ceiling. False when the id names no tool. */
    @Synchronized
    fun configure(id: String, enabled: Boolean?, max: Int?, signIn: Boolean?): Boolean {
        val state = states[id] ?: return false
        // either switch means "try again now": a tool that was out for a missing login can work after a sign-in
        if (enabled == true || signIn == true) {
            state.outUntil = 0
            state.outReason = ""
            state.failureStreak = 0
            state.limitStreak = 0
        }
        settings.update(id, enabled, max, signIn)
        scope.launch { tick() }
        return true
    }

    // ---- status ----

    fun unitsJson(): List<JsonObject> = workers.values.map { CommandLineStatusService.toJson(it) }

    fun providerStatuses(): List<ProviderStatus> {
        settings.reload()
        return tools.map { it.status(runningOn(it)) }
    }

    internal fun statusOf(tool: CommandLineProvider, running: Int): ProviderStatus =
        CommandLineStatusService.of(tool, states.getValue(tool.id), settings.of(tool.id), running)

    private companion object {
        const val STALL_MS = 15 * 60_000L
    }
}
