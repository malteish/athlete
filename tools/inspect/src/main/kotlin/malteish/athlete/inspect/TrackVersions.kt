package malteish.athlete.inspect

import malteish.athlete.recording.TrackFilterParams

/**
 * Distance filter versions and how stored summaries map onto them.
 *
 * Only versions the build really implements are offered. The highest is `TrackFilterParams.CURRENT_VERSION` when that
 * constant exists, and 1 otherwise. Before that constant existed, `version` was only a label, so
 * `TrackFilterParams(version = 2)` would silently run version 1. Every version is built as
 * `TrackFilterParams(version = n)`, so the tool needs no change when a version is added.
 */
object TrackVersions {
    val current: Int by lazy {
        runCatching { TrackFilterParams::class.java.getField("CURRENT_VERSION").getInt(null) }.getOrNull() ?: 1
    }

    val available: Map<Int, TrackFilterParams> by lazy { (1..current).associateWith { TrackFilterParams(version = it) } }

    /**
     * Summary algorithm version (the app's `SessionSummaries.ALGORITHM_VERSION`) → distance filter version it used.
     * Version 1 used filter 1; version 2 (distance filter v2 becomes the default) uses filter 2.
     */
    val summaryFilter: Map<Long, Int> = mapOf(1L to 1, 2L to 2)

    /** The filter of summary [algorithmVersion], or null when the mapping or the filter is missing in this build. */
    fun forSummary(algorithmVersion: Long?): TrackFilterParams? = summaryFilter[algorithmVersion]?.let { available[it] }

    /** The build's default, which the app uses for new summaries. */
    val default: TrackFilterParams get() = TrackFilterParams()
}
