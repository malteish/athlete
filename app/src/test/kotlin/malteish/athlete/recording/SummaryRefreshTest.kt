package malteish.athlete.recording

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import malteish.athlete.backup.DatabaseDump
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.DISTANCE_FIELDS
import malteish.athlete.data.HrSampleEntity
import malteish.athlete.data.INVALIDATE_SUMMARY_FOR_CORRECTION_SQL
import malteish.athlete.data.INVALIDATE_SUMMARY_SQL
import malteish.athlete.data.LocationFixEntity
import malteish.athlete.data.REVOKE_CORRECTION_SQL
import malteish.athlete.data.STALE_SUMMARIES_SQL
import malteish.athlete.data.SUMMARY_DISTANCE_SQL
import malteish.athlete.data.SessionCorrectionEntity
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.SessionSummaryEntity
import malteish.athlete.data.StoredCorrection
import malteish.athlete.data.WRITE_SUMMARY_IF_CURRENT_SQL
import malteish.athlete.data.toCorrection
import org.junit.Test

/**
 * Runs [SummaryWriter.refreshStale] and [SummaryWriter.store] against an SQLite database created from the exported
 * current schema, through the production SQL ([STALE_SUMMARIES_SQL], [WRITE_SUMMARY_IF_CURRENT_SQL],
 * [INVALIDATE_SUMMARY_SQL], [REVOKE_CORRECTION_SQL]). The database starts as an upgraded one: summaries written by
 * algorithm 1 (distance filter v1).
 */
class SummaryRefreshTest {
    private val mPerDeg = Math.PI / 180 * 6_371_008.8
    private val start = 1_765_000_000_000L

    /** Filter v1 result for [tunnel]: 30 m + 24 m; v2 adds the 200 m line across the gap. */
    private val v1Gps = 54.0
    private val v2Gps = 254.0

    @Test
    fun upgradedDatabaseIsRefreshedOnceRespectingEntriesAndCorrections() = withDb { db, store ->
        recorded(db, "gps", summaryVersion = 1, summaryDistance = v1Gps)
        manual(db, "manual", summaryVersion = 1, summaryDistance = 5000.0, enteredDistance = "5000")
        recorded(db, "corrected", summaryVersion = 1, summaryDistance = 1000.0)
        correction(db, "corrected", "c1", "1000")
        recorded(db, "revoked", summaryVersion = 1, summaryDistance = v1Gps)
        correction(db, "revoked", "c2", "1000", revoked = true)
        recorded(db, "current", summaryVersion = SessionSummaries.ALGORITHM_VERSION, summaryDistance = 1.0)
        recorded(db, "missing", summaryVersion = null, summaryDistance = null)
        recorded(db, "recording", state = SessionState.RECORDING, summaryVersion = 1, summaryDistance = 1.0)
        recorded(db, "paused", state = SessionState.PAUSED, summaryVersion = 1, summaryDistance = 1.0)
        recorded(db, "interrupted", state = SessionState.INTERRUPTED, summaryVersion = 1, summaryDistance = 1.0)

        val writer = SummaryWriter(store, { start + 60_000 })
        assertEquals(5, writer.refreshStale())
        val current = SessionSummaries.ALGORITHM_VERSION
        assertSummary(db, "gps", current, v2Gps)
        assertSummary(db, "manual", current, 5000.0)
        assertSummary(db, "corrected", current, 1000.0)
        assertSummary(db, "revoked", current, v2Gps)
        assertSummary(db, "missing", current, v2Gps)
        assertSummary(db, "current", current, 1.0)
        for (id in listOf("recording", "paused", "interrupted")) assertSummary(db, id, 1, 1.0)

        // A second start finds nothing to do.
        assertEquals(0, writer.refreshStale())
        assertEquals(emptyList<String>(), store.staleFinished(current))
    }

    @Test
    fun deletionBetweenReadAndWriteLeavesNoOrphan() = withDb { db, store ->
        recorded(db, "gone", summaryVersion = 1, summaryDistance = v1Gps)
        store.beforeWrite = {
            // What SessionDao.deleteSession does, committed while the summary is being computed.
            listOf("session_event", "location_fix", "session_summary", "session_correction").forEach { t -> db.execSQL("DELETE FROM $t WHERE session_id = 'gone'") }
            db.execSQL("DELETE FROM session WHERE id = 'gone'")
        }
        SummaryWriter(store, { start + 60_000 }).refreshStale()
        assertNull(summary(db, "gone"))
    }

