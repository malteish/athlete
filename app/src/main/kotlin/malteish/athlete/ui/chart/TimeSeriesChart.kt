package malteish.athlete.ui.chart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import malteish.athlete.R
import malteish.athlete.ui.AthletePalette
import malteish.athlete.ui.tabular

/**
 * The visible part of the time axis. Hoisted, so several charts can share it and zoom and pan together
 * ("Reihen teilen sich die Zeitachse", spec 3.8).
 */
@Stable
class ChartViewport(domain: XRange, private val minSpan: Long) {
    var domain by mutableStateOf(domain)
        private set
    var visible by mutableStateOf(domain)
        private set

    val isZoomed: Boolean get() = visible.span < domain.span

    /** New data: an unzoomed view follows the domain (a live session grows), a zoomed one stays where it is. */
    fun updateDomain(newDomain: XRange) {
        val follow = !isZoomed
        domain = newDomain
        visible = if (follow) newDomain else visible.clampedTo(newDomain)
    }

    fun zoom(factor: Double, focus: Long = visible.start + visible.span / 2) {
        visible = visible.zoomed(factor, focus, domain, minSpan)
    }

    fun pan(dx: Long) {
        visible = visible.panned(dx, domain)
    }

    fun reset() {
        visible = domain
    }

    /** Pans just enough for [x] to be visible. */
    fun show(x: Long) {
        if (x < visible.start) pan(x - visible.start - visible.span / 10)
        if (x > visible.end) pan(x - visible.end + visible.span / 10)
    }
}

/** A viewport over [start, end]; when the range changes (new data), see [ChartViewport.updateDomain]. */
@Composable
fun rememberChartViewport(start: Long, end: Long, minSpan: Long): ChartViewport {
    val domain = XRange(start, maxOf(end, start + 1))
    val viewport = remember { ChartViewport(domain, minSpan) }
    LaunchedEffect(domain) { viewport.updateDomain(domain) }
    return viewport
}

private object ChartColors {
    val secondary = Color(AthletePalette.CHART_SECONDARY)
    val marker = Color(AthletePalette.CHART_MARKER)
}

/**
 * A time-series chart drawn on a Canvas (spec 3.8). Several [series] share one y axis in [yUnit] and the time
 * axis, labelled by [xAxis]. Lines are reduced per pixel column at the visible range, so zooming in reveals
 * detail; gaps are never bridged; [bands] (e.g. paused time) are shaded.
 *
 * Gestures: pinch to zoom, drag sideways to pan when zoomed, double-tap to show everything, tap or long-press to
 * select the nearest value. The selection's text comes from [tooltip], so callers add source and quality.
 * Buttons below the chart do the same without gestures, and screen readers get the same as custom actions.
 */
