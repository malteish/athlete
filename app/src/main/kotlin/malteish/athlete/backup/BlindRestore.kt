package malteish.athlete.backup

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import java.io.File
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.hidesValues

/**
 * HRV blind mode across a restore (spec 3.11, 4): a restore must not show values that are hidden now, and it never
 * makes restored measurements "unseen" again.
 *
 * - Blind mode on (or not readable) on the phone: on after the restore.
 * - Otherwise the backup's own setting applies.
 * - On after the restore always means a new blind period, so no restored measurement can collect a blind note again.
 *
 * Decided at the switch (app start), from the database being replaced, not when the restore was checked: switching
 * blind mode off in between goes through the reveal confirmation, switching it on in between still counts.
 */
object BlindRestore {
    /**
     * The hook for [RestoreSwitch.apply]: reads the setting in [outgoing] and rewrites it in [incoming]. No outgoing
     * database means nothing is hidden now; an unreadable one, or one already moved aside by an [interrupted] switch
     * (its journal may still be elsewhere), counts as hidden.
     */
    fun atSwitch(outgoing: File?, interrupted: Boolean, incoming: File, newPeriod: String = HrvBlindMode.newPeriodId()) {
        val hides = when {
            interrupted -> true
            outgoing == null -> false
            else -> outgoingHides(outgoing)
        }
        BundledSQLiteDriver().open(incoming.path).use { apply(it, hides, newPeriod) }
    }

    /** Whether the database at [file] hides values; true when it cannot be read. */
    fun outgoingHides(file: File): Boolean = runCatching {
        BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY).use { HrvBlindMode.decode(read(it)).hidesValues }
    }.getOrDefault(true)

    private fun read(connection: SQLiteConnection): String? =
        connection.prepare("SELECT value FROM setting WHERE `key` = ?").use { st ->
            st.bindText(1, HrvBlindMode.KEY)
            if (st.step()) st.getText(0) else null
        }

    /** The setting value after the restore. */
    fun settingAfterRestore(phoneHidesValues: Boolean, restored: String?, newPeriod: String): String =
        if (phoneHidesValues || HrvBlindMode.decode(restored).hidesValues) "on:$newPeriod" else "off"

    /** Rewrites the blind-mode setting in the incoming, migrated database [connection]. */
    fun apply(connection: SQLiteConnection, phoneHidesValues: Boolean, newPeriod: String = HrvBlindMode.newPeriodId()) {
        val restored = read(connection)
        connection.prepare("INSERT OR REPLACE INTO setting (`key`, value) VALUES (?, ?)").use { st ->
            st.bindText(1, HrvBlindMode.KEY)
            st.bindText(2, settingAfterRestore(phoneHidesValues, restored, newPeriod))
            st.step()
        }
    }
}