    @Test
    fun revocationBetweenReadAndWriteIsNotOverwritten() = withDb { db, store ->
        recorded(db, "s", summaryVersion = 1, summaryDistance = 1000.0)
        correction(db, "s", "c", "1000")
        // The editor's transaction: revoke and invalidate, committed after the refresh read the corrections.
        store.beforeWrite = {
            store.beforeWrite = {}
            revokeAndInvalidate(db, "s", "c")
        }
        val writer = SummaryWriter(store, { start + 60_000 })
        writer.refreshStale()
        // The refresh did not write its outdated result; the row is invalidated, as after a crash before the
        // editor's own recomputation.
        assertSummary(db, "s", 0, 1000.0)
        assertNull(shownDistance(db, "s"), "the revoked distance is not shown or exported while invalidated")
        assertEquals(listOf("s"), store.staleFinished(SessionSummaries.ALGORITHM_VERSION))
        // The next start repairs it.
        writer.refreshStale()
        assertSummary(db, "s", SessionSummaries.ALGORITHM_VERSION, v2Gps)
    }

    @Test
    fun revocationAfterTheWriteInvalidatesTheFreshRow() = withDb { db, store ->
        recorded(db, "s", summaryVersion = 1, summaryDistance = 1000.0)
        correction(db, "s", "c", "1000")
        val writer = SummaryWriter(store, { start + 60_000 })
        writer.refreshStale()
        assertSummary(db, "s", SessionSummaries.ALGORITHM_VERSION, 1000.0)
        revokeAndInvalidate(db, "s", "c")
        assertSummary(db, "s", 0, 1000.0)
        writer.refreshStale()
        assertSummary(db, "s", SessionSummaries.ALGORITHM_VERSION, v2Gps)
    }

    @Test
    fun outdoorSessionWithoutFixesKeepsItsStoredDistanceCheaply() = withDb { db, store ->
        recorded(db, "nofix", summaryVersion = 1, summaryDistance = 3000.0, withFixes = false)
        val writer = SummaryWriter(store, { start + 60_000 })
        repeat(2) {
            assertEquals(0, writer.refreshStale())
            assertSummary(db, "nofix", 1, 3000.0)
        }
        assertEquals(0, store.fixLoads, "the kept session is checked by counts only, its fixes are never loaded")
        // A distance correction is honoured as usual.
        correction(db, "nofix", "c", "2500")
        writer.refreshStale()
        assertSummary(db, "nofix", SessionSummaries.ALGORITHM_VERSION, 2500.0)
    }

    @Test
    fun noteOrEffortEditKeepsTheOnlySurvivingDistance() = withDb { db, store ->
        recorded(db, "nofix", summaryVersion = 1, summaryDistance = 3000.0, withFixes = false)
        correction(db, "nofix", "n", "felt good", field = CorrectionField.NOTE)
        correction(db, "nofix", "r", "6", field = CorrectionField.RPE)
        revokeAndInvalidate(db, "nofix", "r")
        assertSummary(db, "nofix", 1, 3000.0) // not invalidated: notes and ratings are not part of the summary
        val writer = SummaryWriter(store, { start + 60_000 })
        assertEquals(StoreOutcome.KEPT, writer.store("nofix")) // as the editor's own recomputation
        writer.refreshStale()
        assertSummary(db, "nofix", 1, 3000.0)
        assertEquals(3000.0, shownDistance(db, "nofix"))
    }

    @Test
    fun noteAddedWhileComputingDoesNotBlockTheWrite() = withDb { db, store ->
        recorded(db, "s", summaryVersion = 1, summaryDistance = v1Gps)
        store.beforeWrite = {
            store.beforeWrite = {}
            correction(db, "s", "n", "windy", field = CorrectionField.NOTE)
        }
        assertEquals(1, SummaryWriter(store, { start + 60_000 }).refreshStale())
        assertSummary(db, "s", SessionSummaries.ALGORITHM_VERSION, v2Gps)
        assertEquals(v2Gps, shownDistance(db, "s")!!, 0.01)
    }