@Composable
fun TimeSeriesChart(
    series: List<ChartSeries>,
    viewport: ChartViewport,
    xAxis: XAxis,
    yUnit: String,
    description: String,
    tooltip: (ChartSelection) -> List<String>,
    modifier: Modifier = Modifier,
    bands: List<ChartBand> = emptyList(),
    height: Dp = 200.dp,
    /** Vertical dashed lines at these x positions, e.g. where a protocol changed. */
    markers: List<Long> = emptyList(),
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val shade = MaterialTheme.colorScheme.surfaceVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = muted)
    var selection by remember { mutableStateOf<ChartSelection?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The y scale of the last frame, so a tap can be matched against drawn marks; not state, nothing redraws on it.
    val drawnScale = remember { arrayOfNulls<YScale>(1) }
    val currentSeries by rememberUpdatedState(series)
    // Keep a selection on the same value when the data refreshes (live sessions refresh every few seconds):
    // anchor at the selected point, not at the tapped x, which may only have matched with the finger tolerance.
    LaunchedEffect(series) {
        selection = selection?.let { s -> select(series, s.hits.firstNotNullOfOrNull { it }?.point?.x ?: s.x) }
    }

    val layout = with(density) { PlotLayout(left = 44.dp.toPx(), top = 26.dp.toPx(), right = 8.dp.toPx(), bottom = 20.dp.toPx()) }
    fun xAt(px: Float): Long {
        val v = viewport.visible
        val w = (size.width - layout.left - layout.right).coerceAtLeast(1f)
        return v.start + ((px - layout.left) / w * v.span).toLong()
    }
    fun tolerance(): Long {
        val w = (size.width - layout.left - layout.right).coerceAtLeast(1f)
        return (with(density) { 24.dp.toPx() } / w * viewport.visible.span).toLong()
    }
    /** Selects at a tap; a tap on a marker (e.g. a correction ring) selects the point it marks. */
    fun tapAt(at: Offset) {
        val scale = drawnScale[0]
        val v = viewport.visible
        val w = (size.width - layout.left - layout.right).coerceAtLeast(1f)
        val bottom = size.height - layout.bottom
        val radius = with(density) { 16.dp.toPx() }
        val marker = scale?.let {
            val slack = tolerance()
            nearestMarkerX(
                currentSeries, at.x, at.y, radius, (v.start - slack)..(v.end + slack),
                toX = { t -> layout.left + (t - v.start).toFloat() / v.span.coerceAtLeast(1) * w },
                toY = { y -> (bottom - (y - it.min) / (it.max - it.min) * (bottom - layout.top)).toFloat() },
            )
        }
        selection = if (marker != null) select(currentSeries, marker) else select(currentSeries, xAt(at.x), tolerance())
    }
    fun step(delta: Int) {
        val s = selection ?: return
        val hit = s.hits.firstOrNull { it != null } ?: return
        val points = series[hit.seriesIndex].points
        val i = (hit.pointIndex + delta).coerceIn(0, points.lastIndex)
        val x = points[i].x
        selection = select(series, x)
        viewport.show(x)
    }

    val zoomIn = stringResource(R.string.chart_zoom_in)
    val zoomOut = stringResource(R.string.chart_zoom_out)
    val showAll = stringResource(R.string.chart_show_all)
    val next = stringResource(R.string.chart_next)
    val previous = stringResource(R.string.chart_previous)
    val selectMiddle = stringResource(R.string.chart_select_middle)
    val selectedText = selection?.let(tooltip).orEmpty()

    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .onSizeChanged { size = it }
                .semantics {
                    contentDescription = description
                    customActions = listOf(
                        CustomAccessibilityAction(selectMiddle) {
                            selection = select(currentSeries, viewport.visible.start + viewport.visible.span / 2, Long.MAX_VALUE / 4)
                            true
                        },
                        CustomAccessibilityAction(next) { step(1); true },
                        CustomAccessibilityAction(previous) { step(-1); true },
                        CustomAccessibilityAction(zoomIn) { viewport.zoom(2.0, selection?.x ?: (viewport.visible.start + viewport.visible.span / 2)); true },
                        CustomAccessibilityAction(zoomOut) { viewport.zoom(0.5); true },
                        CustomAccessibilityAction(showAll) { viewport.reset(); true },
                    )
                }
                .pointerInput(viewport) {
                    detectTapGestures(
                        onDoubleTap = { viewport.reset() },
                        onTap = { tapAt(it) },
                        onLongPress = { tapAt(it) },
                    )
                }
                .pointerInput(viewport) {
                    // Pinch zooms; a sideways drag pans when zoomed. Vertical drags are left to the page scroll.
                    // A sideways drag is consumed even when there is nothing to pan, so it does not end as a tap.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var panning = false
                        var dragX = 0f
                        var dragY = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) break
                            if (event.changes.any { it.isConsumed }) break
                            val w = (size.width - layout.left - layout.right).coerceAtLeast(1f)
                            val pressed = event.changes.count { it.pressed }
                            if (pressed >= 2) {
                                val zoom = event.calculateZoom()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val pan = event.calculatePan()
                                if (zoom != 1f) viewport.zoom(zoom.toDouble(), xAt(centroid.x))
                                viewport.pan((-pan.x / w * viewport.visible.span).toLong())
                                event.changes.forEach { it.consume() }
                            } else {
                                val pan = event.calculatePan()
                                dragX += pan.x
                                dragY += pan.y
                                if (!panning && abs(dragX) > viewConfiguration.touchSlop && abs(dragX) > abs(dragY)) panning = true
                                if (panning) {
                                    if (viewport.isZoomed) viewport.pan((-pan.x / w * viewport.visible.span).toLong())
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                },
        ) {
            Canvas(Modifier.fillMaxWidth().height(height)) {
                drawnScale[0] = drawChart(series, bands, viewport.visible, xAxis, yUnit, selection, layout, measurer, labelStyle, onSurface, muted, shade, markers)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                xAxis.label(viewport.visible.start, viewport.visible.start, viewport.visible.end) + "–" +
                    xAxis.label(viewport.visible.end, viewport.visible.start, viewport.visible.end),
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = muted,
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
            TextButton(onClick = { viewport.zoom(0.5) }, enabled = viewport.isZoomed) {
                Text("−", modifier = Modifier.semantics { contentDescription = zoomOut })
            }
            TextButton(onClick = { viewport.zoom(2.0, selection?.x ?: (viewport.visible.start + viewport.visible.span / 2)) }) {
                Text("+", modifier = Modifier.semantics { contentDescription = zoomIn })
            }
            TextButton(onClick = { viewport.reset() }, enabled = viewport.isZoomed) { Text(showAll) }
        }
        // The selected value below the plot, so it never hides the line it describes.
        if (selectedText.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    selectedText.forEachIndexed { i, line ->
                        Text(
                            line,
                            style = if (i == 0) MaterialTheme.typography.bodyMedium.tabular() else MaterialTheme.typography.bodySmall,
                            color = if (i == 0) onSurface else muted,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { step(-1) }) { Text("◀", modifier = Modifier.semantics { contentDescription = previous }) }
                        TextButton(onClick = { step(1) }) { Text("▶", modifier = Modifier.semantics { contentDescription = next }) }
                        TextButton(onClick = { selection = null }) { Text(stringResource(R.string.chart_close)) }
                    }
                }
            }
        }
    }
}

