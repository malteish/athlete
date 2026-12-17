package malteish.athlete.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import androidx.sqlite.SQLiteStatement
import java.time.Instant
import java.time.LocalDate
import malteish.athlete.data.ACTIVITY_ROWS_SQL
import malteish.athlete.data.ActivityRow
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.PlanKeyEntity
import malteish.athlete.data.PlanLinkEntity
import malteish.athlete.data.PlanRevisionEntity
import malteish.athlete.data.PlanRows
import malteish.athlete.data.PlanWeekEntity
import malteish.athlete.plan.ActivityRef
import malteish.athlete.plan.Catalog
import malteish.athlete.plan.ClosedWeek
import malteish.athlete.plan.CountedBy
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanWeek
import malteish.athlete.plan.Quota
import malteish.athlete.plan.QuotaCountOf
import malteish.athlete.plan.QuotaKind
import malteish.athlete.plan.QuotaTarget
import malteish.athlete.plan.StoredCount
import malteish.athlete.plan.WeekQuota
import malteish.athlete.plan.toJson
import org.junit.After
import org.junit.Test

/**
 * Full backup of the database without a phone: a database built from the exported Room schema is written into an
 * archive (also encrypted), read back with all checks, loaded into a fresh database and compared row by row.
 */
class DatabaseDumpTest {
    private val schemaDir = File("schemas/${AppDatabase::class.java.name}")
    private val tmp: File = Files.createTempDirectory("dump").toFile()

    @After
    fun cleanUp() {
        tmp.deleteRecursively()
    }

    private fun open(name: String): SQLiteConnection = BundledSQLiteDriver().open(File(tmp, name).path)

    private fun schema(version: Int) = File(schemaDir, "$version.json").readText()

