package malteish.athlete.inspect

import malteish.athlete.recording.TrackFilterParams

/** Distance filter versions this build implements, and the summary algorithm version the tool compares against. */
object TrackVersions {
    const val current: Int = TrackFilterParams.CURRENT_VERSION

    /** Every filter version, each built as `TrackFilterParams(version = n)`; for the GPS statistics only. */
    val available: Map<Int, TrackFilterParams> by lazy { (1..current).associateWith { TrackFilterParams(version = it) } }

    /**
     * The app's `SessionSummaries.ALGORITHM_VERSION`, which computes with the default filter. Rows of this version
     * are compared in full, older ones without their distance, newer ones not at all.
     */
    const val SUMMARY_ALGORITHM = 2L

    /** The build's default, which the app uses for new summaries. */
    val default: TrackFilterParams get() = TrackFilterParams()
}
