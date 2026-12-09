package swarm.model.provider.commandline

import swarm.model.provider.UsageWindow
import swarm.model.provider.soonestReset

/** how one command-line tool is doing, kept across restarts */
class CommandLineState {
    /** how many workers it should run now */
    @Volatile var target = 0

    /** not tried before this time, and why; the reason stays until a check finds room again */
    @Volatile var outUntil = 0L
    @Volatile var outReason = ""

    @Volatile var done = 0
    @Volatile var failed = 0
    @Volatile var successStreak = 0
    @Volatile var limitStreak = 0
    @Volatile var failureStreak = 0

    @Volatile var usedPercent: Double? = null
    @Volatile var resetAt: Long? = null
    /** set by a switch that found no account with room: the first reset among them */
    @Volatile var nextReset: Long? = null
    @Volatile var tokens = 0L
    @Volatile var model: String? = null

    /** none of the accounts has room: show the first time one of them can work again */
    fun showFirstReset(accounts: List<List<UsageWindow>>, now: Long) {
        nextReset = soonestReset(accounts, now)
        nextReset?.let { resetAt = it }
    }
}