    private fun createFromSchema(c: SQLiteConnection, version: Int) {
        val db = Json.parseToJsonElement(schema(version)).jsonObject.getValue("database").jsonObject
        db.getValue("entities").jsonArray.map { it.jsonObject }.forEach { e ->
            val table = e.getValue("tableName").jsonPrimitive.content
            c.execSQL(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            e["indices"]?.jsonArray?.forEach { i -> c.execSQL(i.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
        }
        db["setupQueries"]?.jsonArray?.forEach { c.execSQL(it.jsonPrimitive.content) }
        c.execSQL("PRAGMA user_version = $version")
    }

    private val sid = "0194f7a0-0000-7000-8000-000000000001"
    private val mid = "0194f7a0-0000-7000-8000-000000000002"

    private val wid = "0194f7a0-0000-7000-8000-000000000003"

    /** A small stored plan state (canonical JSON, as core:plan writes it). */
    private val PLAN_STATE = """{"plan/plan":{"name":"Winter block A","timeZone":"Europe/Berlin"}}"""

    /** The same plan with one weekly quota. */
    private val QUOTA_STATE =
        """{"plan/plan":{"name":"Winter block A","timeZone":"Europe/Berlin"},"quota/easy-run":{"kind":"endurance","order":0,"sport":"run","timesPerWeek":2,"title":"Easy run"}}"""

    private val EASY_RUN = Quota("easy-run", "Easy run", QuotaKind.ENDURANCE, 2, sport = "run")
    private val EASY_RUN_ID = "0194f7a0-0000-7000-8000-000000000012"

    /** A pinned quota as the app stores it in plan_link.target: the run was started from the quota. */
    private val QUOTA_TARGET = QuotaTarget(
        planId = "winter-a", quotaKey = "easy-run", quotaInternalId = EASY_RUN_ID, planRevision = "r4-333333333333",
        timeZone = "Europe/Berlin", quota = EASY_RUN, localDate = "2026-12-06", countedBy = CountedBy.STARTED.id, pinnedAtUtcMs = 1765100004000,
    ).toJson()

    /** A finished week as the app stores it in plan_week.content. */
    private val CLOSED_WEEK = ClosedWeek(
        "winter-a", "2026-11-23", "2026-11-29", "r4-333333333333", "Europe/Berlin", listOf(WeekQuota(EASY_RUN_ID, EASY_RUN)), 1765200000000,
    ).toJson()

    private fun fill(
        c: SQLiteConnection,
        withV4: Boolean,
        withMorning: Boolean = withV4,
        withStrength: Boolean = withMorning,
        withPlans: Boolean = withStrength,
        withTraining: Boolean = withPlans,
        withDays: Boolean = withTraining,
        withBlind: Boolean = withDays,
        withFeeling: Boolean = withBlind,
        withQuotas: Boolean = withFeeling,
        withInstallRecord: Boolean = true,
    ) {
        if (withInstallRecord) c.execSQL("INSERT INTO install_record (id, first_launch_utc_ms, launch_count) VALUES (1, 1765000000000, 17)")
        val v4cols = if (withV4) ", manual, program" else ""
        val v4vals = if (withV4) ", 0, 'walk 300; 8x(run 60; walk 90)'" else ""
        c.execSQL(
            "INSERT INTO session (id, sport, outdoor, state, start_utc_ms, end_utc_ms, time_zone, local_date, last_seq, last_persisted_utc_ms, sensor_id, sensor_name$v4cols) " +
                "VALUES ('$sid', 'RUNNING', 1, 'FINISHED', 1765000000000, 1765003600000, 'Europe/Berlin', '2026-12-06', 3, 1765003600000, NULL, 'Polar H10 \"Ä\"'$v4vals)",
        )
        c.execSQL("INSERT INTO session_event (session_id, seq, type, utc_ms, elapsed_ns, detail) VALUES ('$sid', 1, 'START', 1765000000000, 123456789012, NULL)")
        c.execSQL("INSERT INTO hr_sample (session_id, seq, utc_ms, elapsed_ns, bpm, rr_1024, contact) VALUES ('$sid', 2, 1765000001000, 1, 131, x'00ff0402', NULL)")
        c.execSQL(
            "INSERT INTO location_fix VALUES ('$sid', 3, 1765000002000, 2, 1765000002000, 52.520008, 13.404954, 34.5, NULL, 3.9, NULL, 2.75, NULL, 0.1, 'gps')",
        )
        c.execSQL("INSERT INTO raw_stream VALUES ('$sid', 'ecg', 'raw/$sid/ecg.athraw', 'athraw/1', 'sampleRateHz=130', 1, 73, 400)")
        if (withV4) {
            c.execSQL("INSERT INTO session_correction VALUES ('c1', '$sid', 'RPE', '6', 1765003700000, NULL)")
            c.execSQL("INSERT INTO session_correction VALUES ('c2', '$sid', 'DISTANCE_M', NULL, 1765003800000, 1765003900000)")
            c.execSQL("INSERT INTO setting VALUES ('interval_setup', 'warm=5;reps=8')")
        }
        if (withMorning) {
            // Synthetic morning measurement (version 5): protocol, measurement, one sample, its result, a setting.
            c.execSQL("INSERT INTO morning_protocol VALUES (1, 1765000000000, 'LYING', 'AFTER_WAKING', 'SPONTANEOUS', NULL, 60, 120)")
            c.execSQL(
                "INSERT INTO morning_measurement VALUES ('$mid', 1, 'COMPLETE', 1765090000000, 1765090060000, 1765090180000, 1765090180000, " +
                    "'Europe/Berlin', '2026-12-07', 1, 1765090180000, NULL, 'Polar H10', 'woken by alarm'" +
                    // Version 10: taken blind, the note as written blind and when, the later edit.
                    (if (withBlind) ", 'period-1', 'slept badly', 1765090300000, 1765190000000" else "") +
                    // Version 11: the feeling rating, given blind (2) and changed later (4).
                    (if (withFeeling) ", 4, 2, 1765090290000, 1765190100000" else "") + ")",
            )
            c.execSQL("INSERT INTO morning_hr_sample VALUES ('$mid', 1, 1765090061000, 5, 58, x'0004', 1)")
            c.execSQL(
                "INSERT INTO morning_result (measurement_id, correction_version, hrv_version, morning_version, computed_utc_ms, validity, " +
                    "resting_hr_valid, resting_hr_bpm, rmssd_ms, ln_rmssd, sdnn_ms, mean_nn_ms, received_count, analysed_count, corrected_count, " +
                    "missed_count, extra_count, long_count, short_count, removed_count, no_contact_count, short_segment_count, artifact_percent, " +
                    "valid_ms, longest_ms) VALUES ('$mid', 2, 1, 2, 1765090181000, 'TOO_MANY_ARTIFACTS', 1, 57.5, 61.7, 4.12, 30.1, 1043.4, " +
                    "115, 110, 7, 1, 2, 1, 1, 0, 0, 5, 10.4, 118000.0, 118000.0)",
            )
            c.execSQL("INSERT INTO setting VALUES ('morning_vibrate', 'false')")
        }
        if (withStrength) {
            // Synthetic strength workout (version 6): superset, decimal load, a withdrawn mis-confirmation, a template.
            c.execSQL("INSERT INTO strength_exercise VALUES ('local:weighted-pull-up', 'Weighted pull-up', 'bodyweight_reps', 'total', 'back', 'biceps', 'belt', 'athlete:pull-up', 'Full hang.', 1765000000000, 0)")
            c.execSQL("INSERT INTO strength_workout VALUES ('$wid', 'finished', 1765100000000, 1765103000000, 'Europe/Berlin', '2026-12-07', 'upper-a', 'Felt fine \"ok\"', 78400, 0)")
            c.execSQL("INSERT INTO strength_entry (id, workout_id, position, exercise_ref, superset_group, note) VALUES ('e1', '$wid', 0, 'athlete:bench-press', 1, 'Grip wider')")
            c.execSQL("INSERT INTO strength_entry (id, workout_id, position, exercise_ref, superset_group, note) VALUES ('e2', '$wid', 1, 'athlete:barbell-row', 1, NULL)")
            c.execSQL("INSERT INTO strength_set VALUES ('s1', '$wid', 'e1', 0, 42500, 8, NULL, NULL, 2.5, 0, 0, 0, 1765100300000, 0)")
            c.execSQL("INSERT INTO strength_set VALUES ('s2', '$wid', 'e1', 1, 42500, 8, NULL, NULL, NULL, 0, 0, 0, 1765100310000, 0)")
            c.execSQL("INSERT INTO strength_set VALUES ('s3', '$wid', 'e2', 0, 41250, 8, NULL, NULL, NULL, 0, 1, 1, 1765100400000, 0)")
            c.execSQL("INSERT INTO strength_correction VALUES ('c1', '$wid', 's2', 'withdrawn', 'true', 1765100315000, NULL)")
            c.execSQL("INSERT INTO strength_correction VALUES ('c2', '$wid', 's3', 'reps', '7', 1765103100000, 1765103200000)")
            c.execSQL("INSERT INTO strength_template VALUES ('upper-a', 'Upper A', NULL, 1765000000000, 0)")
            c.execSQL("INSERT INTO strength_template_item VALUES ('upper-a', 0, 'athlete:bench-press', 1, 3, 42500, 8, NULL, NULL, NULL)")
        }
        if (withPlans) {
            // Synthetic plan (version 7): an import, a local move, a revert; keys; a remembered document; a pinned target
            // linked to the strength workout, one revoked link; a goal with a milestone and an entry.
            c.execSQL("INSERT INTO plan_revision VALUES ('winter-a', 'r1-2c8eac3593c7', 1, NULL, '$PLAN_STATE', 'IMPORT', 'doc-1', 1765000000000)")
            c.execSQL("INSERT INTO plan_revision VALUES ('winter-a', 'r2-111111111111', 2, 'r1-2c8eac3593c7', '$PLAN_STATE', 'LOCAL', NULL, 1765000100000)")
            c.execSQL("INSERT INTO plan_revision VALUES ('winter-a', 'r3-2c8eac3593c7', 3, 'r2-111111111111', '$PLAN_STATE', 'REVERT', NULL, 1765000200000)")
            c.execSQL("INSERT INTO plan_key VALUES ('winter-a', 'plan', 'plan', '0194f7a0-0000-7000-8000-000000000010')")
            c.execSQL("INSERT INTO plan_key VALUES ('winter-a', 'session', 'strength-a2', '0194f7a0-0000-7000-8000-000000000011')")
            c.execSQL("INSERT INTO plan_document VALUES ('winter-a', 'doc-1')")
            c.execSQL("INSERT INTO plan_link (id, activity_id, activity_kind, plan_id, session_key, session_internal_id, target, created_utc_ms, revoked_utc_ms) VALUES ('l1', '$wid', 'strength', 'winter-a', 'strength-a2', '0194f7a0-0000-7000-8000-000000000011', '{\"planId\":\"winter-a\"}', 1765100000000, 1765100001000)")
            c.execSQL("INSERT INTO plan_link (id, activity_id, activity_kind, plan_id, session_key, session_internal_id, target, created_utc_ms, revoked_utc_ms) VALUES ('l2', '$wid', 'strength', 'winter-a', 'strength-a2', '0194f7a0-0000-7000-8000-000000000011', '{\"planId\":\"winter-a\"}', 1765100001000, NULL)")
            if (withQuotas) {
                // Weekly quotas (version 12): a revision with a quota, the endurance session started from it (a real
                // pinned QuotaTarget), an earlier revoked quota link, and a stored finished week.
                c.execSQL("INSERT INTO plan_revision VALUES ('winter-a', 'r4-333333333333', 4, 'r3-2c8eac3593c7', '$QUOTA_STATE', 'LOCAL', NULL, 1765000300000)")
                c.execSQL("INSERT INTO plan_key VALUES ('winter-a', 'quota', 'easy-run', '$EASY_RUN_ID')")
                c.execSQL("INSERT INTO plan_link VALUES ('l3', '$sid', 'endurance', 'winter-a', 'easy-run', '$EASY_RUN_ID', '$QUOTA_TARGET', 1765100002000, 1765100003000, 'quota')")
                c.execSQL("INSERT INTO plan_link VALUES ('l4', '$sid', 'endurance', 'winter-a', 'easy-run', '$EASY_RUN_ID', '$QUOTA_TARGET', 1765100004000, NULL, 'quota')")
                c.execSQL("INSERT INTO plan_week VALUES ('winter-a', '2026-11-23', '2026-11-29', '$CLOSED_WEEK', 1765200000000)")
            }
            c.execSQL("INSERT INTO plan_ability VALUES ('local:grip', 'Griff „stark“', 1765000000000)")
            val fallback = if (withTraining) ", NULL, NULL" else ""
            c.execSQL("INSERT INTO goal VALUES ('trail-2027', 'Trail event', 'event', 'finish', 'event', 'at_least', NULL, '2027-01-04', '2027-09-30', NULL, NULL, '2027-09-18', '50 km, 2000 m up', NULL, 0, 1765000000000$fallback)")
            c.execSQL("INSERT INTO goal_milestone VALUES ('m1', 'trail-2027', 'Run 20 minutes', '2027-03-01', 20.0, 1765200000000)")
            c.execSQL("INSERT INTO goal_entry VALUES ('e1', 'trail-2027', '2027-01-10', 12.5, 'windy', 1765200000000)")
        }
        if (withTraining) {
            // Synthetic stage-4 rows (version 8): a zone set, a rest day, a field test and a fallback goal.
            c.execSQL("INSERT INTO hr_zone_set VALUES ('z1', 'RUNNING', '2027-01-01', 1765000000000, 'THRESHOLDS', 140, 165, 50, 190, 'ENTERED', NULL, NULL, '', 0, 'Labor', 'Laufband 3 min')")
            c.execSQL("INSERT INTO rest_day VALUES ('2026-12-08', 1765200000000)")
            c.execSQL("INSERT INTO field_test VALUES ('t1', 'TALK', 1, '2026-12-09', 1765300000000, NULL, 'stages=120%3AC%2C130%3AU', 'windig')")
            c.execSQL("INSERT INTO goal VALUES ('trail-short', 'Kürzere Strecke', 'event', 'finish', 'event', 'at_least', NULL, NULL, NULL, NULL, NULL, '2027-09-18', '25 km', NULL, 0, 1765000000001, NULL, NULL)")
            c.execSQL("UPDATE goal SET fallback_key = 'trail-short' WHERE `key` = 'trail-2027'")
        }
        if (withDays) {
            // Synthetic version-9 rows: a paused day with a note, a note-only day, a benchmark in two protocol versions with results.
            c.execSQL("INSERT INTO day_entry VALUES ('2026-12-10', 'sick', 'Erkältung', 1765300000000)")
            c.execSQL("INSERT INTO day_entry VALUES ('2026-12-11', NULL, 'Knie ruhig', 1765400000000)")
            c.execSQL("INSERT INTO benchmark VALUES ('b1', 'Hängen', 's', 'higher', 'athlete:grip', 1765000000000, 0)")
            c.execSQL("INSERT INTO benchmark_version VALUES ('b1', 1, 'Stange 3 cm', NULL, 'Kreide', 'Griff löst sich', 1765000000000)")
            c.execSQL("INSERT INTO benchmark_version VALUES ('b1', 2, 'Stange 4 cm', 'beidseitig', NULL, 'Griff löst sich', 1765100000000)")
            c.execSQL("INSERT INTO benchmark_result VALUES ('r1', 'b1', 1, '2026-12-01', 41.5, NULL, 1765000000000)")
            c.execSQL("INSERT INTO benchmark_result VALUES ('r2', 'b1', 2, '2026-12-08', 35.0, 'neue Stange', 1765100000000)")
        }
    }

    /** Every row of every table, as text, for comparison. */
    private fun contents(c: SQLiteConnection): Map<String, List<String>> = DatabaseDump.tables(c).associate { t ->
        val columns = t.columns.sortedBy { it.name }
        t.name to c.prepare("SELECT ${columns.joinToString { "`${it.name}`" }} FROM `${t.name}` ORDER BY rowid").use { st ->
            buildList {
                while (st.step()) {
                    add((0 until st.getColumnCount()).joinToString("|") { i ->
                        if (st.isNull(i)) "NULL" else when (columns[i].type) {
                            "BLOB" -> st.getBlob(i).joinToString(",")
                            "REAL" -> st.getDouble(i).toString()
                            else -> st.getText(i)
                        }
                    })
                }
            }
        }
    }

    private fun backup(c: SQLiteConnection, passphrase: CharArray?): ByteArray {
        val out = ByteArrayOutputStream()
        BackupArchiveWriter(out, passphrase, iterations = 1_000).use { w ->
            val db = DatabaseDump.dump(c, w)
            w.add("raw/$sid/ecg.athraw", ByteArrayInputStream(ByteArray(400) { it.toByte() }))
            w.finish(
                Manifest(
                    createdUtcMs = 1, app = AppInfo("malteish.athlete", "test", 1), database = db,
                    codecs = mapOf("rows" to RowCodec.CODEC, "raw" to "athraw/1"), files = emptyList(),
                ),
            )
        }
        return out.toByteArray()
    }

    @Test
    fun roundTripKeepsEveryRowAndTheSchemaVersion() = runTest {
        for (passphrase in listOf(null, "long enough passphrase".toCharArray())) {
            val source = open("source.db")
            createFromSchema(source, AppDatabase.VERSION)
            fill(source, withV4 = true)
            val bytes = backup(source, passphrase)

            val extracted = File(tmp, "x").apply { deleteRecursively() }
            val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), passphrase, extractTo = extracted)
            val target = open("target.db")
            DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))

            assertEquals(contents(source), contents(target))
            assertEquals(AppDatabase.VERSION, DatabaseDump.userVersion(target))
            assertNull(DatabaseDump.referenceProblem(target))
            assertEquals(listOf("raw/$sid/ecg.athraw"), DatabaseDump.rawFileReferences(target))
            assertEquals(mapOf("raw/$sid/ecg.athraw" to 400L), DatabaseDump.rawFileLengths(target))
            assertEquals(true, File(extracted, "raw/$sid/ecg.athraw").isFile)
            source.close()
            target.close()
            File(tmp, "source.db").delete()
            File(tmp, "target.db").delete()
        }
    }

    @Test
    fun snapshotWithVacuumIntoIsComplete() = runTest {
        val source = open("live.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val snap = File(tmp, "snap.db")
        source.prepare("VACUUM INTO ?").use { it.bindText(1, snap.path); it.step() }
        val copy = open("snap.db")
        assertEquals(contents(source), contents(copy))
        assertEquals(AppDatabase.VERSION, DatabaseDump.userVersion(copy))
        source.close()
        copy.close()
    }

    @Test
    fun olderBackupIsLoadedAsIsAndMigratedSeparately() = runTest {
        val source = open("v3.db")
        createFromSchema(source, 3)
        fill(source, withV4 = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x3")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(3, summary.manifest.database.schemaVersion)

        val target = open("staged.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        assertEquals(3, DatabaseDump.userVersion(target))
        // What Room does when it opens the staged database: run the missing migrations.
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 3 }.forEach { it.migrate(target) }
        target.prepare("SELECT sensor_name, manual FROM session").use {
            it.step()
            assertEquals("Polar H10 \"Ä\"", it.getText(0))
            assertEquals(0, it.getLong(1))
        }
        source.close()
        target.close()
    }

    @Test
    fun aDatabaseMigratedOnTheDeviceRestoresAgainstTheExportedSchema() = runTest {
        // Real devices that installed an early version carry a migrated database, not one built from the schema:
        // a backup of it must match the current exported schema (tables, column names and types, paths).
        open("migrated.db").use { source ->
            createFromSchema(source, 1)
            source.execSQL("INSERT INTO install_record VALUES (1, 1765000000000)")
            AppDatabase.MIGRATIONS.forEach { it.migrate(source) }
            source.execSQL("PRAGMA user_version = ${AppDatabase.VERSION}")
            fill(source, withV4 = true, withInstallRecord = false)
            val extracted = File(tmp, "xm")
            val summary = BackupArchiveReader.read(ByteArrayInputStream(backup(source, null)), null, extractTo = extracted)
            open("migrated-target.db").use { target ->
                DatabaseDump.load(target, summary.manifest.database, extracted, schema(AppDatabase.VERSION))
                // Room updates its identity row after migration. Here the migration functions run directly.
                val before = (contents(source) - "room_master_table").mapValues { (_, rows) -> rows.sorted() }
                val after = (contents(target) - "room_master_table").mapValues { (_, rows) -> rows.sorted() }
                assertEquals(before, after)
                assertEquals(AppDatabase.VERSION, DatabaseDump.userVersion(target))
                assertNull(DatabaseDump.referenceProblem(target))
            }
        }
    }

    @Test
    fun version2RestoresWithTheTrustedSchemaAndMigratesToCurrent() = runTest {
        open("version2.db").use { source ->
            createFromSchema(source, 2)
            source.execSQL("INSERT INTO install_record VALUES (1, 1765000000000, 17)")
            val expected = contents(source)
            source.execSQL("UPDATE room_master_table SET identity_hash = 'untrusted'")
            val extracted = File(tmp, "x2")
            val archive = BackupArchiveReader.read(ByteArrayInputStream(backup(source, null)), null, extractTo = extracted)
            val info = archive.manifest.database.copy(tables = archive.manifest.database.tables.map {
                it.copy(createSql = "unused", indexSql = listOf("unused"))
            })
            open("restored2.db").use { target ->
                DatabaseDump.load(target, info, extracted, schema(2))
                assertEquals(expected, contents(target))
                assertEquals(2, DatabaseDump.userVersion(target))
                AppDatabase.MIGRATIONS.filter { it.startVersion >= 2 }.forEach { it.migrate(target) }
                assertEquals(expected.getValue("install_record"), contents(target).getValue("install_record"))
                assertEquals(emptyList(), contents(target).getValue("goal"))
            }
        }
    }

    @Test
    fun refusesAManifestThatOmitsAnApplicationTable() = runTest {
        open("missing.db").use { target ->
            val incomplete = DatabaseInfo(AppDatabase.VERSION, emptyList())
            val e = assertFailsWith<BackupException> { DatabaseDump.load(target, incomplete, tmp, schema(AppDatabase.VERSION)) }
            assertEquals(BackupException.Kind.CORRUPT, e.kind)
            assertEquals(emptyList(), DatabaseDump.tables(target))
        }
    }

    @Test
    fun version4BackupIsMigratedToTheMorningTables() = runTest {
        val source = open("v4.db")
        createFromSchema(source, 4)
        fill(source, withV4 = true, withMorning = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x4")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(4, summary.manifest.database.schemaVersion)
        assertEquals(false, summary.manifest.database.tables.any { it.name.startsWith("morning_") })

        val target = open("staged4.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        assertNull(DatabaseDump.referenceProblem(target))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 4 }.forEach { it.migrate(target) }
        target.prepare("SELECT COUNT(*) FROM morning_measurement").use {
            it.step()
            assertEquals(0, it.getLong(0))
        }
        target.prepare("SELECT value FROM setting WHERE `key` = 'interval_setup'").use {
            it.step()
            assertEquals("warm=5;reps=8", it.getText(0))
        }
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun version5BackupIsMigratedToTheStrengthTables() = runTest {
        val source = open("v5.db")
        createFromSchema(source, 5)
        fill(source, withV4 = true, withMorning = true, withStrength = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x5")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(5, summary.manifest.database.schemaVersion)
        assertEquals(false, summary.manifest.database.tables.any { it.name.startsWith("strength_") })

        val target = open("staged5.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 5 }.forEach { it.migrate(target) }
        target.prepare("SELECT COUNT(*) FROM strength_workout").use {
            it.step()
            assertEquals(0, it.getLong(0))
        }
        target.prepare("SELECT note FROM morning_measurement").use {
            it.step()
            assertEquals("woken by alarm", it.getText(0))
        }
        assertNull(DatabaseDump.referenceProblem(target))
        // After the migration the restored database takes strength rows.
        target.execSQL("INSERT INTO strength_workout VALUES ('$wid', 'active', 1765100000000, NULL, 'Europe/Berlin', '2026-12-07', NULL, NULL, NULL, 0)")
        target.execSQL("INSERT INTO strength_entry (id, workout_id, position, exercise_ref, superset_group, note) VALUES ('e1', '$wid', 0, 'athlete:squat', NULL, NULL)")
        target.execSQL("INSERT INTO strength_set VALUES ('s1', '$wid', 'e1', 0, 62500, 5, NULL, NULL, NULL, 0, 0, 0, 1765100300000, 0)")
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun version6BackupIsMigratedToThePlanTables() = runTest {
        val source = open("v6.db")
        createFromSchema(source, 6)
        fill(source, withV4 = true, withPlans = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x6")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(6, summary.manifest.database.schemaVersion)
        assertEquals(false, summary.manifest.database.tables.any { it.name.startsWith("plan_") || it.name.startsWith("goal") })

        val target = open("staged6.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 6 }.forEach { it.migrate(target) }
        target.prepare("SELECT COUNT(*) FROM plan_revision").use {
            it.step()
            assertEquals(0, it.getLong(0))
        }
        target.prepare("SELECT note FROM strength_workout").use {
            it.step()
            assertEquals("Felt fine \"ok\"", it.getText(0))
        }
        assertNull(DatabaseDump.referenceProblem(target))
        // After the migration the restored database takes plan rows.
        target.execSQL("INSERT INTO plan_revision VALUES ('p', 'r1-000000000000', 1, NULL, '{}', 'LOCAL', NULL, 1)")
        target.execSQL("INSERT INTO plan_link (id, activity_id, activity_kind, plan_id, session_key, session_internal_id, target, created_utc_ms, revoked_utc_ms) VALUES ('l', '$wid', 'strength', 'p', 'k', 'i', '{}', 1, NULL)")
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun version7BackupIsMigratedToTheTrainingTables() = runTest {
        val source = open("v7.db")
        createFromSchema(source, 7)
        fill(source, withV4 = true, withTraining = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x7")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(7, summary.manifest.database.schemaVersion)
        assertEquals(false, summary.manifest.database.tables.any { it.name in setOf("hr_zone_set", "rest_day", "field_test") })

        val target = open("staged7.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 7 }.forEach { it.migrate(target) }
        target.prepare("SELECT COUNT(*) FROM hr_zone_set").use {
            it.step()
            assertEquals(0, it.getLong(0))
        }
        target.prepare("SELECT title, fallback_key FROM goal WHERE `key` = 'trail-2027'").use {
            it.step()
            assertEquals("Trail event", it.getText(0))
            assertEquals(true, it.isNull(1))
        }
        assertNull(DatabaseDump.referenceProblem(target))
        target.execSQL("INSERT INTO field_test VALUES ('t', 'COOPER', 1, '2027-01-01', 1, '$sid', 'distance_m=2800', NULL)")
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun version8BackupIsMigratedToTheDayAndBenchmarkTables() = runTest {
        val source = open("v8.db")
        createFromSchema(source, 8)
        fill(source, withV4 = true, withDays = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x8")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(8, summary.manifest.database.schemaVersion)
        assertEquals(false, summary.manifest.database.tables.any { it.name in setOf("day_entry", "benchmark", "benchmark_version", "benchmark_result") })

        val target = open("staged8.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 8 }.forEach { it.migrate(target) }
        target.prepare("SELECT (SELECT COUNT(*) FROM day_entry) + (SELECT COUNT(*) FROM benchmark), (SELECT COUNT(*) FROM rest_day), (SELECT COUNT(*) FROM hr_zone_set)").use {
            it.step()
            assertEquals(0, it.getLong(0))
            assertEquals(1, it.getLong(1))
            assertEquals(1, it.getLong(2))
        }
        assertNull(DatabaseDump.referenceProblem(target))
        target.execSQL("INSERT INTO benchmark_result VALUES ('r', 'nope', 1, '2027-01-01', 1.0, NULL, 1)")
        assertNotNull(DatabaseDump.referenceProblem(target), "a result must name an existing benchmark version")
        source.close()
        target.close()
    }

    @Test
    fun version9BackupIsMigratedToBlindMode() = runTest {
        val source = open("v9.db")
        createFromSchema(source, 9)
        fill(source, withV4 = true, withBlind = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x9")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(9, summary.manifest.database.schemaVersion)

        val target = open("staged9.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 9 }.forEach { it.migrate(target) }
        target.prepare("SELECT note, blind_period, blind_note FROM morning_measurement").use {
            check(it.step())
            assertEquals("woken by alarm", it.getText(0))
            check(it.isNull(1) && it.isNull(2))
        }
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun version10BackupIsMigratedWithoutRatings() = runTest {
        val source = open("v10.db")
        createFromSchema(source, 10)
        fill(source, withV4 = true, withFeeling = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x10")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(10, summary.manifest.database.schemaVersion)

        val target = open("staged10.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 10 }.forEach { it.migrate(target) }
        target.prepare("SELECT blind_note, feeling, blind_feeling, blind_feeling_utc_ms, feeling_edited_utc_ms FROM morning_measurement").use {
            check(it.step())
            assertEquals("slept badly", it.getText(0))
            check((1..4).all { i -> it.isNull(i) })
        }
        target.prepare("SELECT COUNT(*), SUM(target_type = 'session') FROM plan_link").use {
            check(it.step())
            assertEquals(2, it.getLong(0))
            assertEquals(2, it.getLong(1), "links from before weekly quotas are links to sessions")
        }
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun quotaLinksSurviveTheRoundTripUnchanged() = runTest {
        val source = open("quota.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val bytes = backup(source, null)
        val extracted = File(tmp, "xq")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        val target = open("quota-target.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        assertEquals(contents(source), contents(target))
        target.prepare("SELECT id, target_type, revoked_utc_ms IS NULL FROM plan_link ORDER BY rowid").use {
            val rows = buildList { while (it.step()) add(Triple(it.getText(0), it.getText(1), it.getLong(2) == 1L)) }
            assertEquals(
                listOf(Triple("l1", "session", false), Triple("l2", "session", true), Triple("l3", "quota", false), Triple("l4", "quota", true)),
                rows,
            )
        }
        target.prepare("SELECT state FROM plan_revision WHERE id = 'r4-333333333333'").use {
            check(it.step())
            assertEquals(QUOTA_STATE, it.getText(0))
        }
        assertNull(DatabaseDump.referenceProblem(target))

        // The restored rows mean the same to the app: the run counts for the quota it was started from, in its week,
        // and the stored finished week still asks for what it asked for.
        val d = planData(target, Instant.parse("2026-12-20T12:00:00Z").toEpochMilli())
        assertEquals(QuotaCountOf("winter-a", "easy-run", EASY_RUN, CountedBy.STARTED), d.quotaCount("endurance", sid))
        val week = d.weekOf("winter-a", LocalDate.parse("2026-12-06"))
        assertEquals(PlanWeek(LocalDate.parse("2026-11-30"), LocalDate.parse("2026-12-06")), week)
        val row = d.tracker.weeklyBalance("winter-a", week, emptySet(), d.quotas).quotas.single()
        assertEquals(Triple("easy-run", 2, listOf(ActivityRef("endurance", sid))), Triple(row.quotaKey, row.times, row.counted.map { it.activity }))
        val stored = d.tracker.weeklyBalance("winter-a", LocalDate.parse("2026-11-25"), emptySet()).quotas.single()
        assertEquals(Triple("easy-run", 2, 0), Triple(stored.quotaKey, stored.times, stored.count))
        assertEquals(listOf(PlanWeek(LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-29"))), d.quotas.closedWeeks("winter-a").map { it.week })
        source.close()
        target.close()
    }

    /** The app's plan data over the rows of [c], read with the same queries the DAO uses. */
    private fun planData(c: SQLiteConnection, now: Long): PlanData {
        fun <T> rows(sql: String, map: (SQLiteStatement) -> T): List<T> = c.prepare(sql).use { st -> buildList { while (st.step()) add(map(st)) } }
        fun SQLiteStatement.text(i: Int): String? = if (isNull(i)) null else getText(i)
        val revisions = rows("SELECT plan_id, id, number, parent_id, state, source, document_identity, created_utc_ms FROM plan_revision ORDER BY plan_id, number") {
            PlanRevisionEntity(it.getText(0), it.getText(1), it.getLong(2).toInt(), it.text(3), it.getText(4), it.getText(5), it.text(6), it.getLong(7))
        }
        val keys = rows("SELECT plan_id, kind, `key`, internal_id FROM plan_key") { PlanKeyEntity(it.getText(0), it.getText(1), it.getText(2), it.getText(3)) }
        val links = rows("SELECT id, activity_id, activity_kind, plan_id, session_key, session_internal_id, target, created_utc_ms, revoked_utc_ms, target_type FROM plan_link ORDER BY rowid") {
            PlanLinkEntity(
                it.getText(0), it.getText(1), it.getText(2), it.getText(3), it.getText(4), it.getText(5), it.getText(6), it.getLong(7),
                if (it.isNull(8)) null else it.getLong(8), it.getText(9),
            )
        }
        val weeks = rows("SELECT plan_id, start_date, end_date, content, closed_utc_ms FROM plan_week") { PlanWeekEntity(it.getText(0), it.getText(1), it.getText(2), it.getText(3), it.getLong(4)) }
        val activities = rows(ACTIVITY_ROWS_SQL) { ActivityRow(it.getText(0), it.getText(1), it.getText(2), it.text(3), it.text(4), it.getLong(5), it.getLong(6) == 1L) }
        return PlanData(PlanRows(revisions, keys, links = links, weeks = weeks), activities, Catalog(), now)
    }

    @Test
    fun aBackupWithInconsistentWeeksOrLinksIsRefused() = runTest {
        // Review 3, finding 9: every stored week and plan link is checked against its row and the workouts.
        val tampers = listOf(
            "content belongs to another week" to "UPDATE plan_week SET start_date = '2026-11-24'",
            "overlapping weeks" to "INSERT INTO plan_week VALUES ('winter-a', '2026-11-26', '2026-12-02', '${CLOSED_WEEK.replace("2026-11-23", "2026-11-26").replace("2026-11-29", "2026-12-02")}', 1)",
            "content cannot be read" to "UPDATE plan_week SET content = '{'",
            "rows without workout" to "INSERT INTO plan_link VALUES ('l9', 'gone', 'strength', 'winter-a', 'easy-run', '$EASY_RUN_ID', '$QUOTA_TARGET', 1, NULL, 'quota')",
            "more than one link in force" to "INSERT INTO plan_link VALUES ('l9', '$sid', 'endurance', 'winter-a', 'easy-run', '$EASY_RUN_ID', '$QUOTA_TARGET', 1, NULL, 'quota')",
        )
        val clean = open("clean.db")
        createFromSchema(clean, AppDatabase.VERSION)
        fill(clean, withV4 = true)
        assertNull(DatabaseDump.referenceProblem(clean))
        clean.close()
        for ((i, tamper) in tampers.withIndex()) {
            val (expected, sql) = tamper
            val c = open("tampered-$i.db")
            createFromSchema(c, AppDatabase.VERSION)
            fill(c, withV4 = true)
            c.execSQL(sql)
            val problem = DatabaseDump.referenceProblem(c)
            assertNotNull(problem, expected)
            kotlin.test.assertContains(problem, expected)
            c.close()
        }
    }

    /** The stored week of 23 to 29 November of [planId], counting [id] (endurance) for the easy run. */
    private fun counting(planId: String, id: String) = ClosedWeek(
        planId, "2026-11-23", "2026-11-29", "r4-333333333333", "Europe/Berlin", listOf(WeekQuota(EASY_RUN_ID, EASY_RUN)), 1765200000000,
        counts = listOf(StoredCount("endurance", id, "2026-11-24", EASY_RUN_ID, CountedBy.AUTOMATIC.id)),
    ).toJson()

    @Test
    fun storedWeeksAreCheckedAcrossRecordsAndAgainstTheWorkouts() = runTest {
        // Review 4, finding 7: a workout is claimed by at most one stored week of any plan, and only a finished workout
        // that exists. The backup runs the same check (restoreProblem) before it writes and reports anything.
        val tampers = listOf(
            "does not exist or is not finished" to listOf("UPDATE plan_week SET content = '${counting("winter-a", "gone")}'"),
            "does not exist or is not finished" to listOf(
                "UPDATE plan_week SET content = '${counting("winter-a", sid)}'",
                "UPDATE session SET state = 'RECORDING' WHERE id = '$sid'",
            ),
            "is counted here and in" to listOf(
                "UPDATE plan_week SET content = '${counting("winter-a", sid)}'",
                "INSERT INTO plan_revision VALUES ('plan-b', 'rb-1', 1, NULL, '$QUOTA_STATE', 'IMPORT', NULL, 1765000300000)",
                "INSERT INTO plan_week VALUES ('plan-b', '2026-11-23', '2026-11-29', '${counting("plan-b", sid)}', 1)",
            ),
        )
        val clean = open("clean-cross.db")
        createFromSchema(clean, AppDatabase.VERSION)
        fill(clean, withV4 = true)
        clean.execSQL("UPDATE plan_week SET content = '${counting("winter-a", sid)}'")
        assertNull(DatabaseDump.referenceProblem(clean), "one record counting a finished workout is fine")
        clean.close()
        for ((i, tamper) in tampers.withIndex()) {
            val (expected, sqls) = tamper
            val c = open("cross-$i.db")
            createFromSchema(c, AppDatabase.VERSION)
            fill(c, withV4 = true)
            sqls.forEach(c::execSQL)
            val problem = DatabaseDump.restoreProblem(c, DatabaseDump.rawFileReferences(c).toSet())
            assertNotNull(problem, expected)
            kotlin.test.assertContains(problem, expected)
            c.close()
        }
    }

    @Test
    fun version11BackupIsMigratedToQuotaLinks() = runTest {
        val source = open("v11.db")
        createFromSchema(source, 11)
        fill(source, withV4 = true, withQuotas = false)
        val bytes = backup(source, null)
        val extracted = File(tmp, "x11")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        assertEquals(11, summary.manifest.database.schemaVersion)

        val target = open("staged11.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        AppDatabase.MIGRATIONS.filter { it.startVersion >= 11 }.forEach { it.migrate(target) }
        target.prepare("SELECT COUNT(*), SUM(target_type = 'session') FROM plan_link").use {
            check(it.step())
            assertEquals(2, it.getLong(0))
            assertEquals(2, it.getLong(1), "links from before weekly quotas are links to sessions")
        }
        assertNull(DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    /**
     * A backup as v0.5–v0.7.1 wrote it (schema 11, with the legacy blind-mode columns filled) restores unchanged: the
     * current note and rating, which the app shows, are intact, and the legacy columns are kept as they were.
     */
    @Test
    fun notesAndRatingsOfAV071BackupSurviveTheRoundTripUnchanged() = runTest {
        val source = open("blind.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val bytes = backup(source, null)
        val extracted = File(tmp, "xb")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        val target = open("blind-target.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        target.prepare("SELECT note, blind_period, blind_note, blind_note_utc_ms, note_edited_utc_ms FROM morning_measurement").use {
            check(it.step())
            assertEquals("woken by alarm", it.getText(0))
            assertEquals("period-1", it.getText(1))
            assertEquals("slept badly", it.getText(2))
            assertEquals(1765090300000, it.getLong(3))
            assertEquals(1765190000000, it.getLong(4))
        }
        // The feeling rating likewise.
        target.prepare("SELECT feeling, blind_feeling, blind_feeling_utc_ms, feeling_edited_utc_ms FROM morning_measurement").use {
            check(it.step())
            assertEquals(4, it.getLong(0))
            assertEquals(2, it.getLong(1))
            assertEquals(1765090290000, it.getLong(2))
            assertEquals(1765190100000, it.getLong(3))
        }
        source.close()
        target.close()
    }

    @Test
    fun aBackupWithAFeelingRatingOutsideTheScaleIsRefused() = runTest {
        val source = open("feeling-src.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val bytes = backup(source, null)
        source.close()
        // Each case edits one value in the extracted rows file, as a hand-edited or broken backup would have it.
        val cases = listOf(
            "\"feeling\":4" to "\"feeling\":6",
            "\"feeling\":4" to "\"feeling\":0",
            "\"feeling\":4" to "\"feeling\":\"3\"",
            "\"feeling\":4" to "\"feeling\":2.5",
            "\"blind_feeling\":2" to "\"blind_feeling\":6",
            "\"blind_feeling\":2" to "\"blind_feeling\":0",
            "\"blind_feeling\":2" to "\"blind_feeling\":\"3\"",
            "\"blind_feeling\":2" to "\"blind_feeling\":2.5",
            // 5.0000000000000001 and 2.0000000000000001: must not be rounded into the scale.
            "\"feeling\":4" to "\"feeling\":50000000000000001e-16",
            "\"blind_feeling\":2" to "\"blind_feeling\":20000000000000001e-16",
        )
        for ((i, case) in cases.withIndex()) {
            val (from, to) = case
            val extracted = File(tmp, "xf$i")
            val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
            val file = File(extracted, summary.manifest.database.tables.first { it.name == "morning_measurement" }.file)
            val text = file.readText()
            check(from in text) { "fixture lacks $from" }
            file.writeText(text.replace(from, to))
            val target = open("feeling-target-$i.db")
            // Refused while loading (not a JSON number) or by the check that follows it, as the restore runs both.
            val refused = runCatching {
                DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
                DatabaseDump.referenceProblem(target)?.let { throw BackupException(BackupException.Kind.CORRUPT, it) }
            }.exceptionOrNull()
            assertEquals(BackupException.Kind.CORRUPT, (refused as? BackupException)?.kind, "$to must be refused")
            target.close()
        }
        // Unchanged, the same backup restores.
        val extracted = File(tmp, "xf-ok")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        val target = open("feeling-target-ok.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        assertNull(DatabaseDump.referenceProblem(target))
        target.close()
    }

    @Test
    fun dayAndBenchmarkRowsSurviveTheRoundTripUnchanged() = runTest {
        val source = open("days.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val bytes = backup(source, null)
        val extracted = File(tmp, "xd")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        val target = open("days-target.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        val tables = listOf("day_entry", "benchmark", "benchmark_version", "benchmark_result")
        val before = contents(source).filterKeys { it in tables }
        assertEquals(tables.sorted(), before.keys.sorted())
        assertEquals(before, contents(target).filterKeys { it in tables })
        assertNull(DatabaseDump.referenceProblem(target))
        target.execSQL("DELETE FROM benchmark_version WHERE benchmark_id = 'b1' AND version = 1")
        assertEquals("benchmark_result: 1 rows without their benchmark version", DatabaseDump.referenceProblem(target))
        target.execSQL("DELETE FROM benchmark_version WHERE benchmark_id = 'b1'")
        assertEquals("benchmark: 1 rows without a protocol version", DatabaseDump.referenceProblem(target))
        source.close()
        target.close()
    }

    @Test
    fun trainingRowsSurviveTheRoundTripUnchanged() = runTest {
        val source = open("training.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val bytes = backup(source, null)
        val extracted = File(tmp, "xt")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        val target = open("training-target.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        val tables = listOf("hr_zone_set", "rest_day", "field_test", "goal")
        val before = contents(source).filterKeys { it in tables }
        assertEquals(tables.sorted(), before.keys.sorted())
        assertEquals(before, contents(target).filterKeys { it in tables })
        source.close()
        target.close()
    }

    @Test
    fun trainingReferencesDistinguishDeletedProvenanceFromInvalidFallbacks() = runTest {
        open("training-references.db").use { db ->
            createFromSchema(db, AppDatabase.VERSION)
            fill(db, withV4 = true)
            db.execSQL("UPDATE field_test SET source_session_id = 'deleted-session'")
            assertNull(DatabaseDump.referenceProblem(db))

            db.execSQL("UPDATE goal SET fallback_key = 'missing' WHERE `key` = 'trail-2027'")
            assertNotNull(DatabaseDump.referenceProblem(db), "a fallback must name an existing goal")
            db.execSQL("UPDATE goal SET fallback_key = 'trail-short' WHERE `key` = 'trail-2027'")
            db.execSQL("UPDATE goal SET fallback_key = 'trail-2027' WHERE `key` = 'trail-short'")
            assertNotNull(DatabaseDump.referenceProblem(db), "a fallback chain must be acyclic")
        }
    }

    @Test
    fun planRowsSurviveTheRoundTripUnchanged() = runTest {
        val source = open("plans.db")
        createFromSchema(source, AppDatabase.VERSION)
        fill(source, withV4 = true)
        val bytes = backup(source, "long enough passphrase".toCharArray())
        val extracted = File(tmp, "xp")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), "long enough passphrase".toCharArray(), extractTo = extracted)
        val target = open("plans-target.db")
        DatabaseDump.load(target, summary.manifest.database, extracted, schema(summary.manifest.database.schemaVersion))
        val tables = listOf("plan_revision", "plan_key", "plan_document", "plan_link", "plan_ability", "goal", "goal_milestone", "goal_entry")
        val before = contents(source).filterKeys { it in tables }
        assertEquals(tables.sorted(), before.keys.sorted())
        assertEquals(before, contents(target).filterKeys { it in tables })
        // The stored state is byte for byte what was written, so its checksum still matches the revision ID.
        target.prepare("SELECT state FROM plan_revision WHERE id = 'r1-2c8eac3593c7'").use {
            it.step()
            assertEquals(PLAN_STATE, it.getText(0))
        }
        source.close()
        target.close()
    }

    @Test
    fun orphanPlanAndGoalRowsAreFound() = runTest {
        val c = open("orphan-plan.db")
        createFromSchema(c, AppDatabase.VERSION)
        fill(c, withV4 = true)
        assertNull(DatabaseDump.referenceProblem(c))
        c.execSQL("INSERT INTO plan_key VALUES ('missing', 'session', 'x', 'y')")
        assertNotNull(DatabaseDump.referenceProblem(c), "keys need their plan")
        c.execSQL("DELETE FROM plan_key WHERE plan_id = 'missing'")
        c.execSQL("INSERT INTO plan_revision VALUES ('winter-a', 'r9-000000000000', 9, 'r8-gone', '{}', 'LOCAL', NULL, 1)")
        assertNotNull(DatabaseDump.referenceProblem(c), "a revision needs its parent")
        c.execSQL("DELETE FROM plan_revision WHERE id = 'r9-000000000000'")
        c.execSQL("INSERT INTO goal_entry VALUES ('ex', 'missing', '2027-01-01', 1.0, NULL, 1)")
        assertNotNull(DatabaseDump.referenceProblem(c), "an entry needs its goal")
        c.close()
    }

    @Test
    fun orphanStrengthRowsAreFound() = runTest {
        val c = open("orphan-strength.db")
        createFromSchema(c, AppDatabase.VERSION)
        fill(c, withV4 = true)
        assertNull(DatabaseDump.referenceProblem(c))
        c.execSQL("INSERT INTO strength_set VALUES ('sx', '$wid', 'missing', 0, 1000, 1, NULL, NULL, NULL, 0, 0, 0, 1, 0)")
        assertNotNull(DatabaseDump.referenceProblem(c), "a set needs its exercise entry")
        c.execSQL("DELETE FROM strength_set WHERE id = 'sx'")
        c.execSQL("INSERT INTO strength_correction VALUES ('cx', 'missing', 's1', 'reps', '1', 1, NULL)")
        assertNotNull(DatabaseDump.referenceProblem(c), "a correction needs its workout")
        c.close()
    }

    @Test
    fun orphanMorningRowsAreFound() = runTest {
        val c = open("orphan-morning.db")
        createFromSchema(c, AppDatabase.VERSION)
        fill(c, withV4 = true)
        assertNull(DatabaseDump.referenceProblem(c))
        c.execSQL("INSERT INTO morning_hr_sample VALUES ('missing', 1, 1, 1, 60, NULL, NULL)")
        assertNotNull(DatabaseDump.referenceProblem(c))
        c.execSQL("DELETE FROM morning_hr_sample WHERE measurement_id = 'missing'")
        c.execSQL("DELETE FROM morning_protocol")
        assertNotNull(DatabaseDump.referenceProblem(c), "a measurement needs its protocol")
        c.close()
    }

    @Test
    fun orphanRowsAndRowCountMismatchAreFound() = runTest {
        val c = open("orphan.db")
        createFromSchema(c, AppDatabase.VERSION)
        fill(c, withV4 = true)
        c.execSQL("INSERT INTO hr_sample (session_id, seq, utc_ms, elapsed_ns, bpm, rr_1024, contact) VALUES ('missing', 1, 1, 1, 80, NULL, NULL)")
        assertNotNull(DatabaseDump.referenceProblem(c))

        val bytes = backup(c, null)
        val extracted = File(tmp, "xo")
        val summary = BackupArchiveReader.read(ByteArrayInputStream(bytes), null, extractTo = extracted)
        val lying = summary.manifest.database.copy(
            tables = summary.manifest.database.tables.map { if (it.name == "hr_sample") it.copy(rows = 99) else it },
        )
        val target = open("lying.db")
        val e = assertFailsWith<BackupException> { DatabaseDump.load(target, lying, extracted, schema(lying.schemaVersion)) }
        assertEquals(BackupException.Kind.CORRUPT, e.kind)
        // The failed load leaves no half-filled tables behind.
        assertEquals(emptyList(), DatabaseDump.tables(target).map { it.name })
        c.close()
        target.close()
    }
}