    @Test
    fun distanceCorrectionKeepsTheOnlyRecordedDistance() = withDb { db, store ->
        recorded(db, "nofix", summaryVersion = SessionSummaries.ALGORITHM_VERSION, summaryDistance = 3000.0, withFixes = false)
        val writer = SummaryWriter(store, { start + 60_000 })
        correctDistance(db, store, "nofix", "c", "2500")
        writer.store("nofix") // the editor's recomputation
        assertSummary(db, "nofix", SessionSummaries.ALGORITHM_VERSION, 2500.0)
        revokeAndInvalidate(db, "nofix", "c")
        writer.store("nofix")
        assertSummary(db, "nofix", SessionSummaries.ALGORITHM_VERSION, 3000.0)
        assertEquals(3000.0, shownDistance(db, "nofix"))
        // A second correction does not keep the corrected value: the kept row exists already.
        correctDistance(db, store, "nofix", "c2", "2800")
        revokeAndInvalidate(db, "nofix", "c2")
        // After a restart, with the summary lost in between, the refresh still yields the kept value.
        db.execSQL("UPDATE session_summary SET algorithm_version = 0 WHERE session_id = 'nofix'")
        SummaryWriter(store, { start + 120_000 }).refreshStale()
        assertSummary(db, "nofix", SessionSummaries.ALGORITHM_VERSION, 3000.0)
        assertEquals(1, store.corrections("nofix").count { it.row.field == CorrectionField.RECORDED_DISTANCE_M.name })
        // The rows pass the restore check of a backup.
        assertNull(DatabaseDump.referenceProblem(db))
    }

    /** As SessionDao.insertDistanceCorrection does, in one transaction. */
    private suspend fun correctDistance(db: SQLiteConnection, store: SqlStore, sessionId: String, id: String, value: String) {
        val s = store.session(sessionId)!!
        val cached = store.summary(sessionId)
        val layer = CorrectionLayer(store.corrections(sessionId).mapNotNull { it.toCorrection() })
        val keep = layer.distanceToPreserve(s.manual, s.outdoor, store.locationFixCount(sessionId), cached?.algorithmVersion, cached?.distanceM)
        db.execSQL("BEGIN IMMEDIATE")
        if (keep != null) correction(db, sessionId, "kept-$id", keep, field = CorrectionField.RECORDED_DISTANCE_M)
        correction(db, sessionId, id, value)
        db.execSQL("COMMIT")
    }

    // --- fixtures

    /** The tunnel: 3 m/s for 10 s, 31 s without fix, 200 m further, 9 s more. One active interval of 51 s. */
    private fun recorded(
        db: SQLiteConnection,
        id: String,
        state: SessionState = SessionState.FINISHED,
        summaryVersion: Int?,
        summaryDistance: Double?,
        withFixes: Boolean = true,
    ) {
        session(db, id, state, manual = false)
        val seconds = if (withFixes) (0..10).map { it to it * 3.0 } + (41..50).map { it to 230.0 + (it - 41) * 3.0 } else emptyList()
        db.execSQL("INSERT INTO session_event (session_id, seq, type, utc_ms, elapsed_ns, detail) VALUES ('$id', 1, 'START', $start, 0, NULL)")
        seconds.forEachIndexed { i, (t, north) ->
            val utc = start + t * 1000L
            db.execSQL(
                "INSERT INTO location_fix (session_id, seq, utc_ms, elapsed_ns, fix_time_utc_ms, latitude, longitude, altitude_m, msl_altitude_m, " +
                    "horizontal_accuracy_m, vertical_accuracy_m, speed_mps, speed_accuracy_mps, bearing_deg, provider) " +
                    "VALUES ('$id', ${i + 2}, $utc, 0, $utc, ${48.0 + north / mPerDeg}, 11.0, NULL, NULL, 5.0, NULL, NULL, NULL, NULL, 'gps')",
            )
        }
        if (state == SessionState.FINISHED) {
            db.execSQL("INSERT INTO session_event (session_id, seq, type, utc_ms, elapsed_ns, detail) VALUES ('$id', 100, 'STOP', ${start + 51_000}, 0, NULL)")
        }
        summaryRow(db, id, summaryVersion, summaryDistance)
    }

    private fun manual(db: SQLiteConnection, id: String, summaryVersion: Int, summaryDistance: Double, enteredDistance: String) {
        session(db, id, SessionState.FINISHED, manual = true)
        db.execSQL("INSERT INTO session_event (session_id, seq, type, utc_ms, elapsed_ns, detail) VALUES ('$id', 1, 'START', $start, -1, 'manual')")
        db.execSQL("INSERT INTO session_event (session_id, seq, type, utc_ms, elapsed_ns, detail) VALUES ('$id', 2, 'STOP', ${start + 51_000}, -1, 'manual')")
        correction(db, id, "m-$id", enteredDistance)
        summaryRow(db, id, summaryVersion, summaryDistance)
    }

