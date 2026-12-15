package malteish.athlete.ui

import kotlin.math.pow
import malteish.athlete.ui.AthletePalette as P
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keeps the palette legible: WCAG 2 contrast ratios for every pair the UI draws on top of each other. */
class PaletteContrastTest {
    private fun channel(argb: Long, shift: Int): Double {
        val v = ((argb shr shift) and 0xFF) / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(argb: Long) = 0.2126 * channel(argb, 16) + 0.7152 * channel(argb, 8) + 0.0722 * channel(argb, 0)

    private fun contrast(a: Long, b: Long): Double {
        val (dark, light) = listOf(luminance(a), luminance(b)).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun assertContrast(name: String, fg: Long, bg: Long, min: Double) {
        val ratio = contrast(fg, bg)
        assertTrue("$name: %.2f:1, needs at least %.2f:1".format(ratio, min), ratio >= min)
    }

    /** Everything a tile, dialog or chip can sit on. */
    private val surfaces = mapOf(
        "background" to P.BACKGROUND,
        "card" to P.CARD,
        "bottom bar" to P.CONTAINER_LOW,
        "container high" to P.CONTAINER_HIGH,
        "container highest" to P.CONTAINER_HIGHEST,
    )

    // Roles as Theme.kt maps them: outlineVariant = BORDER (card border, dividers, chip and outlined-button outlines,
    // chart selection panel), outline = OUTLINE (text fields, checkboxes, switches), primary = MINT (selected chip and
    // active tab fill), onPrimary = BACKGROUND, surfaceContainer = CARD (tiles), surfaceVariant =
    // CONTAINER_HIGHEST (chart band fill), secondary = SECONDARY.

    @Test
    fun tilesStandOutFromThePage() {
        assertContrast("card border on background", P.BORDER, P.BACKGROUND, 3.0)
        assertContrast("card border on card", P.BORDER, P.CARD, 3.0)
        assertContrast("card fill vs background", P.CARD, P.BACKGROUND, 1.25)
        assertTrue("layers get lighter in order", listOf(
            P.CONTAINER_LOWEST, P.BACKGROUND, P.CONTAINER_LOW, P.CARD, P.CONTAINER_HIGH, P.CONTAINER_HIGHEST, P.SELECTED,
        ).map(::luminance).zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun controlOutlinesAreVisible() {
        // Chips and outlined buttons sit on the page, on cards and in dialogs.
        for (bg in listOf(P.BACKGROUND, P.CARD, P.CONTAINER_HIGH)) assertContrast("outlineVariant on ${hex(bg)}", P.BORDER, bg, 3.0)
        for ((name, bg) in surfaces) assertContrast("outline on $name", P.OUTLINE, bg, 3.0)
        // The chart selection panel (surfaceContainerHigh) inside a card, framed by outlineVariant.
        assertContrast("selection panel border on host card", P.BORDER, P.CARD, 3.0)
        assertContrast("selection panel border on its fill", P.BORDER, P.CONTAINER_HIGH, 3.0)
    }

    @Test
    fun selectionIsVisible() {
        for ((name, bg) in surfaces) {
            assertContrast("selected chip fill on $name", P.MINT, bg, 3.0)
            for (color in listOf(P.MINT, P.AMBER, P.ERROR)) {
                assertContrast("status text on $name", color, bg, 4.5)
                assertContrast("status symbol and action label", P.BACKGROUND, color, 7.0)
            }
        }
        assertContrast("choice pair label", P.BACKGROUND, P.TEXT, 7.0)
        assertContrast("choice pair selection", P.TEXT, P.CONTAINER_HIGH, 3.0)
        assertContrast("active tab indicator on bottom bar", P.MINT, P.CONTAINER_LOW, 3.0)
        assertContrast("active tab icon on indicator", P.BACKGROUND, P.MINT, 4.5)
        assertContrast("active tab label on bottom bar", P.TEXT, P.CONTAINER_LOW, 7.0)
        assertContrast("inactive tab on bottom bar", P.TEXT_MUTED, P.CONTAINER_LOW, 4.5)
    }

    @Test
    fun textIsLegible() {
        for ((name, bg) in surfaces + ("selected" to P.SELECTED)) {
            assertContrast("text on $name", P.TEXT, bg, 7.0)
            assertContrast("muted text on $name", P.TEXT_MUTED, bg, 4.5)
        }
        assertContrast("text on live screen", P.TEXT, P.LIVE_BACKGROUND, 7.0)
        assertContrast("muted text on live screen", P.TEXT_MUTED, P.LIVE_BACKGROUND, 4.5)
        assertContrast("on primary (button label)", P.BACKGROUND, P.MINT, 7.0)
        assertContrast("inverse text", P.CARD, P.INVERSE_SURFACE, 7.0)
        assertContrast("on error container", P.ON_ERROR_CONTAINER, P.ERROR_CONTAINER, 7.0)
        assertContrast("on error", P.ON_ERROR, P.ERROR, 7.0)
        for (fixed in listOf(P.INVERSE_SURFACE, P.SECONDARY)) {
            assertContrast("on fixed on ${hex(fixed)}", P.BACKGROUND, fixed, 7.0)
            assertContrast("on fixed variant on ${hex(fixed)}", P.CARD, fixed, 4.5)
        }
    }

    @Test
    fun startRowsAndFeelingSelectionAreLegible() {
        for ((accent, tile) in listOf(P.MINT to P.MORNING_TILE, P.PERIWINKLE to P.ENDURANCE_TILE, P.LAVENDER to P.STRENGTH_TILE)) {
            assertContrast("start title", P.TEXT, tile, 7.0)
            assertContrast("start subtitle", P.TEXT_MUTED, tile, 4.5)
            assertContrast("start icon", accent, tile, 3.0)
        }
        assertContrast("feeling selection", P.PERIWINKLE, P.RATING_SELECTION, 4.5)
        assertContrast("visible hidden-eye control", P.PERIWINKLE, P.BACKGROUND, 4.5)
    }

    @Test
    fun chartsAreReadable() {
        for ((name, bg) in surfaces + ("live" to P.LIVE_BACKGROUND)) {
            assertContrast("chart secondary on $name", P.CHART_SECONDARY, bg, 3.0)
            assertContrast("chart marker on $name", P.CHART_MARKER, bg, 3.0)
            assertContrast("chart primary on $name", P.TEXT, bg, 3.0)
            assertContrast("error on $name", P.ERROR, bg, 4.5)
        }
        // Shaded bands (pauses, stabilisation) get edges in onSurfaceVariant; the fill is surfaceVariant.
        for (bg in listOf(P.BACKGROUND, P.CARD, P.CONTAINER_HIGHEST)) assertContrast("band edge on ${hex(bg)}", P.TEXT_MUTED, bg, 3.0)
        for (line in listOf(P.TEXT, P.CHART_SECONDARY, P.CHART_MARKER)) assertContrast("line ${hex(line)} on band", line, P.CONTAINER_HIGHEST, 3.0)
    }

    private fun hex(argb: Long) = "#%06X".format(argb and 0xFFFFFF)
}
