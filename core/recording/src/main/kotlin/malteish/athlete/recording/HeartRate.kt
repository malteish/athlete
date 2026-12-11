package malteish.athlete.recording

/**
 * One heart-rate value as received. [valid] is false when the strap reported no skin contact or a zero value;
 * such values are stored but not used for statistics. [contact] is the strap's contact flag (null: not reported).
 */
data class HrPoint(val utcMs: Long, val bpm: Int, val valid: Boolean = bpm > 0, val contact: Boolean? = null)

data class HrStats(
    val averageBpm: Double?,
    val maxBpm: Int?,
    val minBpm: Int?,
    /** Active time covered by valid values (spec 3.1: "Zeit mit gültiger Herzfrequenz"). */
    val validMs: Long,
    val validCount: Int,
    /** Number of gaps longer than the allowed spacing between valid values within active time. */
    val gapCount: Int,
)

/**
 * Statistics over valid values within [active] intervals. Average is the arithmetic mean of the received
 * values (about one per second from the H10), not time-weighted.
 * A value covers the time to the next valid value if that follows within [maxSpacingMs]; a longer spacing is a gap.
 */
fun hrStats(points: List<HrPoint>, active: List<Interval>, maxSpacingMs: Long = 5_000): HrStats {
    val used = points.filter { it.valid && active.covers(it.utcMs) }.sortedBy { it.utcMs }
    if (used.isEmpty()) return HrStats(null, null, null, 0, 0, 0)
    var validMs = 0L
    var gaps = 0
    for ((a, b) in used.zipWithNext()) {
        val dt = b.utcMs - a.utcMs
        val sameInterval = active.firstOrNull { a.utcMs in it } == active.firstOrNull { b.utcMs in it }
        if (!sameInterval) continue
        if (dt <= maxSpacingMs) validMs += dt else gaps++
    }
    return HrStats(
        averageBpm = used.map { it.bpm }.average(),
        maxBpm = used.maxOf { it.bpm },
        minBpm = used.minOf { it.bpm },
        validMs = validMs,
        validCount = used.size,
        gapCount = gaps,
    )
}

/** One chart bucket: the minimum and maximum of the values that fall into it. */
data class Bucket(val startMs: Long, val min: Int, val max: Int)

/**
 * Reduces a series for drawing without losing extremes (spec 3.8): the time range is cut into [bucketCount]
 * equal buckets, each keeps min and max. Consecutive buckets form a run; a spacing above [maxSpacingMs]
 * between values starts a new run, so gaps stay visible as gaps.
 */
fun minMaxRuns(points: List<HrPoint>, bucketCount: Int, maxSpacingMs: Long = 5_000): List<List<Bucket>> {
    val valid = points.filter { it.valid }.sortedBy { it.utcMs }
    if (valid.isEmpty() || bucketCount <= 0) return emptyList()
    val start = valid.first().utcMs
    val span = (valid.last().utcMs - start).coerceAtLeast(1)
    val width = ((span + bucketCount - 1) / bucketCount).coerceAtLeast(1)
    val runs = mutableListOf<MutableList<Bucket>>()
    var previous: HrPoint? = null
    for (p in valid) {
        val bucketStart = start + (p.utcMs - start) / width * width
        val newRun = previous == null || p.utcMs - previous.utcMs > maxSpacingMs
        if (newRun) runs += mutableListOf<Bucket>()
        val run = runs.last()
        val last = run.lastOrNull()
        if (last != null && last.startMs == bucketStart) {
            run[run.lastIndex] = Bucket(bucketStart, minOf(last.min, p.bpm), maxOf(last.max, p.bpm))
        } else {
            run += Bucket(bucketStart, p.bpm, p.bpm)
        }
        previous = p
    }
    return runs
}
