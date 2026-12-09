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
 * and compares the result with the exported schema of the newer version.
 */
class MigrationTest {
    private val schemaDir = File("schemas/${AppDatabase::class.java.name}")

    @Test
    fun migration1To2KeepsRowAndMatchesExportedSchema() = runTest {
        val connection = BundledSQLiteDriver().open(":memory:")
        try {
            createFromSchema(connection, version = 1)
            connection.execSQL("INSERT INTO install_record (id, first_launch_utc_ms) VALUES (1, 1765000000000)")

            AppDatabase.MIGRATION_1_2.migrate(connection)

            assertEquals(expectedColumns(version = 2, table = "install_record"), actualColumns(connection, "install_record"))
            connection.prepare("SELECT first_launch_utc_ms, launch_count FROM install_record WHERE id = 1").use { row ->
                check(row.step())
                assertEquals(1765000000000, row.getLong(0))
                assertEquals(0, row.getLong(1))
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun everyVersionStepHasAMigration() {
        val steps = AppDatabase.MIGRATIONS.map { it.startVersion to it.endVersion }
        assertEquals((1 until AppDatabase.VERSION).map { it to it + 1 }, steps)
    }

    private fun entities(version: Int): List<JsonObject> =
        Json.parseToJsonElement(File(schemaDir, "$version.json").readText())
            .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }

    private fun createFromSchema(connection: SQLiteConnection, version: Int) {
        entities(version).forEach { entity ->
            val table = entity.getValue("tableName").jsonPrimitive.content
            connection.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
        }
    }

    /** Column name to (type, notNull) as declared in the exported schema. */
    private fun expectedColumns(version: Int, table: String): Map<String, Pair<String, Boolean>> =
        entities(version).single { it.getValue("tableName").jsonPrimitive.content == table }
            .getValue("fields").jsonArray.associate { field ->
                val f = field.jsonObject
                f.getValue("columnName").jsonPrimitive.content to
                    (f.getValue("affinity").jsonPrimitive.content to f.getValue("notNull").jsonPrimitive.boolean)
            }

    private fun actualColumns(connection: SQLiteConnection, table: String): Map<String, Pair<String, Boolean>> =
        connection.prepare("PRAGMA table_info($table)").use { row ->
            buildMap {
                while (row.step()) put(row.getText(1), row.getText(2) to (row.getLong(3) == 1L))
            }
        }
}
