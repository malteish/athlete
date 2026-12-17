package malteish.athlete.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import org.junit.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runs every migration against a database created from the exported schema of the older version
 * and compares the result with the exported schema of the newer version: tables, columns (type, not-null,
 * default), primary keys and indices.
 */
class MigrationTest {
    private val schemaDir = File("schemas/${AppDatabase::class.java.name}")

    @Test
    fun migration1To2KeepsRowAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 1)
        connection.execSQL("INSERT INTO install_record (id, first_launch_utc_ms) VALUES (1, 1765000000000)")

        AppDatabase.MIGRATION_1_2.migrate(connection)

        assertSchema(connection, version = 2)
        connection.prepare("SELECT first_launch_utc_ms, launch_count FROM install_record WHERE id = 1").use { row ->
            check(row.step())
            assertEquals(1765000000000, row.getLong(0))
            assertEquals(0, row.getLong(1))
        }
    }

    @Test
    fun migration2To3KeepsLaunchCounterAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 2)
        connection.execSQL("INSERT INTO install_record (id, first_launch_utc_ms, launch_count) VALUES (1, 1765000000000, 17)")

        AppDatabase.MIGRATION_2_3.migrate(connection)

        assertSchema(connection, version = 3)
        connection.prepare("SELECT launch_count FROM install_record WHERE id = 1").use { row ->
            check(row.step())
            assertEquals(17, row.getLong(0))
        }
        // The new tables accept a session with its rows.
        connection.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, " +
                "last_persisted_utc_ms, sensor_id, sensor_name) VALUES ('s', 'RUNNING', 1, 'FINISHED', 1, 2, 'Europe/Berlin', '2026-12-09', 0, NULL, NULL, NULL)",
        )
        connection.execSQL("INSERT INTO hr_sample (session_id, seq, utc_ms, elapsed_ns, bpm, rr_1024, contact) VALUES ('s', 1, 1, 1, 120, x'0004', 1)")
    }

    @Test
    fun migration3To4KeepsSessionsAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 3)
        connection.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, " +
                "last_persisted_utc_ms, sensor_id, sensor_name) VALUES ('s', 'RUNNING', 1, 'FINISHED', 1, 2, 'Europe/Berlin', '2026-12-09', 7, 2, 'id', 'H10')",
        )

        AppDatabase.MIGRATION_3_4.migrate(connection)

        assertSchema(connection, version = 4)
        // Existing sessions become recorded sessions without an interval program.
        connection.prepare("SELECT last_seq, sensor_name, manual, program FROM session WHERE id = 's'").use { row ->
            check(row.step())
            assertEquals(7, row.getLong(0))
            assertEquals("H10", row.getText(1))
            assertEquals(0, row.getLong(2))
            check(row.isNull(3))
        }
        connection.execSQL(
            "INSERT INTO session_correction (id, session_id, field, value, created_utc_ms, revoked_utc_ms) VALUES ('c', 's', 'RPE', '6', 3, NULL)",
        )
        connection.execSQL("INSERT INTO setting (`key`, value) VALUES ('interval_setup', 'warm=5')")
    }

    @Test
    fun migration4To5KeepsSessionsAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 4)
        connection.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, " +
                "last_persisted_utc_ms, sensor_id, sensor_name, manual, program) VALUES ('s', 'RUNNING', 1, 'FINISHED', 1, 2, 'Europe/Berlin', '2026-12-09', 7, 2, 'id', 'H10', 0, NULL)",
        )
        connection.execSQL("INSERT INTO setting (`key`, value) VALUES ('interval_setup', 'warm=5')")

        AppDatabase.MIGRATION_4_5.migrate(connection)

        assertSchema(connection, version = 5)
        connection.prepare("SELECT COUNT(*) FROM session").use { row ->
            check(row.step())
            assertEquals(1, row.getLong(0))
        }
        connection.prepare("SELECT COUNT(*) FROM setting").use { row ->
            check(row.step())
            assertEquals(1, row.getLong(0))
        }
        // The new tables accept a protocol, a measurement with a sample and its result.
        connection.execSQL(
            "INSERT INTO morning_protocol (version, created_utc_ms, posture, timing, breathing, paced_breaths_per_min, stabilisation_s, measurement_s) " +
                "VALUES (1, 1, 'LYING', 'AFTER_WAKING', 'SPONTANEOUS', NULL, 60, 120)",
        )
        connection.execSQL(
            "INSERT INTO morning_measurement (id, protocol_version, state, start_utc_ms, window_start_utc_ms, window_end_utc_ms, end_utc_ms, " +
                "time_zone, local_date, last_persisted_utc_ms, sensor_id, sensor_name, note) " +
                "VALUES ('m', 1, 'COMPLETE', 0, 60000, 180000, 180000, 'Europe/Berlin', '2026-12-11', NULL, NULL, NULL, NULL)",
        )
        connection.execSQL("INSERT INTO morning_hr_sample (measurement_id, seq, utc_ms, elapsed_ns, bpm, rr_1024, contact) VALUES ('m', 1, 1000, 1, 60, x'0004', 1)")
        connection.execSQL(
            "INSERT INTO morning_result (measurement_id, correction_version, hrv_version, morning_version, computed_utc_ms, validity, resting_hr_valid, " +
                "received_count, analysed_count, corrected_count, missed_count, extra_count, long_count, short_count, removed_count, " +
                "no_contact_count, short_segment_count, valid_ms, longest_ms) VALUES ('m', 2, 1, 2, 0, 'NO_RR', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)",
        )
        connection.prepare("SELECT last_seq FROM morning_measurement WHERE id = 'm'").use { row ->
            check(row.step())
            assertEquals(0, row.getLong(0), "last_seq defaults to 0")
        }
    }

    @Test
    fun migration5To6KeepsDataAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 5)
        connection.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, " +
                "last_persisted_utc_ms, sensor_id, sensor_name, manual, program) VALUES ('s', 'RUNNING', 1, 'FINISHED', 1, 2, 'Europe/Berlin', '2026-12-09', 7, 2, 'id', 'H10', 0, NULL)",
        )
        connection.execSQL("INSERT INTO morning_protocol VALUES (1, 1, 'LYING', 'AFTER_WAKING', 'SPONTANEOUS', NULL, 60, 120)")

        AppDatabase.MIGRATION_5_6.migrate(connection)

        assertSchema(connection, version = 6)
        connection.prepare("SELECT (SELECT COUNT(*) FROM session) + (SELECT COUNT(*) FROM morning_protocol)").use { row ->
            check(row.step())
            assertEquals(2, row.getLong(0))
        }
        // The new tables take a workout with a superset, a decimal load and a withdrawn set.
        connection.execSQL("INSERT INTO strength_workout (id, state, start_utc_ms, end_utc_ms, time_zone, local_date, template_id, note, body_weight_g) VALUES ('w', 'finished', 1, 2, 'Europe/Berlin', '2026-12-11', NULL, NULL, 78400)")
        connection.execSQL("INSERT INTO strength_entry VALUES ('e', 'w', 0, 'athlete:bench-press', 1, 'note')")
        connection.execSQL("INSERT INTO strength_set VALUES ('s1', 'w', 'e', 0, 42500, 8, NULL, NULL, 2.5, 0, 0, 0, 3, 0)")
        connection.execSQL("INSERT INTO strength_correction VALUES ('c', 'w', 's1', 'withdrawn', 'true', 4, NULL)")
        connection.execSQL("INSERT INTO strength_exercise (ref, name, profile, load_convention, primary_muscles, secondary_muscles, equipment, variant_of, instructions, created_utc_ms) VALUES ('local:x', 'X', 'reps', 'total', '', '', NULL, NULL, NULL, 1)")
        connection.execSQL("INSERT INTO strength_template (id, name, note, created_utc_ms) VALUES ('t', 'T', NULL, 1)")
        connection.execSQL("INSERT INTO strength_template_item VALUES ('t', 0, 'local:x', NULL, 3, NULL, 10, NULL, NULL, NULL)")
        connection.prepare("SELECT manual FROM strength_workout WHERE id = 'w'").use { row ->
            check(row.step())
            assertEquals(0, row.getLong(0), "manual defaults to 0")
        }
    }

    @Test
    fun migration6To7KeepsDataAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 6)
        connection.execSQL("INSERT INTO strength_workout (id, state, start_utc_ms, end_utc_ms, time_zone, local_date, template_id, note, body_weight_g, manual) VALUES ('w', 'finished', 1, 2, 'Europe/Berlin', '2026-12-11', NULL, NULL, NULL, 0)")

        AppDatabase.MIGRATION_6_7.migrate(connection)

        assertSchema(connection, version = 7)
        connection.prepare("SELECT COUNT(*) FROM strength_workout").use { row ->
            check(row.step())
            assertEquals(1, row.getLong(0))
        }
        // The new tables take a plan revision with its keys, a link with its pinned target and a goal with a milestone.
        connection.execSQL("INSERT INTO plan_revision VALUES ('winter-a', 'r1-2c8eac3593c7', 1, NULL, '{}', 'IMPORT', 'abc', 1)")
        connection.execSQL("INSERT INTO plan_key VALUES ('winter-a', 'session', 'run-b', '0194f7a0-0000-7000-8000-000000000009')")
        connection.execSQL("INSERT INTO plan_document VALUES ('winter-a', 'abc')")
        connection.execSQL("INSERT INTO plan_link VALUES ('l', 'w', 'strength', 'winter-a', 'run-b', 'x', '{}', 3, NULL)")
        connection.execSQL("INSERT INTO plan_ability VALUES ('local:grip', 'Grip', 1)")
        connection.execSQL("INSERT INTO goal (`key`, title, type, metric, unit, direction, target_value, window_start, window_end, required_weeks, min_coverage, event_date, event_details, notes, created_utc_ms) VALUES ('trail', 'Trail', 'event', 'finish', 'event', 'at_least', NULL, NULL, NULL, NULL, NULL, '2027-09-18', '50 km', NULL, 1)")
        connection.execSQL("INSERT INTO goal_milestone VALUES ('m', 'trail', '10 km', '2027-03-01', 10.0, NULL)")
        connection.execSQL("INSERT INTO goal_entry VALUES ('e', 'trail', '2027-01-01', 5.5, NULL, 1)")
        connection.prepare("SELECT closed FROM goal WHERE `key` = 'trail'").use { row ->
            check(row.step())
            assertEquals(0, row.getLong(0), "closed defaults to 0")
        }
    }

    @Test
    fun migration7To8KeepsGoalsAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 7)
        connection.execSQL("INSERT INTO goal (`key`, title, type, metric, unit, direction, target_value, window_start, window_end, required_weeks, min_coverage, event_date, event_details, notes, closed, created_utc_ms) VALUES ('trail', 'Trail', 'event', 'finish', 'event', 'at_least', NULL, NULL, NULL, NULL, NULL, '2027-09-18', '50 km', NULL, 0, 1)")

        AppDatabase.MIGRATION_7_8.migrate(connection)

        assertSchema(connection, version = 8)
        connection.prepare("SELECT title, fallback_key, fallback_activated_utc_ms FROM goal WHERE `key` = 'trail'").use { row ->
            check(row.step())
            assertEquals("Trail", row.getText(0))
            assertEquals(true, row.isNull(1), "no fallback after the migration")
            assertEquals(true, row.isNull(2))
        }
        connection.execSQL("INSERT INTO hr_zone_set VALUES ('z', 'RUNNING', '2027-01-01', 1, 'THRESHOLDS', 140, 165, NULL, NULL, NULL, NULL, NULL, '', 0, 'Labor', NULL)")
        connection.execSQL("INSERT INTO rest_day VALUES ('2027-01-02', 1)")
        connection.execSQL("INSERT INTO field_test VALUES ('t', 'TALK', 1, '2027-01-03', 1, NULL, 'stages=120:C', NULL)")
    }

    @Test
    fun migration8To9KeepsTrainingRowsAndMatchesExportedSchema() = withConnection { connection ->
        createFromSchema(connection, version = 8)
        connection.execSQL("INSERT INTO rest_day VALUES ('2027-01-02', 1)")
        connection.execSQL("INSERT INTO field_test VALUES ('t', 'TALK', 1, '2027-01-03', 1, NULL, 'stages=120:C', NULL)")

        AppDatabase.MIGRATION_8_9.migrate(connection)

        assertSchema(connection, version = 9)
        connection.prepare("SELECT (SELECT COUNT(*) FROM rest_day) + (SELECT COUNT(*) FROM field_test)").use { row ->
            check(row.step())
            assertEquals(2, row.getLong(0))
        }
        // The new tables take a paused day with a note, a benchmark with a protocol version and a result.
        connection.execSQL("INSERT INTO day_entry VALUES ('2027-01-11', 'sick', 'Erkältung', 1)")
        connection.execSQL("INSERT INTO benchmark (id, name, unit, direction, abilities, created_utc_ms) VALUES ('b', 'Hang', 's', 'higher', 'athlete:grip', 1)")
        connection.execSQL("INSERT INTO benchmark_version VALUES ('b', 1, 'Stange 3 cm', NULL, 'Kreide', 'Griff löst sich', 1)")
        connection.execSQL("INSERT INTO benchmark_result VALUES ('r', 'b', 1, '2027-01-12', 41.5, NULL, 1)")
        connection.prepare("SELECT archived FROM benchmark WHERE id = 'b'").use { row ->
            check(row.step())
            assertEquals(0, row.getLong(0), "archived defaults to 0")
        }
    }

    @Test
    fun migration9To10KeepsMorningNotesAndMarksMeasurementsNotBlind() = withConnection { connection ->
        createFromSchema(connection, version = 9)
        connection.execSQL("INSERT INTO morning_protocol VALUES (1, 1765000000000, 'LYING', 'AFTER_WAKING', 'SPONTANEOUS', NULL, 60, 120)")
        connection.execSQL(
            "INSERT INTO morning_measurement VALUES ('m', 1, 'COMPLETE', 1765090000000, 1765090060000, 1765090180000, 1765090180000, " +
                "'Europe/Berlin', '2026-12-07', 1, 1765090180000, NULL, 'H10', 'woken by alarm')",
        )

        AppDatabase.MIGRATION_9_10.migrate(connection)

        assertSchema(connection, version = 10)
        connection.prepare("SELECT note, blind_period, blind_note, blind_note_utc_ms, note_edited_utc_ms FROM morning_measurement WHERE id = 'm'").use { row ->
            check(row.step())
            assertEquals("woken by alarm", row.getText(0))
            check(row.isNull(1)) { "measurements before blind mode were not taken blind" }
            check(row.isNull(2) && row.isNull(3) && row.isNull(4))
        }
        // A blind measurement with its note written blind and a later edit.
        connection.execSQL(
            "INSERT INTO morning_measurement (id, protocol_version, state, start_utc_ms, window_start_utc_ms, window_end_utc_ms, end_utc_ms, " +
                "time_zone, local_date, last_seq, last_persisted_utc_ms, sensor_id, sensor_name, note, blind_period, blind_note, blind_note_utc_ms, note_edited_utc_ms) " +
                "VALUES ('b', 1, 'COMPLETE', 1, 2, 3, 3, 'Europe/Berlin', '2026-12-08', 0, NULL, NULL, NULL, 'later', 'period-1', 'tired', 4, 5)",
        )
    }

    @Test
    fun migration10To11KeepsBlindNotesAndLeavesMeasurementsUnrated() = withConnection { connection ->
        createFromSchema(connection, version = 10)
        connection.execSQL("INSERT INTO morning_protocol VALUES (1, 1765000000000, 'LYING', 'AFTER_WAKING', 'SPONTANEOUS', NULL, 60, 120)")
        connection.execSQL(
            "INSERT INTO morning_measurement VALUES ('m', 1, 'COMPLETE', 1765090000000, 1765090060000, 1765090180000, 1765090180000, " +
                "'Europe/Berlin', '2026-12-07', 1, 1765090180000, NULL, 'H10', 'later', 'period-1', 'tired', 1765090200000, 1765190000000)",
        )

        AppDatabase.MIGRATION_10_11.migrate(connection)

        assertSchema(connection, version = 11)
        connection.prepare(
            "SELECT note, blind_period, blind_note, blind_note_utc_ms, note_edited_utc_ms, feeling, blind_feeling, blind_feeling_utc_ms, " +
                "feeling_edited_utc_ms FROM morning_measurement WHERE id = 'm'",
        ).use { row ->
            check(row.step())
            assertEquals("later", row.getText(0))
            assertEquals("period-1", row.getText(1))
            assertEquals("tired", row.getText(2))
            assertEquals(1765090200000, row.getLong(3))
            assertEquals(1765190000000, row.getLong(4))
            check((5..8).all { row.isNull(it) }) { "measurements before the rating have none (not the middle point)" }
        }
        // A blind measurement rated blind and changed later.
        connection.execSQL(
            "INSERT INTO morning_measurement (id, protocol_version, state, start_utc_ms, window_start_utc_ms, window_end_utc_ms, end_utc_ms, " +
                "time_zone, local_date, last_seq, sensor_id, sensor_name, note, blind_period, feeling, blind_feeling, blind_feeling_utc_ms, feeling_edited_utc_ms) " +
                "VALUES ('b', 1, 'COMPLETE', 1, 2, 3, 3, 'Europe/Berlin', '2026-12-08', 0, NULL, NULL, NULL, 'period-2', 4, 2, 4, 5)",
        )
    }

    @Test
    fun migration11To12KeepsPlanLinksAsSessionLinks() = withConnection { connection ->
        createFromSchema(connection, version = 11)
        connection.execSQL("INSERT INTO strength_workout (id, state, start_utc_ms, end_utc_ms, time_zone, local_date, template_id, note, body_weight_g, manual) VALUES ('w', 'finished', 1, 2, 'Europe/Berlin', '2026-12-11', NULL, NULL, NULL, 0)")
        connection.execSQL("INSERT INTO plan_link VALUES ('l', 'w', 'strength', 'p', 'strength-a1', 'i', '{}', 1, NULL)")

        AppDatabase.MIGRATION_11_12.migrate(connection)

        assertSchema(connection, version = 12)
        connection.prepare("SELECT target_type, session_key FROM plan_link WHERE id = 'l'").use { row ->
            check(row.step())
            assertEquals("session", row.getText(0), "links before weekly quotas are links to dated sessions")
            assertEquals("strength-a1", row.getText(1))
        }
        // A link to a quota and a revoked one (a detached automatic count).
        connection.execSQL(
            "INSERT INTO plan_link (id, activity_id, activity_kind, plan_id, session_key, session_internal_id, target, created_utc_ms, revoked_utc_ms, target_type) " +
                "VALUES ('q', 'r', 'endurance', 'p', 'easy-run', 'j', '{}', 2, 2, 'quota')",
        )
        connection.prepare("SELECT COUNT(*) FROM plan_link WHERE target_type = 'quota'").use { row ->
            check(row.step())
            assertEquals(1, row.getLong(0))
        }
        // Stored finished weeks: one row per plan and week start.
        connection.execSQL("INSERT INTO plan_week VALUES ('p', '2027-02-01', '2027-02-07', '{}', 3)")
        connection.prepare("SELECT end_date, closed_utc_ms FROM plan_week WHERE plan_id = 'p' AND start_date = '2027-02-01'").use { row ->
            check(row.step())
            assertEquals("2027-02-07", row.getText(0))
            assertEquals(3, row.getLong(1))
        }
    }

    @Test
    fun migration11To12RemovesLinksOfWorkoutsDeletedBefore() = withConnection { connection ->
        // Version 11 deleted workouts but kept their plan links. Links of existing workouts stay, by kind and ID.
        createFromSchema(connection, version = 11)
        connection.execSQL("INSERT INTO strength_workout (id, state, start_utc_ms, end_utc_ms, time_zone, local_date, template_id, note, body_weight_g, manual) VALUES ('w', 'finished', 1, 2, 'Europe/Berlin', '2026-12-11', NULL, NULL, NULL, 0)")
        connection.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, last_persisted_utc_ms, " +
                "sensor_id, sensor_name, manual, program) VALUES ('s', 'RUNNING', 1, 'FINISHED', 1, 2, 'Europe/Berlin', '2026-12-09', 7, 2, NULL, NULL, 0, NULL)",
        )
        connection.execSQL("INSERT INTO plan_link VALUES ('kept-w', 'w', 'strength', 'p', 'a', 'i', '{}', 1, NULL)")
        connection.execSQL("INSERT INTO plan_link VALUES ('kept-s', 's', 'endurance', 'p', 'b', 'j', '{}', 2, 3)")
        connection.execSQL("INSERT INTO plan_link VALUES ('gone-w', 'deleted', 'strength', 'p', 'a', 'i', '{}', 4, NULL)")
        connection.execSQL("INSERT INTO plan_link VALUES ('gone-s', 'deleted', 'endurance', 'p', 'b', 'j', '{}', 5, NULL)")
        // Same ID, other kind: the strength workout 's' does not exist, only the session 's'.
        connection.execSQL("INSERT INTO plan_link VALUES ('gone-kind', 's', 'strength', 'p', 'a', 'i', '{}', 6, NULL)")

        AppDatabase.MIGRATION_11_12.migrate(connection)

        assertSchema(connection, version = 12)
        val ids = buildList { connection.prepare("SELECT id FROM plan_link ORDER BY id").use { while (it.step()) add(it.getText(0)) } }
        assertEquals(listOf("kept-s", "kept-w"), ids)
    }

    @Test
    fun migration10To12KeepsMeasurementsUnratedAndPlanLinksAsSessionLinks() = withConnection { connection ->
        createFromSchema(connection, version = 10)
        connection.execSQL("INSERT INTO morning_protocol VALUES (1, 1765000000000, 'LYING', 'AFTER_WAKING', 'SPONTANEOUS', NULL, 60, 120)")
        connection.execSQL(
            "INSERT INTO morning_measurement VALUES ('m', 1, 'COMPLETE', 1765090000000, 1765090060000, 1765090180000, 1765090180000, " +
                "'Europe/Berlin', '2026-12-07', 1, 1765090180000, NULL, 'H10', 'later', 'period-1', 'tired', 1765090200000, 1765190000000)",
        )
        connection.execSQL("INSERT INTO strength_workout (id, state, start_utc_ms, end_utc_ms, time_zone, local_date, template_id, note, body_weight_g, manual) VALUES ('w', 'finished', 1, 2, 'Europe/Berlin', '2026-12-11', NULL, NULL, NULL, 0)")
        connection.execSQL("INSERT INTO plan_link VALUES ('l', 'w', 'strength', 'p', 'strength-a1', 'i', '{}', 1, NULL)")

        AppDatabase.MIGRATIONS.filter { it.startVersion in 10..11 }.forEach { it.migrate(connection) }

        assertSchema(connection, version = 12)
        connection.prepare("SELECT blind_note, feeling, blind_feeling FROM morning_measurement WHERE id = 'm'").use { row ->
            check(row.step())
            assertEquals("tired", row.getText(0))
            check(row.isNull(1) && row.isNull(2))
        }
        connection.prepare("SELECT target_type FROM plan_link WHERE id = 'l'").use { row ->
            check(row.step())
            assertEquals("session", row.getText(0))
        }
        connection.prepare("SELECT COUNT(*) FROM plan_week").use { row ->
            check(row.step())
            assertEquals(0, row.getLong(0))
        }
    }

    @Test
    fun migration12To13KeepsExistingEntriesWithoutASource() = withConnection { connection ->
        createFromSchema(connection, version = 12)
        connection.execSQL("INSERT INTO strength_entry VALUES ('e', 'w', 0, 'athlete:bench-press', 1, 'note')")
        AppDatabase.MIGRATION_12_13.migrate(connection)
        assertSchema(connection, version = 13)
        connection.prepare("SELECT note, source_entry_id FROM strength_entry WHERE id = 'e'").use { row ->
            check(row.step())
            assertEquals("note", row.getText(0))
            check(row.isNull(1))
        }
    }

    @Test
    fun fullChainFromVersion1() = withConnection { connection ->
        createFromSchema(connection, version = 1)
        AppDatabase.MIGRATIONS.forEach { it.migrate(connection) }
        assertSchema(connection, version = AppDatabase.VERSION)
    }

    @Test
    fun everyVersionStepHasAMigration() {
        val steps = AppDatabase.MIGRATIONS.map { it.startVersion to it.endVersion }
        assertEquals((1 until AppDatabase.VERSION).map { it to it + 1 }, steps)
    }

    private fun withConnection(block: suspend (SQLiteConnection) -> Unit) = runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        try {
            block(connection)
        } finally {
            connection.close()
        }
    }

    private fun entities(version: Int): List<JsonObject> =
        Json.parseToJsonElement(File(schemaDir, "$version.json").readText())
            .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }

    private fun createFromSchema(connection: SQLiteConnection, version: Int) {
        entities(version).forEach { entity ->
            val table = entity.getValue("tableName").jsonPrimitive.content
            connection.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray?.forEach { index ->
                connection.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
    }

    private data class Column(val type: String, val notNull: Boolean, val default: String?, val pkPosition: Int)

    private fun assertSchema(connection: SQLiteConnection, version: Int) {
        val expectedTables = entities(version).associateBy { it.getValue("tableName").jsonPrimitive.content }
        assertEquals(expectedTables.keys.sorted(), actualTables(connection), "tables of version $version")
        for ((table, entity) in expectedTables) {
            assertEquals(expectedColumns(entity), actualColumns(connection, table), "columns of $table")
            val expectedIndices = entity["indices"]?.jsonArray?.map { it.jsonObject.getValue("name").jsonPrimitive.content }.orEmpty()
            assertEquals(expectedIndices.sorted(), actualIndices(connection, table), "indices of $table")
        }
    }

    private fun expectedColumns(entity: JsonObject): Map<String, Column> {
        val pk = entity.getValue("primaryKey").jsonObject.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }
        return entity.getValue("fields").jsonArray.associate { field ->
            val f = field.jsonObject
            val name = f.getValue("columnName").jsonPrimitive.content
            name to Column(
                type = f.getValue("affinity").jsonPrimitive.content,
                notNull = f["notNull"]?.jsonPrimitive?.boolean ?: false,
                default = f["defaultValue"]?.jsonPrimitive?.content,
                pkPosition = pk.indexOf(name) + 1,
            )
        }
    }

    private fun actualTables(connection: SQLiteConnection): List<String> =
        connection.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'room_master_table'").use { row ->
            buildList { while (row.step()) add(row.getText(0)) }.sorted()
        }

    private fun actualColumns(connection: SQLiteConnection, table: String): Map<String, Column> =
        connection.prepare("PRAGMA table_info($table)").use { row ->
            buildMap {
                while (row.step()) {
                    put(row.getText(1), Column(row.getText(2), row.getLong(3) == 1L, if (row.isNull(4)) null else row.getText(4), row.getLong(5).toInt()))
                }
            }
        }

    private fun actualIndices(connection: SQLiteConnection, table: String): List<String> =
        connection.prepare("PRAGMA index_list($table)").use { row ->
            buildList { while (row.step()) if (row.getText(3) == "c") add(row.getText(1)) }.sorted()
        }
}
