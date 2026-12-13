package malteish.athlete.recording

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.LocationFixEntity
import malteish.athlete.data.STALE_SUMMARIES_SQL
import malteish.athlete.data.SessionCorrectionEntity
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.StoredCorrection
import org.junit.Test

/**
 * A database upgraded from summary algorithm 1 (distance filter v1): which finished sessions are refreshed, and what
 * their stored distance becomes with untouched, manually entered, corrected and correction-revoked distances.
 */
class SummaryRefreshTest {
    private val mPerDeg = Math.PI / 180 * 6_371_008.8
    private val start = 1_765_000_000_000L

    private fun session(id: String, state: SessionState = SessionState.FINISHED, manual: Boolean = false) = SessionEntity(
        id = id, sport = Sport.RUNNING.name, outdoor = !manual, state = state.name, startUtcMs = start,
        endUtcMs = start + 51_000, timeZone = "Europe/Berlin", localDate = "2025-12-06", lastSeq = 0,
        lastPersistedUtcMs = start + 51_000, sensorId = null, sensorName = null, manual = manual,
    )

    private fun events(id: String) = listOf(
        SessionEventEntity(id, 1, EventType.START.name, start, -1, null),
        SessionEventEntity(id, 2, EventType.STOP.name, start + 51_000, -1, null),
    )

    /** The tunnel of TrackTest: 30 m, a 31 s gap with 200 m, then 27 m. */
    private fun tunnel(id: String): List<LocationFixEntity> {
        val seconds = (0..10).map { it to it * 3.0 } + (41..50).map { it to 230.0 + (it - 41) * 3.0 }
        return seconds.mapIndexed { i, (t, north) ->
            val utc = start + t * 1000L
            LocationFixEntity(id, i + 1L, utc, -1, utc, 48.0 + north / mPerDeg, 11.0, null, null, 5f, null, null, null, null, "gps")
        }
    }

    private fun correction(id: String, value: String, seq: Long, revoked: Boolean = false) = StoredCorrection(
        SessionCorrectionEntity("c$seq", id, CorrectionField.DISTANCE_M.name, value, start + seq, if (revoked) start + 100 + seq else null),
        seq,
    )

    @Test
    fun staleFinishedSummariesAreRecomputedRespectingCorrections() = withConnection { db ->
        createFromSchema(db, AppDatabase.VERSION)
        val v1Gps = 54.0 // what filter v1 stored for the tunnel
        insertSession(db, "gps", SessionState.FINISHED, summaryVersion = 1, distance = v1Gps)
        insertSession(db, "manual", SessionState.FINISHED, summaryVersion = 1, distance = 5000.0, manual = true)
        insertSession(db, "corrected", SessionState.FINISHED, summaryVersion = 1, distance = 1000.0)
        insertSession(db, "revoked", SessionState.FINISHED, summaryVersion = 1, distance = v1Gps)
        insertSession(db, "current", SessionState.FINISHED, summaryVersion = SessionSummaries.ALGORITHM_VERSION, distance = 1.0)
        insertSession(db, "missing", SessionState.FINISHED, summaryVersion = null, distance = null)
        insertSession(db, "recording", SessionState.RECORDING, summaryVersion = 1, distance = 1.0)
        insertSession(db, "interrupted", SessionState.INTERRUPTED, summaryVersion = 1, distance = 1.0)

        val stale = db.prepare(STALE_SUMMARIES_SQL).use { st ->
            st.bindText(1, SessionState.FINISHED.name)
            st.bindLong(2, SessionSummaries.ALGORITHM_VERSION.toLong())
            buildList { while (st.step()) add(st.getText(0)) }
        }
        assertEquals(setOf("gps", "manual", "corrected", "revoked", "missing"), stale.toSet())

        fun distance(s: SessionEntity, fixes: List<LocationFixEntity>, corrections: List<StoredCorrection>): Double? {
            val row = SessionSummaries.summaryOf(s, events(s.id), emptyList(), fixes, corrections, start + 60_000)
            assertEquals(SessionSummaries.ALGORITHM_VERSION, row.algorithmVersion)
            assertEquals(51_000, row.activeMs)
            return row.distanceM
        }
        val v2Gps = 30.0 + 200.0 + 24.0
        // Untouched: the gap now counts its straight line.
        assertNear(v2Gps, distance(session("gps"), tunnel("gps"), emptyList())!!)
        // Entered by hand: stays as entered.
        assertEquals(5000.0, distance(session("manual", manual = true), emptyList(), listOf(correction("manual", "5000", 1))))
        // Corrected: the correction stays in force.
        assertEquals(1000.0, distance(session("corrected"), tunnel("corrected"), listOf(correction("corrected", "1000", 2))))
        // Correction revoked: the recorded distance applies again, now from filter v2 (not the cached v1 value).
        assertNear(v2Gps, distance(session("revoked"), tunnel("revoked"), listOf(correction("revoked", "1000", 3, revoked = true)))!!)
        // A later correction over a revoked one wins.
        assertEquals(800.0, distance(session("x"), tunnel("x"), listOf(correction("x", "1000", 4, revoked = true), correction("x", "800", 5))))
    }

    private fun assertNear(expected: Double, actual: Double) =
        assertTrue(abs(expected - actual) <= 0.01, "expected $expected, was $actual")

    private fun insertSession(db: SQLiteConnection, id: String, state: SessionState, summaryVersion: Int?, distance: Double?, manual: Boolean = false) {
        db.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, " +
                "last_persisted_utc_ms, sensor_id, sensor_name, manual, program) VALUES ('$id', 'RUNNING', ${if (manual) 0 else 1}, " +
                "'${state.name}', $start, ${start + 51_000}, 'Europe/Berlin', '2025-12-06', 0, NULL, NULL, NULL, ${if (manual) 1 else 0}, NULL)",
        )
        if (summaryVersion != null) {
            db.execSQL(
                "INSERT INTO session_summary (session_id, algorithm_version, computed_utc_ms, elapsed_ms, active_ms, distance_m, avg_hr, " +
                    "max_hr, hr_valid_ms) VALUES ('$id', $summaryVersion, $start, 51000, 51000, ${distance ?: "NULL"}, NULL, NULL, 0)",
            )
        }
    }

    private fun withConnection(block: suspend (SQLiteConnection) -> Unit) = kotlinx.coroutines.test.runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        try {
            block(connection)
        } finally {
            connection.close()
        }
    }

    /** Creates the tables of the exported schema [version], as MigrationTest does. */
    private fun createFromSchema(connection: SQLiteConnection, version: Int) {
        val dir = File("schemas/${AppDatabase::class.java.name}")
        Json.parseToJsonElement(File(dir, "$version.json").readText())
            .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
            .forEach { entity ->
                val table = entity.getValue("tableName").jsonPrimitive.content
                connection.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
    }
}
