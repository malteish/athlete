package malteish.athlete.ui.chart

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/*
 * Data model and pure helpers of TimeSeriesChart. Nothing here depends on Android, so it is unit-tested on the JVM.
 * x is always a time in epoch milliseconds (UTC); how it is labelled is the job of an [XAxis].
 */

/** One value. [gapBefore] breaks the line before this point even if it is close to the previous one. */
data class ChartPoint(val x: Long, val y: Double, val gapBefore: Boolean = false)

enum class SeriesStyle {
    /** A line; long series are reduced to min and max per pixel column, so extremes stay visible. */
    LINE,

    /** Separate marks, e.g. flagged beats or one value per day. */
    POINTS,
}

/** Visual weight; the chart picks colour and shape, so series stay distinguishable without colour. */
enum class SeriesEmphasis { PRIMARY, SECONDARY, MARKER }

class ChartSeries(
    val label: String,
    /** Sorted by x. */
    val points: List<ChartPoint>,
    /** A larger spacing between neighbours is drawn as a gap, never bridged. */
    val maxGapX: Long,
    val style: SeriesStyle = SeriesStyle.LINE,
    val emphasis: SeriesEmphasis = SeriesEmphasis.PRIMARY,
    /** Whether a tap may select this series' points (markers usually duplicate a line). */
    val selectable: Boolean = true,
)

/** Shaded stretch of the x axis, e.g. paused time. */
data class ChartBand(val startX: Long, val endX: Long)

/** The nearest point of one series to a selected x, within the series' gap. */
data class SeriesHit(val seriesIndex: Int, val pointIndex: Int, val point: ChartPoint)

/** What the user picked: an x position and, per selectable series, its point there (null in a gap). */
data class ChartSelection(val x: Long, val hits: List<SeriesHit?>) {
    fun hit(seriesIndex: Int): SeriesHit? = hits.getOrNull(seriesIndex)
}

/** Ticks and labels of the time axis. */
interface XAxis {
    /** Tick positions within [from, to], at most about [maxCount]. */
    fun ticks(from: Long, to: Long, maxCount: Int): List<Long>
    fun label(x: Long, from: Long, to: Long): String
}

/**
 * Time since [originMs]: m:ss while the visible range ends within the first hour, else h:mm, or h:mm:ss when
 * zoomed in to [SECONDS_SPAN_MS] or less (ticks can then be seconds apart). Ticks at round durations.
 */
class ElapsedTimeAxis(private val originMs: Long) : XAxis {
    override fun ticks(from: Long, to: Long, maxCount: Int): List<Long> {
        val span = (to - from).coerceAtLeast(1)
        val step = ELAPSED_STEPS.firstOrNull { span / it <= maxCount } ?: ELAPSED_STEPS.last()
        val first = originMs + Math.floorDiv(from - originMs + step - 1, step) * step
        return generateSequence(first) { it + step }.takeWhile { it <= to }.toList()
    }

    override fun label(x: Long, from: Long, to: Long): String {
        val s = Math.floorDiv(x - originMs, 1000L)
        val sign = if (s < 0) "-" else ""
        val a = abs(s)
        return when {
            to - originMs < 3_600_000L -> String.format(Locale.ROOT, "%s%d:%02d", sign, a / 60, a % 60)
            to - from <= SECONDS_SPAN_MS -> String.format(Locale.ROOT, "%s%d:%02d:%02d", sign, a / 3600, (a % 3600) / 60, a % 60)
            else -> String.format(Locale.ROOT, "%s%d:%02d", sign, a / 3600, (a % 3600) / 60)
        }
    }

    companion object {
        /** Visible spans up to this long label hours with seconds. */
        const val SECONDS_SPAN_MS = 10 * 60_000L

        private
        val ELAPSED_STEPS = listOf(1, 2, 5, 10, 15, 30).map { it * 1_000L } +
            listOf(1, 2, 5, 10, 15, 30).map { it * 60_000L } +
            listOf(1, 2, 3, 6, 12, 24).map { it * 3_600_000L }
    }
}

/** Calendar days in [zone], for long-term trends: ticks at midnights, Mondays, month or year starts. */
class CalendarAxis(private val zone: ZoneId, private val locale: Locale) : XAxis {
    private enum class Step { DAY, WEEK, MONTH, QUARTER, YEAR }

    private fun step(from: Long, to: Long, maxCount: Int): Step {
        val days = (to - from) / 86_400_000.0
        return when {
            days <= maxCount -> Step.DAY
            days / 7 <= maxCount -> Step.WEEK
            days / 30.4 <= maxCount -> Step.MONTH
            days / 91.3 <= maxCount -> Step.QUARTER
            else -> Step.YEAR
        }
    }

