package swarm.service.provider.commandline.antigravity

import swarm.client.antigravity.AntigravityClient
import swarm.model.provider.UsageWindow
import swarm.model.provider.commandline.CommandLineSettings
import swarm.model.provider.commandline.CommandLineState
import swarm.model.provider.readyAt
import swarm.support.Logger
import java.io.File
import java.time.Instant

/** The quota of Antigravity's current account, and moving to another stored one. */
class AntigravityAccountService(binary: () -> File?, environment: () -> Map<String, String>) {
    private val client = AntigravityClient(binary, environment)

    /** percent used and reset time of the current account's tightest window */
    fun usage(): Pair<Double, Long>? = client.usage()?.let { tightest(it) }?.let { it.usedPct to it.resetAt }

    /**
     * agy-auth's own "healthiest account" pick cannot see the quota of most stored accounts (lookups are refused), so
     * it kept landing on used-up ones. So: switch to each stored account by id and ask agy itself whether it has room.
     * By id, not by position, because agy-auth reorders its list on every switch. An unreadable account is skipped.
     */
    fun rotateAccount(spec: CommandLineSettings, state: CommandLineState, who: String): Boolean {
        val seen = mutableListOf<List<UsageWindow>>()      // every account looked at, for the first reset among them
        state.nextReset = null
        if (currentHasRoom(state, seen)) return true

        val ids = client.storedAccountIds(spec.rotate)
        for (id in ids) {
            val exitCode = client.switchTo(spec.rotate, id)
            if (exitCode != 0) {
                Logger.note("ROTATE", who, "agy $id: switch failed, exit $exitCode")
                continue
            }
            if (currentHasRoom(state, seen)) {
                Logger.say("ROTATE agy: $id has room (${state.usedPercent?.toInt()}% used), $who goes on")
                return true
            }
        }
        state.showFirstReset(seen, System.currentTimeMillis())      // of any account, not of the one looked at last
        val firstReset = state.nextReset?.let { ", first reset ${Instant.ofEpochMilli(it)}" } ?: ""
        Logger.note("ROTATE", who, "agy: none of ${ids.size} stored accounts has room, ${seen.size} readings$firstReset")
        return false
    }

    /** read the current account, note its usage in `state`, and add what was read to `seen` */
    private fun currentHasRoom(state: CommandLineState, seen: MutableList<List<UsageWindow>>): Boolean {
        val windows = client.usage() ?: return false
        seen += windows
        val fullest = tightest(windows)
        state.usedPercent = fullest.usedPct
        state.resetAt = fullest.resetAt
        return readyAt(windows) == 0L
    }

    /** the fullest window; of several full ones, the one that empties last */
    private fun tightest(windows: List<UsageWindow>): UsageWindow =
        windows.sortedWith(compareByDescending<UsageWindow> { it.usedPct }.thenByDescending { it.resetAt }).first()
}
