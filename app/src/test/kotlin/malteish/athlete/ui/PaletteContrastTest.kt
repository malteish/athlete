package malteish.athlete.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Check WCAG 2 contrast ratios for each palette, including custom charts and controls. */
@RunWith(Parameterized::class)
class PaletteContrastTest(private val theme: AppTheme) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun themes() = AppTheme.entries.toList()
    }

    private val palette = theme.palette

    private fun contrast(a: Color, b: Color): Double {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun assertContrast(name: String, fg: Color, bg: Color, min: Double) {
        val ratio = contrast(fg, bg)
        assertTrue("$name: %.2f:1, needs at least %.2f:1".format(ratio, min), ratio >= min)
    }

    /** Everything a tile, dialog or chip can sit on. */
    private val surfaces = mapOf(
        "background" to palette.background,
        "card" to palette.card,
        "bottom bar" to palette.containerLow,
        "container high" to palette.containerHigh,
        "container highest" to palette.containerHighest,
    )

    @Test
    fun tilesStandOutFromThePage() {
        assertContrast("card border on background", palette.border, palette.background, 3.0)
        assertContrast("card border on card", palette.border, palette.card, 3.0)
        assertContrast("card fill vs background", palette.card, palette.background, 1.25)
        assertTrue("layers progress in order", listOf(
            palette.containerLowest, palette.background, palette.containerLow, palette.card, palette.containerHigh, palette.containerHighest, palette.selected,
        ).map { it.luminance() }.zipWithNext().all { (a, b) -> if (theme == AppTheme.DARK) a < b else a > b })
    }

    @Test
    fun controlOutlinesAreVisible() {
        // Chips and outlined buttons sit on the page, on cards and in dialogs.
        for (bg in listOf(palette.background, palette.card, palette.containerHigh)) assertContrast("outlineVariant on ${hex(bg)}", palette.border, bg, 3.0)
        for ((name, bg) in surfaces) assertContrast("outline on $name", palette.outline, bg, 3.0)
        // The chart selection panel (surfaceContainerHigh) inside a card, framed by outlineVariant.
        assertContrast("selection panel border on host card", palette.border, palette.card, 3.0)
        assertContrast("selection panel border on its fill", palette.border, palette.containerHigh, 3.0)
    }

    @Test
    fun selectionIsVisible() {
        for ((name, bg) in surfaces) {
            assertContrast("selected chip fill on $name", palette.primary, bg, 3.0)
            for (color in listOf(palette.primary, palette.warning, palette.error)) {
                assertContrast("status text on $name", color, bg, 4.5)
                assertContrast("status symbol and action label", palette.background, color, 7.0)
            }
        }
        assertContrast("choice pair label", palette.background, palette.text, 7.0)
        assertContrast("choice pair selection", palette.text, palette.containerHigh, 3.0)
        assertContrast("active tab indicator on bottom bar", palette.primary, palette.containerLow, 3.0)
        assertContrast("active tab icon on indicator", palette.background, palette.primary, 4.5)
        assertContrast("active tab label on bottom bar", palette.text, palette.containerLow, 7.0)
        assertContrast("inactive tab on bottom bar", palette.textMuted, palette.containerLow, 4.5)
    }

    @Test
    fun textIsLegible() {
        for ((name, bg) in surfaces + ("selected" to palette.selected)) {
            assertContrast("text on $name", palette.text, bg, 7.0)
            assertContrast("muted text on $name", palette.textMuted, bg, 4.5)
        }
        assertContrast("text on live screen", palette.text, palette.liveBackground, 7.0)
        assertContrast("muted text on live screen", palette.textMuted, palette.liveBackground, 4.5)
        assertContrast("on primary (button label)", palette.background, palette.primary, 7.0)
        assertContrast("inverse text", palette.card, palette.inverseSurface, 7.0)
        assertContrast("on error container", palette.onErrorContainer, palette.errorContainer, 7.0)
        assertContrast("on error", palette.onError, palette.error, 7.0)
        val base = AppTheme.DARK.palette
        for (fixed in listOf(base.inverseSurface, base.secondary)) {
            assertContrast("on fixed on ${hex(fixed)}", base.background, fixed, 7.0)
            assertContrast("on fixed variant on ${hex(fixed)}", base.card, fixed, 4.5)
        }
    }

    @Test
    fun startRowsAndFeelingSelectionAreLegible() {
        for ((accent, tile) in listOf(
            palette.primary to palette.morningTile,
            palette.enduranceAccent to palette.enduranceTile,
            palette.strengthAccent to palette.strengthTile,
        )) {
            assertContrast("start title", palette.text, tile, 7.0)
            assertContrast("start subtitle", palette.textMuted, tile, 4.5)
            assertContrast("start icon", accent, tile, 3.0)
        }
        assertContrast("feeling selection", palette.enduranceAccent, palette.ratingSelection, 4.5)
        assertContrast("visible hidden-eye control", palette.enduranceAccent, palette.background, 4.5)
    }

    @Test
    fun chartsAreReadable() {
        for ((name, bg) in surfaces + ("live" to palette.liveBackground)) {
            assertContrast("chart secondary on $name", palette.chartSecondary, bg, 3.0)
            assertContrast("chart marker on $name", palette.chartMarker, bg, 3.0)
            assertContrast("chart primary on $name", palette.text, bg, 3.0)
            assertContrast("error on $name", palette.error, bg, 4.5)
        }
        // Shaded bands (pauses, stabilisation) get edges in onSurfaceVariant; the fill is surfaceVariant.
        for (bg in listOf(palette.background, palette.card, palette.containerHighest)) assertContrast("band edge on ${hex(bg)}", palette.textMuted, bg, 3.0)
        for (line in listOf(palette.text, palette.chartSecondary, palette.chartMarker)) assertContrast("line ${hex(line)} on band", line, palette.containerHighest, 3.0)
    }

    private fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xFFFFFF)
}
