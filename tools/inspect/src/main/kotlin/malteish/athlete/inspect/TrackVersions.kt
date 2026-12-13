package malteish.athlete.inspect

import malteish.athlete.recording.TrackFilterParams

/**
 * Distance filter versions and how stored summaries map onto them. Every version up to
 * `TrackFilterParams.CURRENT_VERSION` is built as `TrackFilterParams(version = n)`, so the tool needs no change when
 * core adds a version; only [summaryFilter] needs the new summary algorithm version.
 */
object TrackVersions {
    const val current: Int = TrackFilterParams.CURRENT_VERSION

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