    override fun ticks(from: Long, to: Long, maxCount: Int): List<Long> {
        val step = step(from, to, maxCount)
        val startDay = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        var d: LocalDate = when (step) {
            Step.DAY -> startDay
            Step.WEEK -> startDay.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            Step.MONTH -> startDay.withDayOfMonth(1)
            Step.QUARTER -> startDay.withDayOfMonth(1).withMonth((startDay.monthValue - 1) / 3 * 3 + 1)
            Step.YEAR -> startDay.withDayOfYear(1)
        }
        val result = mutableListOf<Long>()
        while (true) {
            val ms = d.atStartOfDay(zone).toInstant().toEpochMilli()
            if (ms > to) break
            if (ms >= from) result += ms
            d = when (step) {
                Step.DAY -> d.plusDays(1)
                Step.WEEK -> d.plusWeeks(1)
                Step.MONTH -> d.plusMonths(1)
                Step.QUARTER -> d.plusMonths(3)
                Step.YEAR -> d.plusYears(1)
            }
        }
        return result
    }

    override fun label(x: Long, from: Long, to: Long): String {
        val date = Instant.ofEpochMilli(x).atZone(zone).toLocalDate()
        val days = (to - from) / 86_400_000.0
        val pattern = when {
            days > 2 * 365 -> "yyyy"
            days > 120 -> "MMM yy"
            else -> null
        }
        return DateTimeFormatter.ofPattern(pattern ?: shortDateWithoutYear, locale).format(date)
    }

    /** The locale's short date pattern with the year field removed, for short spans. */
    private val shortDateWithoutYear: String = withoutYear(
        DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale),
    )

    companion object {
        /**
         * Removes the year from a date pattern together with the separator that joins it to the rest: the one after
         * it when the year comes first ("y-MM-dd" → "MM-dd"), else the one before it ("dd.MM.yy" → "dd.MM").
         */
        fun withoutYear(pattern: String): String {
            val leading = Regex("""^y+[^A-Za-z']*""")
            val other = Regex("""[^A-Za-z']*y+""")
            return (if (leading.containsMatchIn(pattern)) pattern.replaceFirst(leading, "") else pattern.replaceFirst(other, ""))
                .ifEmpty { pattern }
        }
    }
}

/** A visible x range, with zoom and pan kept inside a domain and not narrower than a minimum span. */
data class XRange(val start: Long, val end: Long) {
    val span: Long get() = end - start

    /** Zooms by [factor] (above 1 zooms in) around [focus], then clamps into [domain]. */
    fun zoomed(factor: Double, focus: Long, domain: XRange, minSpan: Long): XRange {
        val newSpan = (span / factor).toLong().coerceIn(minOf(minSpan, domain.span), domain.span)
        val ratio = if (span == 0L) 0.5 else (focus - start).toDouble() / span
        val newStart = focus - (newSpan * ratio).toLong()
        return XRange(newStart, newStart + newSpan).clampedTo(domain)
    }

    fun panned(dx: Long, domain: XRange): XRange = XRange(start + dx, end + dx).clampedTo(domain)

    fun clampedTo(domain: XRange): XRange {
        val s = span.coerceAtMost(domain.span)
        val st = start.coerceIn(domain.start, domain.end - s)
        return XRange(st, st + s)
    }
}

/** One pixel column of a reduced line. */
data class Column(val x: Long, val min: Double, val max: Double, val firstIndex: Int)

/** Index range of [points] to draw for [from, to]: the visible ones plus one neighbour on each side. */
fun visibleIndices(points: List<ChartPoint>, from: Long, to: Long): IntRange {
    if (points.isEmpty()) return IntRange.EMPTY
    val first = lowerBound(points, from)
    val last = lowerBound(points, to + 1) - 1
    return (first - 1).coerceAtLeast(0)..(last + 1).coerceAtMost(points.lastIndex)
}

/** First index whose x is ≥ [x]. */
fun lowerBound(points: List<ChartPoint>, x: Long): Int {
    var lo = 0
    var hi = points.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (points[mid].x < x) lo = mid + 1 else hi = mid
    }
    return lo
}

/** Index of the point nearest to [x], or -1 if empty. Ties go to the earlier point. */
fun nearestIndex(points: List<ChartPoint>, x: Long): Int {
    if (points.isEmpty()) return -1
    val i = lowerBound(points, x)
    if (i == 0) return 0
    if (i == points.size) return points.lastIndex
    return if (x - points[i - 1].x <= points[i].x - x) i - 1 else i
}

