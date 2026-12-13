package malteish.athlete.ui.morning

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import malteish.athlete.data.MorningListRow
import malteish.athlete.hrv.LiveQuality
import malteish.athlete.hrv.RrNotification
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.BlindOutcome
import malteish.athlete.morning.BlindReason
import malteish.athlete.morning.MorningLive
import malteish.athlete.morning.MorningPhase
import malteish.athlete.morning.hidesValues
import malteish.athlete.morning.withoutValues
import malteish.athlete.plan.TableCsv
import malteish.athlete.ui.training.restingOffer
import org.junit.Test

/**
 * Blind mode must not leak a figure anywhere. Every gated site gets its data from the stripped forms tested here
 * (the view models hand out nothing else while values are hidden), so recognisable sentinel values put in must
 * not come out – not in a value, not in a chart series and its description, not in a table row, not in an offer.
 * Synthetic data only.
 */
class BlindLeakTest {
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val today: LocalDate = LocalDate.of(2027, 3, 30)

    /** Sentinels: resting HR 77.7 bpm, RMSSD 88.8 ms, ln RMSSD 4.444, artefacts 6.66 % (live: HR 177, RR 888/777). */
    private val sentinels = listOf("77.7", "77,7", "88.8", "88,8", "4.444", "4,444", "4.44", "6.66", "6,66", "heartRate=177", "received=777")

    private fun assertNoSentinel(text: String, where: String) {
        for (s in sentinels) assertFalse(text.contains(s), "$where shows sentinel $s: $text")
    }

    private fun rows(): List<MorningListRow> = (0L until 40L).map { i ->
        val d = today.minusDays(39 - i)
        MorningListRow(
            id = "m$i",
            protocolVersion = 1,
            posture = "LYING",
            state = "COMPLETE",
            startUtcMs = d.atTime(6, 30).atZone(zone).toInstant().toEpochMilli(),
            timeZone = zone.id,
            localDate = d.toString(),
            validity = "VALID",
            restingHrValid = true,
            restingHrBpm = 77.7,
            rmssdMs = 88.8,
            lnRmssd = 4.444,
            artifactPercent = 6.66,
            note = "fine",
            blind = true,
            blindNote = "fine",
            blindNoteUtcMs = 1,
        )
    }

    private val hidden = listOf(BlindMode.Loading, BlindMode.Unreadable, BlindMode.On("p"))

    @Test
    fun everyModeButOffHidesValues() {
        assertTrue(BlindMode.Loading.hidesValues, "cold start: the setting is not loaded yet")
        assertTrue(BlindMode.Unreadable.hidesValues, "a stored value the app does not know")
        assertTrue(BlindMode.On("p").hidesValues)
        assertFalse(BlindMode.Off.hidesValues)
    }

    @Test
    fun tableRowsAndTodayCardCarryNoFigure() {
        for (r in rows().map { it.withoutValues() }) {
            assertNoSentinel(r.toString(), "morning list row")
            assertNull(r.restingHrBpm)
            assertNull(r.rmssdMs)
            assertNull(r.lnRmssd)
            assertNull(r.artifactPercent)
            // What blind mode may still say: valid or not, and the note.
            assertEquals("VALID", r.validity)
            assertEquals("fine", r.blindNote)
        }
    }

    @Test
    fun trendChartAndBaselineHaveNothingToDrawFromStrippedRows() {
        val stripped = rows().map { it.withoutValues() }
        for (metric in TrendMetric.entries) {
            val t = buildTrend(stripped, metric, zone, today)
            // The chart series, its description (counts only) and the tooltips are built from these.
            assertTrue(t.values.isEmpty(), "$metric values")
            assertTrue(t.baseline.isEmpty(), "$metric baseline")
            assertTrue(t.recentMean.isEmpty() && t.lower.isEmpty() && t.upper.isEmpty(), "$metric range")
            for (r in stripped) assertNull(r.value(metric))
        }
    }

    @Test
    fun comparisonTableFromStrippedRowsHasNoFigure() {
        val csv = TableCsv.write(BlindComparison.table(rows().map { it.withoutValues() }, today, zone))
        assertNoSentinel(csv, "comparison table")
        // Control: with values shown the sentinels are there, so the check above can fail.
        val shown = TableCsv.write(BlindComparison.table(rows(), today, zone))
        assertTrue(shown.contains("77.7") || shown.contains(",78,"))
        assertTrue(shown.contains("88.8"))
    }

    @Test
    fun liveScreenGetsNeitherHeartRateNorIntervalsNorQuality() {
        val live = MorningLive(
            measurementId = "m",
            phase = MorningPhase.STABILISING,
            startUtcMs = 1_000,
            windowStartUtcMs = 61_000,
            windowEndUtcMs = 181_000,
            heartRate = 177,
            heartRateUtcMs = 2_000,
            contact = true,
            notifications = listOf(RrNotification(2_000, intArrayOf(888, 777))),
            quality = LiveQuality(received = 777, analysed = 100, corrected = 50, noContact = 0),
        )
        val blind = live.withoutValues()
        assertNull(blind.heartRate)
        assertTrue(blind.notifications.isEmpty(), "no RR tachogram")
        assertNull(blind.quality)
        assertNoSentinel(blind.toString(), "live state")
        // What stays: phase, times and strap feedback.
        assertEquals(MorningPhase.STABILISING, blind.phase)
        assertEquals(61_000, blind.windowStartUtcMs)
        assertEquals(true, blind.contact)
        assertEquals(2_000L, blind.heartRateUtcMs)
        assertTrue(blind.checkStrap, "50 % corrected: the strap should be checked")
        assertFalse(live.copy(quality = LiveQuality(100, 100, 1, 0)).withoutValues().checkStrap)
    }

    @Test
    fun zoneEditorOffersNoMorningRestingHeartRate() {
        val rows = rows()
        for (m in hidden) assertNull(restingOffer(rows, m, today), "offer while $m")
        val shown = assertNotNull(restingOffer(rows, BlindMode.Off, today))
        assertEquals(78, shown.bpm)
    }

    @Test
    fun resultCheckSaysValidityWithoutFigures() {
        assertEquals(BlindOutcome(true, null), BlindOutcome.of("VALID", 0))
        assertEquals(BlindReason.POOR_CONTACT, BlindOutcome.of("TOO_MANY_ARTIFACTS", 3).reason)
        assertEquals(BlindReason.SIGNAL_DISTURBED, BlindOutcome.of("TOO_MANY_ARTIFACTS", 0).reason)
        assertEquals(BlindReason.SIGNAL_DISTURBED, BlindOutcome.of("TOO_MANY_ARTIFACTS", null).reason)
        assertEquals(BlindReason.POOR_CONTACT, BlindOutcome.of("TOO_SHORT", 1).reason)
        assertEquals(BlindReason.TOO_SHORT, BlindOutcome.of("TOO_SHORT", 0).reason)
        assertEquals(BlindReason.INTERRUPTED, BlindOutcome.of("INTERRUPTED", 0).reason)
        assertEquals(BlindReason.NO_BEATS, BlindOutcome.of("NO_RR", 0).reason)
        assertEquals(BlindReason.PENDING, BlindOutcome.of(null, 0).reason)
        for (v in listOf("VALID", "TOO_MANY_ARTIFACTS", "TOO_SHORT", "INTERRUPTED", "NO_RR", null)) {
            assertFalse(BlindOutcome.of(v, 777).toString().any { it.isDigit() }, "outcome carries no number")
        }
    }
}