private class PlotLayout(val left: Float, val top: Float, val right: Float, val bottom: Float)

private fun DrawScope.drawChart(
    series: List<ChartSeries>,
    bands: List<ChartBand>,
    visible: XRange,
    xAxis: XAxis,
    yUnit: String,
    selection: ChartSelection?,
    layout: PlotLayout,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    onSurface: Color,
    muted: Color,
    shade: Color,
    markers: List<Long> = emptyList(),
): YScale {
    val left = layout.left
    val top = layout.top
    val right = size.width - layout.right
    val bottom = size.height - layout.bottom
    val w = (right - left).coerceAtLeast(1f)
    val columns = w.toInt().coerceAtLeast(1)
    val from = visible.start
    val to = visible.end
    val span = visible.span.coerceAtLeast(1).toFloat()
    fun x(t: Long) = left + (t - from) / span * w

    val reduced = series.map { s ->
        val idx = visibleIndices(s.points, from, to)
        reduceToColumns(s.points, idx, from, to, columns, s.maxGapX)
    }
    val visibleCols = reduced.flatten().flatten().filter { it.x in from..to }
    val all = visibleCols.ifEmpty { reduced.flatten().flatten() }
    val scale = if (all.isEmpty()) yScale(0.0, 1.0) else yScale(all.minOf { it.min }, all.maxOf { it.max })
    fun y(v: Double) = (bottom - (v - scale.min) / (scale.max - scale.min) * (bottom - top)).toFloat()

    clipRect(left, 0f, right, bottom) {
        for (b in bands) {
            if (b.endX < from || b.startX > to) continue
            val x0 = x(b.startX).coerceAtLeast(left)
            val x1 = x(b.endX).coerceAtMost(right)
            drawRect(shade, Offset(x0, top), Size(x1 - x0, bottom - top))
            // The fill alone is faint; solid edges in the muted text colour make the band readable (>= 3:1).
            // The top edge spans the visible part, so a view zoomed entirely inside a band still shows it.
            val edge = 1.dp.toPx()
            drawLine(muted, Offset(x0, top + edge / 2), Offset(x1, top + edge / 2), edge)
            if (b.startX >= from) drawLine(muted, Offset(x0, top), Offset(x0, bottom), edge)
            if (b.endX <= to) drawLine(muted, Offset(x1, top), Offset(x1, bottom), edge)
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        for (m in markers) {
            if (m in from..to) drawLine(ChartColors.marker, Offset(x(m), top), Offset(x(m), bottom), 1.5.dp.toPx(), pathEffect = dash)
        }
    }
    // Y grid and labels; the unit above the axis.
    for (v in scale.ticks) {
        val yy = y(v)
        drawLine(muted.copy(alpha = 0.3f), Offset(left, yy), Offset(right, yy), 1f)
        val text = if (scale.step >= 1) v.toLong().toString() else String.format(java.util.Locale.ROOT, "%.2f", v)
        val m = measurer.measure(text, labelStyle)
        drawText(m, topLeft = Offset(left - m.size.width - 4.dp.toPx(), yy - m.size.height / 2f))
    }
    drawText(measurer, yUnit, Offset(0f, 0f), labelStyle)
    // X ticks and labels, skipping any that would overlap.
    val maxTicks = (w / 72.dp.toPx()).toInt().coerceAtLeast(2)
    var lastEnd = Float.NEGATIVE_INFINITY
    for (t in xAxis.ticks(from, to, maxTicks)) {
        val xx = x(t)
        drawLine(muted.copy(alpha = 0.3f), Offset(xx, top), Offset(xx, bottom), 1f)
        val m = measurer.measure(xAxis.label(t, from, to), labelStyle)
        val lx = (xx - m.size.width / 2f).coerceIn(left, size.width - m.size.width)
        if (lx > lastEnd + 4.dp.toPx()) {
            drawText(m, topLeft = Offset(lx, bottom + 2.dp.toPx()))
            lastEnd = lx + m.size.width
        }
    }
    drawLine(muted, Offset(left, bottom), Offset(right, bottom), 1f)

    clipRect(left, 0f, right, bottom + 1f) {
        series.forEachIndexed { si, s ->
            val color = when (s.emphasis) {
                SeriesEmphasis.PRIMARY -> onSurface
                SeriesEmphasis.SECONDARY -> ChartColors.secondary
                SeriesEmphasis.MARKER -> ChartColors.marker
            }
            for (run in reduced[si]) {
                when (s.style) {
                    SeriesStyle.LINE -> {
                        if (run.size == 1) {
                            drawCircle(color, 2.dp.toPx(), Offset(x(run[0].x), y(run[0].max)))
                        } else {
                            val path = Path()
                            run.forEachIndexed { i, c ->
                                if (i == 0) path.moveTo(x(c.x), y(c.max)) else path.lineTo(x(c.x), y(c.max))
                                if (c.min != c.max) path.lineTo(x(c.x), y(c.min))
                            }
                            drawPath(path, color, style = Stroke(width = 1.5.dp.toPx()))
                        }
                    }
                    SeriesStyle.POINTS -> for (c in run) {
                        val centre = Offset(x(c.x), y(c.max))
                        if (s.emphasis == SeriesEmphasis.MARKER) {
                            drawCircle(color, 3.5.dp.toPx(), centre, style = Stroke(1.5.dp.toPx()))
                            if (c.min != c.max) drawCircle(color, 3.5.dp.toPx(), Offset(centre.x, y(c.min)), style = Stroke(1.5.dp.toPx()))
                        } else {
                            drawCircle(color, 2.5.dp.toPx(), centre)
                            if (c.min != c.max) drawCircle(color, 2.5.dp.toPx(), Offset(centre.x, y(c.min)))
                        }
                    }
                }
            }
        }
        selection?.let { sel ->
            if (sel.x in from..to) {
                drawLine(muted, Offset(x(sel.x), top), Offset(x(sel.x), bottom), 1.dp.toPx())
            }
            sel.hits.filterNotNull().forEach { h ->
                drawCircle(onSurface, 4.dp.toPx(), Offset(x(h.point.x), y(h.point.y)), style = Stroke(2.dp.toPx()))
            }
        }
    }
    return scale
}
