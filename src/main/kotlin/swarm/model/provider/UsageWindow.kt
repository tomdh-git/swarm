package swarm.model.provider

/** one usage window of an account: how full it is, and when it empties again (epoch ms, 0 = not told) */
data class UsageWindow(val usedPct: Double, val resetAt: Long)

const val FULL_PCT = 97.0

/** one account: 0 when no window is full; otherwise the time its LAST full window empties, or null when that is not told */
fun readyAt(windows: List<UsageWindow>): Long? {
    val full = windows.filter { it.usedPct >= FULL_PCT }
    if (full.isEmpty()) return 0
    return if (full.any { it.resetAt <= 0 }) null else full.maxOf { it.resetAt }
}

/** several accounts, none with room: the first time one of them can work again, or null when none says */
fun soonestReset(accounts: List<List<UsageWindow>>, now: Long): Long? = accounts.mapNotNull { readyAt(it) }.filter { it > now }.minOrNull()

/** when to try an out provider again: at its planned time, or right after a reset that comes sooner */
fun nextTry(now: Long, planned: Long, reset: Long?): Long = if (reset != null && reset > now) minOf(planned, reset + 5_000) else planned
