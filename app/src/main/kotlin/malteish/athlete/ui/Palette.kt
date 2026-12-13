package malteish.athlete.ui

/**
 * The app's colours as plain ARGB values, so a JVM unit test (PaletteContrastTest) can check their contrast without
 * Compose. Theme.kt maps them onto every Material 3 colour role; the only colours outside the scheme are the chart
 * accents and the live screen's black below.
 *
 * Dark only, neutral greys with a faint blue cast, no accent. Layers from dark to light: page (BACKGROUND), card fill
 * (CARD), dialogs and pop-ups (CONTAINER_HIGH), tracks and chart bands (CONTAINER_HIGHEST), the running banner
 * (SELECTED). Selected chips and the active bottom-bar tab's indicator are filled with TEXT and carry a dark label or
 * icon (the tab's label sits on the bar and stays light), plus a checkmark on chips, so a selection never depends on a subtle shade.
 *
 * WCAG 2 contrast ratios, rounded down to one decimal (the test asserts the minimum in brackets):
 * - BORDER (card border, dividers, chip and outlined-button outlines) on BACKGROUND 4.9, CARD 3.8, CONTAINER_HIGH 3.3 [3.0].
 * - CARD vs BACKGROUND 1.29 (two decimals here) [1.25]; the border, not the fill, separates tiles.
 * - OUTLINE (text fields, checkboxes, switches) on BACKGROUND 6.4, CARD 4.9, CONTAINER_HIGH 4.4, CONTAINER_HIGHEST 3.7 [3.0].
 * - TEXT on BACKGROUND 17.6, CARD 13.7, CONTAINER_HIGHEST 10.2, SELECTED 7.6 [7.0]; selected fill TEXT vs CARD 13.7 [3.0].
 * - TEXT_MUTED on BACKGROUND 10.3, CARD 8.0, CONTAINER_HIGHEST 6.0, SELECTED 4.5, live black 11.1 [4.5].
 * - Chart band edges use TEXT_MUTED: on the band fill 6.0, on CARD 8.0 [3.0].
 * - CHART_SECONDARY on CARD 7.2, CHART_MARKER on CARD 8.7, ERROR on CARD 8.9 [3.0 / 3.0 / 4.5].
 */
object AthletePalette {
    const val BACKGROUND = 0xFF0B0C0E
    const val CONTAINER_LOWEST = 0xFF070809
    const val CONTAINER_LOW = 0xFF15171A
    const val CARD = 0xFF22262B
    const val CONTAINER_HIGH = 0xFF2B2F35
    const val CONTAINER_HIGHEST = 0xFF363A41
    const val SURFACE_BRIGHT = 0xFF3C4148
    const val SELECTED = 0xFF474D56

    const val BORDER = 0xFF7A808A
    const val OUTLINE = 0xFF8E949D

    const val TEXT = 0xFFF2F3F5
    const val TEXT_MUTED = 0xFFB8BDC5
    const val SECONDARY = 0xFFD4D8DE
    const val INVERSE_SURFACE = 0xFFE3E5E9

    const val ERROR = 0xFFFFB4A9
    const val ON_ERROR = 0xFF3A0D08
    const val ERROR_CONTAINER = 0xFF5C1A12
    const val ON_ERROR_CONTAINER = 0xFFFFDAD4

    /** Second line in a chart, e.g. a comparison. */
    const val CHART_SECONDARY = 0xFF8AB4F8

    /** Markers in a chart, e.g. where a protocol changed. */
    const val CHART_MARKER = 0xFFFFB74D

    /** The live screen's page: pure black for OLED and sunlight. */
    const val LIVE_BACKGROUND = 0xFF000000
}
