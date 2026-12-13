package malteish.athlete.ui

/**
 * The app's colours as plain ARGB values, so a JVM unit test (PaletteContrastTest) can check their contrast without
 * Compose. Theme.kt maps them onto every Material 3 colour role; nothing else in the UI defines its own colour.
 *
 * Dark only, neutral greys with a faint blue cast, no accent. Layers from dark to light: page (BACKGROUND), card fill
 * (CARD), dialogs and pop-ups (CONTAINER_HIGH), tracks and chart bands (CONTAINER_HIGHEST), selected chips and the
 * running banner (SELECTED). Tiles are told apart from the page mainly by their 1 dp border (BORDER).
 *
 * WCAG contrast ratios (rounded down, asserted with these minimums in the test):
 * - BORDER on BACKGROUND 3.7:1, on CARD 2.8:1; CARD vs BACKGROUND 1.29:1 (fill alone was 1.1:1 before).
 * - OUTLINE (text fields, unchecked boxes, switches) on CARD 4.9:1, on CONTAINER_HIGHEST 3.7:1.
 * - TEXT on BACKGROUND 17.6:1, on CARD 13.7:1, on SELECTED 7.6:1.
 * - TEXT_MUTED on BACKGROUND 10.3:1, on CARD 8.0:1, on CONTAINER_HIGHEST 6.0:1, on SELECTED 4.5:1.
 * - CHART_SECONDARY on CARD 7.2:1, CHART_MARKER on CARD 8.7:1, ERROR on CARD 8.9:1.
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

    const val BORDER = 0xFF666C75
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
