package swarm.service.provider.opencode.kilo

/** How many units the keys can feed so that the first key has room again when the last one is used up: keys x budget / requests one unit makes in an hour.
 *  Goes up two at a time, so a limit that is not per key shows itself before there are many units; goes down at once. */
class UnitTarget(start: Int = 8, private val floor: Int = 4) {
    var current = start; private set
    var perUnitHour = ASSUMED; private set
    private var grownAt = 0L
    private var holdUntil = 0L
    /** the units running at `at`, and the requests made since the sample before it */
    private class Sample(val at: Long, val units: Int, val requests: Int, val others: Int)
    private val samples = ArrayDeque<Sample>()
    private var unitRequests = 0
    private var otherRequests = 0

    @Synchronized fun request(fromUnit: Boolean) { if (fromUnit) unitRequests++ else otherRequests++ }

    /** call regularly with the units running now; returns the new target */
    @Synchronized fun update(now: Long, units: Int, keys: Int, perKey: Int, max: Int): Int {
        samples.addLast(Sample(now, units, unitRequests, otherRequests)); unitRequests = 0; otherRequests = 0
        while (samples.size > 1 && now - samples.first().at > WINDOW_MS) samples.removeFirst()
        val span = now - samples.first().at
        var othersHour = 0
        if (span >= MIN_SPAN_MS) {
            var unitHours = 0.0; var requests = 0; var others = 0; var prev: Sample? = null
            for (s in samples) { prev?.let { unitHours += it.units * (s.at - it.at) / KiloBudget.HOUR_MS.toDouble(); requests += s.requests; others += s.others }; prev = s }
            if (unitHours > 0.5 && requests > 0) perUnitHour = (requests / unitHours).toInt().coerceIn(60, 600)
            othersHour = (others * KiloBudget.HOUR_MS / span).toInt()
        }
        // requests of sessions that are not units (delegated tasks) come out of the same keys
        val wanted = ((keys * perKey - othersHour) / perUnitHour).coerceIn(minOf(floor, max), max)
        if (wanted < current) current = wanted
        else if (wanted > current && now >= holdUntil && now - grownAt >= GROW_MS) { current = minOf(wanted, current + 2); grownAt = now }
        return current
    }

    /** a limit that the key budget does not explain (a rested key refused early): fewer units, and no growth for a while */
    @Synchronized fun backoff(now: Long) { current = maxOf(floor, current - 2); holdUntil = now + HOLD_MS }

    companion object {
        const val ASSUMED = 150
        private const val WINDOW_MS = 30 * 60_000L
        private const val MIN_SPAN_MS = 10 * 60_000L
        private const val GROW_MS = 3 * 60_000L
        private const val HOLD_MS = 10 * 60_000L
    }
}
