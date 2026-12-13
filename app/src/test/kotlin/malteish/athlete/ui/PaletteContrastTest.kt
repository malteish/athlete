package malteish.athlete.ui

import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test
import malteish.athlete.ui.AthletePalette as P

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
        "container high" to P.CONTAINER_HIGH,
        "container highest" to P.CONTAINER_HIGHEST,
    )

    @Test
    fun tilesStandOutFromThePage() {
        assertContrast("card border on background", P.BORDER, P.BACKGROUND, 3.0)
        assertContrast("card border on card", P.BORDER, P.CARD, 2.5)
        assertContrast("card fill vs background", P.CARD, P.BACKGROUND, 1.25)
        assertTrue("layers get lighter in order", listOf(
            P.CONTAINER_LOWEST, P.BACKGROUND, P.CONTAINER_LOW, P.CARD, P.CONTAINER_HIGH, P.CONTAINER_HIGHEST, P.SELECTED,
        ).map(::luminance).zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun controlsAreVisibleOnEverySurface() {
        for ((name, bg) in surfaces) assertContrast("outline on $name", P.OUTLINE, bg, 3.0)
        assertContrast("selected chip vs card", P.SELECTED, P.CARD, 1.7)
    }

    @Test
    fun textIsLegible() {
        for ((name, bg) in surfaces + ("selected" to P.SELECTED)) {
            assertContrast("text on $name", P.TEXT, bg, 7.0)
            assertContrast("muted text on $name", P.TEXT_MUTED, bg, 4.5)
        }
        assertContrast("text on live screen", P.TEXT, P.LIVE_BACKGROUND, 7.0)
        assertContrast("on primary (button label)", P.BACKGROUND, P.TEXT, 7.0)
        assertContrast("inverse text", P.CARD, P.INVERSE_SURFACE, 7.0)
        assertContrast("on error container", P.ON_ERROR_CONTAINER, P.ERROR_CONTAINER, 7.0)
        assertContrast("on error", P.ON_ERROR, P.ERROR, 7.0)
    }

    @Test
    fun accentColoursStandOutWhereTheyAreDrawn() {
        for ((name, bg) in surfaces + ("live" to P.LIVE_BACKGROUND)) {
            assertContrast("chart secondary on $name", P.CHART_SECONDARY, bg, 3.0)
            assertContrast("chart marker on $name", P.CHART_MARKER, bg, 3.0)
            assertContrast("chart primary on $name", P.TEXT, bg, 3.0)
            assertContrast("error on $name", P.ERROR, bg, 4.5)
        }
    }
}
