package malteish.athlete.plan

import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

/** The worked example of docs/methods/pause-shift.md on the synthetic plan winter-a. */
class PauseShiftTest {
    private val week2 = LocalDate.parse("2027-01-11")
    private fun d(s: String) = LocalDate.parse(s)

    /** Sick Monday to Wednesday of week 2, travelling on Saturday. */
    private val paused = setOf(d("2027-01-11"), d("2027-01-12"), d("2027-01-13"), d("2027-01-16"))

    @Test
    fun workedExample() {
        val app = Installation()
        app.importFixture()

        val before = app.tracker.weeklyBalance(PLAN_ID, week2, paused.map { it.toString() }.toSet())
        assertEquals(
            listOf("strength-a2" to BalanceStatus.PAUSED, "run-b" to BalanceStatus.PAUSED, "strength-b2" to BalanceStatus.OPEN, "trail-test" to BalanceStatus.PAUSED),
            before.entries.map { it.sessionKey to it.status },
        )
        assertEquals("0 of 1 planned sessions, 3 paused", before.summary)

        val lines = app.tracker.pauseShift(PLAN_ID, paused)
        assertEquals(
            listOf(
                ShiftLine("strength-a2", lines[0].title, d("2027-01-11"), null, StayReason.NO_FREE_DAY_IN_WINDOW),
                ShiftLine("run-b", lines[1].title, d("2027-01-12"), d("2027-01-14"), null),
                ShiftLine("trail-test", lines[2].title, d("2027-01-16"), null, StayReason.FIXED),
            ),
            lines,
        )

        // Nothing changed so far; applying gives one local revision that moves run-b inside its window.
        val revisions = app.revisionCount
        app.applied(app.exchange.editLocally(PLAN_ID, PauseShift.operations(app.head.state, lines)!!.toString()))
        assertEquals(revisions + 1, app.revisionCount)
        assertEquals("2027-01-14", app.session("run-b").localDate)
        assertEquals(DateWindow("2027-01-11", "2027-01-15"), app.session("run-b").window)
        assertEquals("2027-01-16", app.session("trail-test").localDate)

        val after = app.tracker.weeklyBalance(PLAN_ID, week2, paused.map { it.toString() }.toSet())
        assertEquals("0 of 2 planned sessions, 2 paused", after.summary)
        // A second proposal has nothing left to move.
        assertNull(PauseShift.operations(app.head.state, app.tracker.pauseShift(PLAN_ID, paused)))
    }

    @Test
    fun sessionsWithoutWindowAndCompletedSessionsStay() {
        val app = Installation()
        app.importFixture()
        app.complete("run-a")
        val lines = app.tracker.pauseShift(PLAN_ID, setOf(d("2027-01-05"), d("2027-01-07")))
        // run-a is completed and is not proposed; strength-b1 has no window.
        assertEquals(listOf("strength-b1" to StayReason.NO_WINDOW), lines.map { it.sessionKey to it.stay })
        assertEquals(emptyList(), app.tracker.pauseShift(PLAN_ID, emptySet()))
    }

    @Test
    fun aPastPausedSessionMovesToTodayOrLaterInsideItsWindow() {
        val app = Installation()
        app.importFixture()
        val sick = setOf(d("2027-01-12"))
        // Seen on Thursday 14th: run-b (12th, window to the 15th) moves to the 14th, not to the past 13th.
        assertEquals(d("2027-01-14"), app.tracker.pauseShift(PLAN_ID, sick, notBefore = d("2027-01-14")).single { it.sessionKey == "run-b" }.to)
        // Seen on Saturday 16th the window is over.
        assertEquals(StayReason.NO_FREE_DAY_IN_WINDOW, app.tracker.pauseShift(PLAN_ID, sick, notBefore = d("2027-01-16")).single { it.sessionKey == "run-b" }.stay)
    }

    @Test
    fun todayUsesThePlansTimeZoneNearMidnight() {
        val app = Installation()
        app.importFixture() // Europe/Berlin: already 14 January at this instant.
        val lines = app.tracker.pauseShiftAt(PLAN_ID, setOf(d("2027-01-12")), Instant.parse("2027-01-13T23:30:00Z"))
        assertEquals(d("2027-01-14"), lines.single { it.sessionKey == "run-b" }.to)
    }

    @Test
    fun applyPreservesSessionIdentityAndParticipatesInThreeWayImport() {
        val app = Installation()
        val base = app.importFixture()
        val original = checkNotNull(app.tracker.pin(PLAN_ID, "run-b"))
        val proposal = app.tracker.pauseShift(PLAN_ID, paused)
        app.edit(checkNotNull(PauseShift.operations(app.head.state, proposal)).toString())
        val moved = checkNotNull(app.tracker.pin(PLAN_ID, "run-b"))
        assertEquals(original.sessionInternalId, moved.sessionInternalId)
        assertEquals("2027-01-12", original.localDate)
        assertEquals("2027-01-14", moved.localDate)

        val incoming = app.preview(app.patchOn(base, PATCH_STALE_BASE))
        val change = incoming.change("session/run-b#localDate")
        assertEquals(ChangeClass.CONFLICT, change.cls)
        assertEquals(listOf(text("2027-01-12"), text("2027-01-14"), text("2027-01-15")), listOf(change.base, change.local, change.incoming))
        app.applied(app.exchange.apply(incoming, mapOf(change.id to Choice.LOCAL)))
        app.tracker.complete(original)
        val done = app.tracker.weeklyBalance(PLAN_ID, week2, paused.map { it.toString() }.toSet())
            .entries.single { it.sessionKey == "run-b" }
        assertEquals(BalanceStatus.COMPLETED, done.status)
        assertEquals("2027-01-12", done.target.localDate)
        assertEquals("2027-01-14", done.current?.localDate)
    }
}
