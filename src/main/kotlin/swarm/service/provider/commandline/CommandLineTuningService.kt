package swarm.service.provider.commandline

import java.io.File
import java.lang.management.ManagementFactory
import java.time.Instant
import java.time.ZoneId
import swarm.client.commandline.CommandLineErrorClassifier
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.nextTry
import swarm.repository.provider.CommandLineSettingsRepository
import swarm.support.Logger
import swarm.support.Settings

/**
 * How many workers each tool should run: more while jobs succeed and the machine has room, half on a rate limit, none
 * ("out") when the quota is used up, until the reset time or the next check.
 */
class CommandLineTuningService(
    private val settings: CommandLineSettingsRepository,
    private val save: () -> Unit,
) {
    private val events = File(Settings.PROGRESS_DIRECTORY, "provider_events.txt")

    // ---- room on the machine ----

    private val machine get() = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean

    private fun freeMb(): Long = machine.freeMemorySize / 1_048_576

    private fun cpuPercent(): Int = (machine.cpuLoad * 100).toInt()

    /** false, and says why, when another worker would crowd the machine */
    fun machineHasRoom(tool: CommandLineProvider, alreadyRunning: Int): Boolean {
        if (freeMb() < settings.minFreeMb) {
            Logger.log("ext: only ${freeMb()} MB free, not adding a ${tool.id} worker")
            return false
        }
        if (alreadyRunning > 0 && cpuPercent() > settings.maxCpuPercent) {
            Logger.log("ext: processor at ${cpuPercent()}%, not adding a ${tool.id} worker")
            return false
        }
        return true
    }

    // ---- results of jobs ----

    fun onSuccess(tool: CommandLineProvider, state: CommandLineState) {
        state.done++
        state.successStreak++
        state.failureStreak = 0
        state.limitStreak = 0
        val max = settings.of(tool.id)?.max ?: 1
        val roomToGrow = freeMb() > settings.minFreeMb + 500 && cpuPercent() <= settings.maxCpuPercent
        if (state.successStreak >= state.target && state.target < max && roomToGrow) {
            state.target++
            state.successStreak = 0
            Logger.say("TUNE ${tool.id}: ${state.target} workers (steady successes)")
        }
    }

    fun onFailure(tool: CommandLineProvider, state: CommandLineState) {
        state.failed++
        state.failureStreak++
        state.successStreak = 0
        if (state.failureStreak >= 3 && state.target > 1) {
            state.target = 1
            Logger.say("TUNE ${tool.id}: 1 worker (${state.failureStreak} failed items in a row)")
        }
    }

    /** a rate limit: half as many workers. True when the tool is now out. */
    @Synchronized
    fun onLimit(tool: CommandLineProvider, state: CommandLineState, error: String): Boolean {
        if (state.outUntil > System.currentTimeMillis()) return true
        state.limitStreak++
        state.successStreak = 0
        val before = state.target
        state.target = maxOf(1, state.target / 2)
        if (before != state.target) Logger.say("TUNE ${tool.id}: ${state.target} workers (rate limit)")

        if (!CommandLineErrorClassifier.isUsedUp(error) && state.limitStreak < 4) return false
        val reset = state.resetAt?.takeIf { (state.usedPercent ?: 0.0) >= 90 }
        takeOut(tool, state, error.replace('\n', ' ').take(200), reset)
        return true
    }

    /** stop using the tool for a while */
    @Synchronized
    fun takeOut(tool: CommandLineProvider, state: CommandLineState, reason: String, until: Long?) {
        val now = System.currentTimeMillis()
        if (state.outUntil > now) return
        val needsAPerson = listOf("needs sign-in", "tool calls are denied", "no preferred").any { reason.startsWith(it) }
        val pause = if (needsAPerson) 24 * 3_600_000L else 5 * 3_600_000L
        state.outUntil = until?.takeIf { it > now } ?: (now + pause)

        // one account's reset time says nothing about the others
        val recheck = settings.of(tool.id)?.let { tool.recheckMs(it) }
        if (recheck != null && !reason.startsWith("tool calls are denied")) {
            state.outUntil = nextTry(now, minOf(state.outUntil, now + recheck), state.nextReset)
        }
        state.outReason = reason
        state.target = 0
        val nextTryAt = Instant.ofEpochMilli(state.outUntil).atZone(ZoneId.systemDefault()).toLocalDateTime().withNano(0)
        announce("${tool.title} OUT: $reason. Next try $nextTryAt")
        save()
    }

    fun announce(text: String) {
        Logger.note("PROVIDER", "ext", text)
        runCatching { events.appendText(java.time.LocalDateTime.now().withNano(0).toString() + " " + text + "\n") }
    }
}