/**
 * Nearest point of each selectable series to [x], or null where that series has a gap at [x]. A point counts if
 * it lies within half the series' gap or within [tolerance] (about a finger's width on screen).
 */
fun select(series: List<ChartSeries>, x: Long, tolerance: Long = 0): ChartSelection = ChartSelection(
    x,
    series.mapIndexed { si, s ->
        if (!s.selectable) return@mapIndexed null
        val i = nearestIndex(s.points, x)
        if (i < 0 || abs(s.points[i].x - x) > maxOf(s.maxGapX / 2, tolerance)) null else SeriesHit(si, i, s.points[i])
    },
)

/**
 * Reduces the points in [indices] to at most one column per pixel of a plot [columns] wide showing [from, to]:
 * each column keeps min and max, so extremes survive (spec 3.8). Returns runs; a run ends where two neighbours
 * are more than [maxGapX] apart or a point has [ChartPoint.gapBefore].
 */
fun reduceToColumns(points: List<ChartPoint>, indices: IntRange, from: Long, to: Long, columns: Int, maxGapX: Long): List<List<Column>> {
    if (indices.isEmpty() || columns <= 0) return emptyList()
    val span = (to - from).coerceAtLeast(1).toDouble()
    val runs = mutableListOf<MutableList<Column>>()
    // The open column is accumulated in locals and stored once it is complete, so merging a point allocates
    // nothing; this runs for every point on every frame while panning or pinching.
    var run: MutableList<Column>? = null
    var colX = 0L
    var colMin = 0.0
    var colMax = 0.0
    var colFirst = -1
    var lastCol = Long.MIN_VALUE
    var previousX = 0L
    for (i in indices) {
        val p = points[i]
        val col = floor((p.x - from) / span * columns).toLong()
        val newRun = run == null || p.gapBefore || p.x - previousX > maxGapX
        if (newRun || col != lastCol) {
            if (colFirst >= 0) run!! += Column(colX, colMin, colMax, colFirst)
            if (newRun) run = mutableListOf<Column>().also { runs += it }
            colX = p.x
            colMin = p.y
            colMax = p.y
            colFirst = i
            lastCol = col
        } else {
            if (p.y < colMin) colMin = p.y
            if (p.y > colMax) colMax = p.y
        }
        previousX = p.x
    }
    if (colFirst >= 0) run!! += Column(colX, colMin, colMax, colFirst)
    return runs
}

/**
 * x of the marker point nearest to a tap at ([tapX], [tapY]) on screen, within [radiusPx]; null if none. Markers are
 * [SeriesStyle.POINTS] series with [SeriesEmphasis.MARKER] (e.g. corrected beats). They are not selectable
 * themselves, but they mark a point of a selectable series at the same x: a tap on the mark selects that point,
 * not a neighbour that is nearer in time only. [toX] and [toY] map values to screen pixels.
 */
fun nearestMarkerX(
    series: List<ChartSeries>,
    tapX: Float,
    tapY: Float,
    radiusPx: Float,
    xSpan: LongRange,
    toX: (Long) -> Float,
    toY: (Double) -> Float,
): Long? {
    var best: Long? = null
    var bestD2 = radiusPx * radiusPx
    for (s in series) {
        if (s.style != SeriesStyle.POINTS || s.emphasis != SeriesEmphasis.MARKER) continue
        var i = lowerBound(s.points, xSpan.first)
        while (i < s.points.size && s.points[i].x <= xSpan.last) {
            val p = s.points[i]
            val dx = toX(p.x) - tapX
            val dy = toY(p.y) - tapY
            val d2 = dx * dx + dy * dy
            if (d2 <= bestD2) {
                bestD2 = d2
                best = p.x
            }
            i++
        }
    }
    return best
}

/** A rounded y range with ticks at a 1-2-5 step. */
data class YScale(val min: Double, val max: Double, val step: Double) {
    val ticks: List<Double>
        get() = generateSequence(min) { it + step }.takeWhile { it <= max + step * 1e-6 }.toList()
}

fun niceStep(span: Double, maxTicks: Int): Double {
    val raw = (if (span <= 0) 1.0 else span) / maxTicks.coerceAtLeast(1)
    val magnitude = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * magnitude >= raw } * magnitude
    return step
}

fun yScale(lo: Double, hi: Double, maxTicks: Int = 5): YScale {
    val pad = if (hi - lo < 1e-9) maxOf(abs(hi) * 0.05, 1.0) else 0.0
    val step = niceStep(hi - lo + 2 * pad, maxTicks)
    return YScale(floor((lo - pad) / step) * step, ceil((hi + pad) / step) * step, step)
}
