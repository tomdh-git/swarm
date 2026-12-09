package swarm.service.provider.opencode.kilo

/** What each Kilo key has served in the last hour. Measured 2026-12-07: a key stops at about 300 requests and answers again within about an hour. */
class KiloBudget(val perKey: Int = 290) {
    private val sent = HashMap<String, ArrayDeque<Long>>()
    /** key -> until when it has no room, because it answered with a limit */
    private val limited = HashMap<String, Long>()

    @Synchronized fun record(key: String, now: Long) { sent.getOrPut(key) { ArrayDeque() }.addLast(now) }
    @Synchronized fun limit(key: String, now: Long) { limited[key] = now + REST_MS }
    @Synchronized fun served(key: String, now: Long): Int {
        val q = sent[key] ?: return 0
        while (q.isNotEmpty() && now - q.first() >= HOUR_MS) q.removeFirst()
        return q.size
    }
    @Synchronized fun room(key: String, now: Long): Int = if (now < (limited[key] ?: 0)) 0 else (perKey - served(key, now)).coerceAtLeast(0)

    /** the order to try keys in: the most room first, among equals the longest unused */
    @Synchronized fun order(keys: List<String>, now: Long): List<String> =
        keys.sortedWith(compareByDescending<String> { room(it, now) }.thenBy { sent[it]?.lastOrNull() ?: 0L })

    @Synchronized fun export(): Map<String, List<Long>> = sent.mapValues { it.value.toList() }
    @Synchronized fun restore(key: String, times: List<Long>) { sent[key] = ArrayDeque(times.sorted()) }

    companion object {
        const val HOUR_MS = 3_600_000L
        /** a key that said it is limited is not preferred again before this */
        const val REST_MS = 45 * 60_000L
    }
}
