package malteish.athlete.backup

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns a database into `jsonl/1` table files and back, table by table, without knowing the entities: what is
 * in the database is what is in the backup. Restore uses the app's exported schema and Room identity for the
 * recorded version, so Room can apply the same migrations as it would to an older on-device database.
 */
object DatabaseDump {
    private val tableName = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")

    fun userVersion(connection: SQLiteConnection): Int =
        connection.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else 0 }

    /** Tables of the database with their statements and columns; rows are counted while dumping. */
    fun tables(connection: SQLiteConnection): List<TableInfo> {
        val tables = connection.prepare(
            "SELECT name, sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata' ORDER BY name",
        ).use { st -> buildList { while (st.step()) add(st.getText(0) to st.getText(1)) } }
        return tables.map { (name, sql) ->
            require(tableName.matches(name)) { "unexpected table name" }
            val indices = connection.prepare("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL ORDER BY name").use { st ->
                st.bindText(1, name)
                buildList { while (st.step()) add(st.getText(0)) }
            }
            val columns = connection.prepare("PRAGMA table_info(`$name`)").use { st ->
                buildList { while (st.step()) add(ColumnInfo(st.getText(1), st.getText(2))) }
            }
            TableInfo(name, sql, indices, columns, rows = 0, file = ArchivePaths.table(name.lowercase()))
        }
    }

    /** Writes every table into [writer]; returns the database part of the manifest. */
    fun dump(connection: SQLiteConnection, writer: BackupArchiveWriter): DatabaseInfo {
        val version = userVersion(connection)
        val tables = tables(connection).map { t ->
            var rows = 0L
            writer.write(t.file) { out ->
                connection.prepare("SELECT ${t.columns.joinToString { "`${it.name}`" }} FROM `${t.name}` ORDER BY rowid").use { st ->
                    while (st.step()) {
                        out.write(RowCodec.encode(t.columns, t.columns.indices.map { st.value(it) }).toByteArray(Charsets.UTF_8))
                        out.write('\n'.code)
                        rows++
                    }
                }
            }
            t.copy(rows = rows)
        }
        return DatabaseInfo(version, tables)
    }

    private fun SQLiteStatement.value(i: Int): SqlValue = when (getColumnType(i)) {
        SQLITE_DATA_NULL -> SqlValue.Null
        SQLITE_DATA_INTEGER -> SqlValue.Integer(getLong(i))
        SQLITE_DATA_FLOAT -> SqlValue.Real(getDouble(i))
        SQLITE_DATA_BLOB -> SqlValue.Blob(getBlob(i))
        else -> SqlValue.Text(getText(i))
    }

    /**
     * Builds the database from the app's exported [schema] and fills it from the table files below [dir], in one
     * transaction. The backup must match the expected tables, columns, and paths. Room's identity comes from the app.
     */
    fun load(connection: SQLiteConnection, database: DatabaseInfo, dir: File, schema: String) {
        val exported = Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject
        check(exported.getValue("version").jsonPrimitive.content.toInt() == database.schemaVersion)
        connection.execSQL("BEGIN IMMEDIATE")
        try {
            for (element in exported.getValue("entities").jsonArray) {
                val entity = element.jsonObject
                val name = entity.getValue("tableName").jsonPrimitive.content
                connection.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                entity["indices"]?.jsonArray?.forEach { index ->
                    connection.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                }
            }
            exported.getValue("setupQueries").jsonArray.forEach { connection.execSQL(it.jsonPrimitive.content) }
            val expected = tables(connection).associateBy { it.name }
            val supplied = database.tables.map { it.name }.toSet()
            if (supplied.size != database.tables.size || supplied - "room_master_table" != expected.keys - "room_master_table") {
                throw BackupException(BackupException.Kind.CORRUPT, "tables do not match schema ${database.schemaVersion}")
            }
            for (t in database.tables) {
                val table = expected.getValue(t.name)
                if (t.file != table.file || t.columns.size != table.columns.size || t.columns.toSet() != table.columns.toSet()) {
                    throw BackupException(BackupException.Kind.CORRUPT, "columns or path do not match for ${t.name}")
                }
                if (t.name == "room_master_table") continue
                val insert = "INSERT INTO `${table.name}` (${table.columns.joinToString { "`${it.name}`" }}) VALUES (${table.columns.joinToString { "?" }})"
                var rows = 0L
                connection.prepare(insert).use { st ->
                    File(dir, table.file).bufferedReader(Charsets.UTF_8).useLines { lines ->
                        for (line in lines) {
                            if (line.isEmpty()) continue
                            val values = RowCodec.decode(table.columns, line)
                            values.forEachIndexed { i, v ->
                                when (v) {
                                    SqlValue.Null -> st.bindNull(i + 1)
                                    is SqlValue.Integer -> st.bindLong(i + 1, v.value)
                                    is SqlValue.Real -> st.bindDouble(i + 1, v.value)
                                    is SqlValue.Text -> st.bindText(i + 1, v.value)
                                    is SqlValue.Blob -> st.bindBlob(i + 1, v.value)
                                }
                            }
                            st.step()
                            st.reset()
                            st.clearBindings()
                            rows++
                        }
                    }
                }
                if (rows != t.rows) throw BackupException(BackupException.Kind.CORRUPT, "${t.name}: $rows rows, manifest says ${t.rows}")
            }
            connection.execSQL("PRAGMA user_version = ${database.schemaVersion}")
            connection.execSQL("COMMIT")
        } catch (e: Throwable) {
            runCatching { connection.execSQL("ROLLBACK") }
            throw e
        }
    }

    /**
     * Checks references (spec 4, Wiederherstellung 1): every row that belongs to a session points to an existing
     * session, every row that belongs to a morning measurement to an existing measurement, and every measurement to
     * an existing protocol version; and that feeling ratings are within their scale. Returns a description of the
     * first problem, or null.
     */
    /**
     * Stored plan weeks and plan links of version 12: every week's content is a readable week of its own row (same plan,
     * start and end, at most seven days, its counts, dated sessions and paused days inside it), weeks of one plan do not
     * overlap, every link points at an existing workout of its kind, and a workout has at most one link in force. Across
     * all stored weeks of all plans, a workout is claimed at most once (a quota count or a completed dated session), and
     * only by a finished workout that exists.
     */
    private fun planWeekProblem(connection: SQLiteConnection, names: Set<String>, count: (String) -> Long): String? {
        val overlaps = count(
            "SELECT COUNT(*) FROM plan_week a JOIN plan_week b ON a.plan_id = b.plan_id AND a.start_date < b.start_date AND b.start_date <= a.end_date",
        )
        if (overlaps > 0) return "plan_week: $overlaps overlapping weeks"
        fun ids(sql: String): Set<String> = connection.prepare(sql).use { st -> buildSet { while (st.step()) add(st.getText(0)) } }
        val finished = mapOf(
            malteish.athlete.plan.ACTIVITY_ENDURANCE to if ("session" in names) ids("SELECT id FROM session WHERE state = 'FINISHED'") else emptySet(),
            malteish.athlete.plan.ACTIVITY_STRENGTH to if ("strength_workout" in names) ids("SELECT id FROM strength_workout WHERE state = 'finished'") else emptySet(),
        )
        val claimed = HashMap<malteish.athlete.plan.ActivityRef, String>()
        connection.prepare("SELECT plan_id, start_date, end_date, content FROM plan_week").use { st ->
            while (st.step()) {
                val key = "${st.getText(0)}/${st.getText(1)}"
                val week = runCatching { malteish.athlete.plan.closedWeekFromJson(st.getText(3)) }.getOrNull()
                    ?: return "plan_week $key: content cannot be read"
                val range = runCatching { week.week }.getOrNull() ?: return "plan_week $key: invalid dates"
                if (week.planId != st.getText(0) || week.start != st.getText(1) || week.end != st.getText(2)) return "plan_week $key: content belongs to another week"
                if (range.end.isBefore(range.start) || range.days.size > 7) return "plan_week $key: not a week"
                val dates = week.counts.map { it.localDate } + week.pausedDays
                if (dates.any { d -> runCatching { java.time.LocalDate.parse(d) }.getOrNull()?.let { it !in range } != false }) return "plan_week $key: a date outside the week"
                val quotas = (week.quotas + week.notOwed).map { it.internalId }.toSet()
                if (week.counts.any { it.quotaInternalId !in quotas }) return "plan_week $key: a workout counted for an unknown quota"
                if (week.counts.map { it.activity }.toSet().size != week.counts.size) return "plan_week $key: a workout counted twice"
                if (week.sessions.any { s -> runCatching { java.time.LocalDate.parse(s.localDate) }.getOrNull()?.let { it !in range } != false }) {
                    return "plan_week $key: a dated session outside the week"
                }
                val claims = week.counts.map { it.activity } + week.sessions.mapNotNull { it.done }
                for (a in claims) {
                    if (a.id !in finished[a.kind].orEmpty()) return "plan_week $key: counts a workout that does not exist or is not finished"
                    claimed.put(a, key)?.let { other -> return "plan_week $key: a workout is counted here and in $other" }
                }
            }
        }
        if ("plan_link" in names) {
            val missing = count(
                "SELECT COUNT(*) FROM plan_link WHERE NOT ((activity_kind = 'endurance' AND activity_id IN (SELECT id FROM session)) " +
                    "OR (activity_kind = 'strength' AND activity_id IN (SELECT id FROM strength_workout)))",
            )
            if (missing > 0) return "plan_link: $missing rows without workout"
            val several = count(
                "SELECT COUNT(*) FROM (SELECT 1 FROM plan_link WHERE revoked_utc_ms IS NULL GROUP BY activity_kind, activity_id HAVING COUNT(*) > 1)",
            )
            if (several > 0) return "plan_link: $several workouts with more than one link in force"
        }
        return null
    }

    /**
     * Everything a restore checks in a database built from a backup (BackupManager.stage), and a backup checks before it
     * writes (BackupManager.writeBackup): references between rows ([referenceProblem]) and that every raw file a row
     * names is among [rawPaths]. Returns a description of the first problem, or null.
     */
    fun restoreProblem(connection: SQLiteConnection, rawPaths: Set<String>): String? {
        referenceProblem(connection)?.let { return it }
        for (ref in rawFileReferences(connection)) {
            if (!ref.startsWith("raw/") || ref !in rawPaths) return "raw file missing: $ref"
        }
        return null
    }

    fun referenceProblem(connection: SQLiteConnection): String? {
        val tables = tables(connection)
        val names = tables.map { it.name }.toSet()
        fun count(sql: String): Long = connection.prepare(sql).use {
            it.step()
            it.getLong(0)
        }
        for (t in tables) {
            if ("session" in names && t.name != "session" && t.columns.any { it.name == "session_id" }) {
                val orphans = count("SELECT COUNT(*) FROM `${t.name}` WHERE session_id NOT IN (SELECT id FROM session)")
                if (orphans > 0) return "${t.name}: $orphans rows without session"
            }
            if ("morning_measurement" in names && t.columns.any { it.name == "measurement_id" }) {
                val orphans = count("SELECT COUNT(*) FROM `${t.name}` WHERE measurement_id NOT IN (SELECT id FROM morning_measurement)")
                if (orphans > 0) return "${t.name}: $orphans rows without morning measurement"
            }
        }
        // Strength log (version 6): entries, sets and corrections belong to a workout, sets to an entry.
        if ("strength_workout" in names) {
            for (t in listOf("strength_entry", "strength_set", "strength_correction").filter { it in names }) {
                val orphans = count("SELECT COUNT(*) FROM `$t` WHERE workout_id NOT IN (SELECT id FROM strength_workout)")
                if (orphans > 0) return "$t: $orphans rows without workout"
            }
        }
        if ("strength_set" in names && "strength_entry" in names) {
            val orphans = count("SELECT COUNT(*) FROM strength_set WHERE entry_id NOT IN (SELECT id FROM strength_entry)")
            if (orphans > 0) return "strength_set: $orphans rows without exercise entry"
        }
        if ("strength_template_item" in names && "strength_template" in names) {
            val orphans = count("SELECT COUNT(*) FROM strength_template_item WHERE template_id NOT IN (SELECT id FROM strength_template)")
            if (orphans > 0) return "strength_template_item: $orphans rows without template"
        }
        // Plans (version 7): keys, remembered documents and stored weeks (version 12) belong to a plan with revisions;
        // milestones and entries to a goal.
        if ("plan_revision" in names) {
            for (t in listOf("plan_key", "plan_document", "plan_week").filter { it in names }) {
                val orphans = count("SELECT COUNT(*) FROM `$t` WHERE plan_id NOT IN (SELECT plan_id FROM plan_revision)")
                if (orphans > 0) return "$t: $orphans rows without plan"
            }
            val broken = count("SELECT COUNT(*) FROM plan_revision r WHERE r.parent_id IS NOT NULL AND r.parent_id NOT IN (SELECT id FROM plan_revision p WHERE p.plan_id = r.plan_id)")
            if (broken > 0) return "plan_revision: $broken revisions without their parent"
        }
        // Weekly quotas (version 12; older backups are checked before their migration, which cleans their links).
        if ("plan_week" in names) planWeekProblem(connection, names, ::count)?.let { return it }
        if ("goal" in names) {
            for (t in listOf("goal_milestone", "goal_entry").filter { it in names }) {
                val orphans = count("SELECT COUNT(*) FROM `$t` WHERE goal_key NOT IN (SELECT `key` FROM goal)")
                if (orphans > 0) return "$t: $orphans rows without goal"
            }
            if (tables.first { it.name == "goal" }.columns.any { it.name == "fallback_key" }) {
                val orphans = count("SELECT COUNT(*) FROM goal WHERE (fallback_key IS NOT NULL AND fallback_key NOT IN (SELECT `key` FROM goal)) OR (fallback_key IS NULL AND fallback_activated_utc_ms IS NOT NULL)")
                if (orphans > 0) return "goal: $orphans invalid fallback references"
                val cycles = count(
                    """
                    WITH RECURSIVE chain(owner, target) AS (
                        SELECT `key`, fallback_key FROM goal WHERE fallback_key IS NOT NULL
                        UNION
                        SELECT chain.owner, goal.fallback_key FROM chain JOIN goal ON goal.`key` = chain.target
                        WHERE goal.fallback_key IS NOT NULL
                    )
                    SELECT COUNT(*) FROM chain WHERE owner = target
                    """.trimIndent(),
                )
                if (cycles > 0) return "goal: $cycles goals in fallback cycles"
            }
        }
        // Benchmarks (version 9): versions belong to a benchmark, results to a version of their benchmark.
        if ("benchmark" in names && "benchmark_version" in names) {
            val orphans = count("SELECT COUNT(*) FROM benchmark_version WHERE benchmark_id NOT IN (SELECT id FROM benchmark)")
            if (orphans > 0) return "benchmark_version: $orphans rows without benchmark"
            val withoutVersion = count("SELECT COUNT(*) FROM benchmark WHERE id NOT IN (SELECT benchmark_id FROM benchmark_version)")
            if (withoutVersion > 0) return "benchmark: $withoutVersion rows without a protocol version"
            if ("benchmark_result" in names) {
                val results = count("SELECT COUNT(*) FROM benchmark_result r WHERE NOT EXISTS (SELECT 1 FROM benchmark_version v WHERE v.benchmark_id = r.benchmark_id AND v.version = r.version)")
                if (results > 0) return "benchmark_result: $results rows without their benchmark version"
            }
        }
        if ("morning_measurement" in names && "morning_protocol" in names) {
            val orphans = count("SELECT COUNT(*) FROM morning_measurement WHERE protocol_version NOT IN (SELECT version FROM morning_protocol)")
            if (orphans > 0) return "morning_measurement: $orphans rows without protocol"
        }
        // Feeling ratings (version 11): a whole number from 1 to 5, or none.
        if ("morning_measurement" in names && tables.first { it.name == "morning_measurement" }.columns.any { it.name == "feeling" }) {
            for (column in listOf("feeling", "blind_feeling")) {
                val outside = count("SELECT COUNT(*) FROM morning_measurement WHERE $column IS NOT NULL AND (typeof($column) != 'integer' OR $column NOT BETWEEN 1 AND 5)")
                if (outside > 0) return "morning_measurement: $outside values of $column outside 1–5"
            }
        }
        return null
    }

    /** Relative raw file names the database refers to (`raw_stream.file_name`). */
    fun rawFileReferences(connection: SQLiteConnection): List<String> {
        val hasTable = connection.prepare("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'raw_stream'").use { it.step(); it.getLong(0) > 0 }
        if (!hasTable) return emptyList()
        return connection.prepare("SELECT file_name FROM raw_stream").use { st -> buildList { while (st.step()) add(st.getText(0)) } }
    }

    /** Byte counts committed with the current database snapshot's raw stream rows. */
    fun rawFileLengths(connection: SQLiteConnection): Map<String, Long> =
        connection.prepare("SELECT file_name, byte_count FROM raw_stream").use { st ->
            buildMap { while (st.step()) put(st.getText(0), st.getLong(1)) }
        }

    /** Session ids, for deciding which raw directories belong into a backup. */
    fun sessionIds(connection: SQLiteConnection): Set<String> =
        connection.prepare("SELECT id FROM session").use { st -> buildSet { while (st.step()) add(st.getText(0)) } }
}