    private fun session(db: SQLiteConnection, id: String, state: SessionState, manual: Boolean) {
        val end = if (state == SessionState.FINISHED) "${start + 51_000}" else "NULL"
        db.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, " +
                "last_persisted_utc_ms, sensor_id, sensor_name, manual, program) VALUES ('$id', 'RUNNING', 1, '${state.name}', $start, $end, " +
                "'Europe/Berlin', '2025-12-06', 100, ${start + 51_000}, NULL, NULL, ${if (manual) 1 else 0}, NULL)",
        )
    }

    private fun summaryRow(db: SQLiteConnection, id: String, version: Int?, distance: Double?) {
        if (version == null) return
        db.execSQL(
            "INSERT INTO session_summary (session_id, algorithm_version, computed_utc_ms, elapsed_ms, active_ms, distance_m, avg_hr, max_hr, hr_valid_ms) " +
                "VALUES ('$id', $version, $start, 51000, 51000, ${distance ?: "NULL"}, NULL, NULL, 0)",
        )
    }

    private fun correction(
        db: SQLiteConnection,
        sessionId: String,
        id: String,
        value: String,
        revoked: Boolean = false,
        field: CorrectionField = CorrectionField.DISTANCE_M,
    ) {
        db.execSQL(
            "INSERT INTO session_correction (id, session_id, field, value, created_utc_ms, revoked_utc_ms) " +
                "VALUES ('$id', '$sessionId', '${field.name}', '$value', $start, ${if (revoked) start + 1 else "NULL"})",
        )
        // As SessionDao.insertCorrectionsInvalidating does: only a distance correction invalidates.
        if (field.name in DISTANCE_FIELDS) db.exec(INVALIDATE_SUMMARY_SQL, mapOf("sessionId" to sessionId))
    }

    /** As SessionDao.revokeCorrectionInvalidating does, in one transaction. */
    private fun revokeAndInvalidate(db: SQLiteConnection, sessionId: String, correctionId: String) {
        db.execSQL("BEGIN IMMEDIATE")
        db.exec(REVOKE_CORRECTION_SQL, mapOf("utcMs" to start + 2, "correctionId" to correctionId))
        db.exec(INVALIDATE_SUMMARY_FOR_CORRECTION_SQL, mapOf("sessionId" to sessionId, "correctionId" to correctionId))
        db.execSQL("COMMIT")
    }

    /** The distance as the session list, the plan and the evaluation export read it. */
    private fun shownDistance(db: SQLiteConnection, id: String): Double? =
        db.query("SELECT $SUMMARY_DISTANCE_SQL FROM session_summary m WHERE m.session_id = :id", mapOf("id" to id)) {
            if (it.isNull(0)) null else it.getDouble(0)
        }.single()

    private fun assertSummary(db: SQLiteConnection, id: String, version: Int, distance: Double) {
        val row = summary(db, id) ?: error("no summary for $id")
        assertEquals(version, row.algorithmVersion, "version of $id")
        assertTrue(abs(distance - (row.distanceM ?: Double.NaN)) <= 0.01, "distance of $id: expected $distance, was ${row.distanceM}")
    }

    private fun summary(db: SQLiteConnection, id: String): SessionSummaryEntity? = SqlStore(db).summaryNow(id)

    // --- the SQL-backed store

    private class SqlStore(private val db: SQLiteConnection) : SummaryStore {
        var beforeWrite: () -> Unit = {}
        var fixLoads = 0

        override suspend fun staleFinished(version: Int): List<String> =
            db.query(STALE_SUMMARIES_SQL, mapOf("finishedState" to SessionState.FINISHED.name, "version" to version)) { it.getText(0) }

        override suspend fun session(id: String): SessionEntity? = db.query(
            "SELECT id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, last_persisted_utc_ms, " +
                "sensor_id, sensor_name, manual, program FROM session WHERE id = :id",
            mapOf("id" to id),
        ) {
            SessionEntity(
                it.getText(0), it.getText(1), it.getLong(2) != 0L, it.getText(3), it.getLong(4), it.longOrNull(5), it.getText(6),
                it.getText(7), it.getLong(8), it.longOrNull(9), it.textOrNull(10), it.textOrNull(11), it.getLong(12) != 0L, it.textOrNull(13),
            )
        }.firstOrNull()

        override suspend fun events(id: String): List<SessionEventEntity> = db.query(
            "SELECT session_id, seq, type, utc_ms, elapsed_ns, detail FROM session_event WHERE session_id = :id ORDER BY seq",
            mapOf("id" to id),
        ) { SessionEventEntity(it.getText(0), it.getLong(1), it.getText(2), it.getLong(3), it.getLong(4), it.textOrNull(5)) }

        override suspend fun hrSamples(id: String): List<HrSampleEntity> = db.query(
            "SELECT session_id, seq, utc_ms, elapsed_ns, bpm, rr_1024, contact FROM hr_sample WHERE session_id = :id ORDER BY seq",
            mapOf("id" to id),
        ) {
            HrSampleEntity(
                it.getText(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4).toInt(),
                if (it.isNull(5)) null else it.getBlob(5), if (it.isNull(6)) null else it.getLong(6) != 0L,
            )
        }

        override suspend fun locationFixes(id: String): List<LocationFixEntity> {
            fixLoads++
            return db.query(
                "SELECT session_id, seq, utc_ms, elapsed_ns, fix_time_utc_ms, latitude, longitude, horizontal_accuracy_m " +
                    "FROM location_fix WHERE session_id = :id ORDER BY seq",
                mapOf("id" to id),
            ) {
                LocationFixEntity(
                    it.getText(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getDouble(5), it.getDouble(6),
                    null, null, it.getDouble(7).toFloat(), null, null, null, null, "gps",
                )
            }
        }

        override suspend fun locationFixCount(id: String): Long =
            db.query("SELECT COUNT(*) FROM location_fix WHERE session_id = :id", mapOf("id" to id)) { it.getLong(0) }.single()

        override suspend fun corrections(id: String): List<StoredCorrection> = db.query(
            "SELECT id, session_id, field, value, created_utc_ms, revoked_utc_ms, rowid FROM session_correction WHERE session_id = :id ORDER BY rowid",
            mapOf("id" to id),
        ) { StoredCorrection(SessionCorrectionEntity(it.getText(0), it.getText(1), it.getText(2), it.textOrNull(3), it.getLong(4), it.longOrNull(5)), it.getLong(6)) }

        override suspend fun summary(id: String): SessionSummaryEntity? = summaryNow(id)

        fun summaryNow(id: String): SessionSummaryEntity? = db.query(
            "SELECT session_id, algorithm_version, computed_utc_ms, elapsed_ms, active_ms, distance_m, avg_hr, max_hr, hr_valid_ms " +
                "FROM session_summary WHERE session_id = :id",
            mapOf("id" to id),
        ) {
            SessionSummaryEntity(
                it.getText(0), it.getLong(1).toInt(), it.getLong(2), it.getLong(3), it.getLong(4),
                if (it.isNull(5)) null else it.getDouble(5), if (it.isNull(6)) null else it.getDouble(6), it.longOrNull(7)?.toInt(), it.getLong(8),
            )
        }.firstOrNull()

        override suspend fun writeIfCurrent(row: SessionSummaryEntity, correctionCount: Int, revokedCount: Int) {
            beforeWrite()
            db.exec(
                WRITE_SUMMARY_IF_CURRENT_SQL,
                mapOf(
                    "sessionId" to row.sessionId, "algorithmVersion" to row.algorithmVersion, "computedUtcMs" to row.computedUtcMs,
                    "elapsedMs" to row.elapsedMs, "activeMs" to row.activeMs, "distanceM" to row.distanceM, "avgHr" to row.avgHr,
                    "maxHr" to row.maxHr, "hrValidMs" to row.hrValidMs, "correctionCount" to correctionCount, "revokedCount" to revokedCount,
                ),
            )
        }
    }

    // --- SQLite helpers

    private fun withDb(block: suspend (SQLiteConnection, SqlStore) -> Unit) = runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        try {
            createFromSchema(connection, AppDatabase.VERSION)
            block(connection, SqlStore(connection))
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

/** SQLite numbers named parameters in order of first appearance; Room binds the same names. */
private fun SQLiteStatement.bindNamed(sql: String, params: Map<String, Any?>) {
    val names = Regex(":([A-Za-z_]+)").findAll(sql).map { it.groupValues[1] }.distinct().toList()
    names.forEachIndexed { i, name ->
        require(name in params) { "missing parameter $name" }
        when (val v = params[name]) {
            null -> bindNull(i + 1)
            is String -> bindText(i + 1, v)
            is Int -> bindLong(i + 1, v.toLong())
            is Long -> bindLong(i + 1, v)
            is Double -> bindDouble(i + 1, v)
            else -> error("unsupported $v")
        }
    }
}

private fun SQLiteConnection.exec(sql: String, params: Map<String, Any?>) {
    prepare(sql).use { st ->
        st.bindNamed(sql, params)
        st.step()
    }
}

private fun <T> SQLiteConnection.query(sql: String, params: Map<String, Any?>, row: (SQLiteStatement) -> T): List<T> =
    prepare(sql).use { st ->
        st.bindNamed(sql, params)
        buildList { while (st.step()) add(row(st)) }
    }

private fun SQLiteStatement.longOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)
private fun SQLiteStatement.textOrNull(i: Int): String? = if (isNull(i)) null else getText(i)
