package malteish.athlete.backup

import androidx.sqlite.SQLiteConnection
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.hidesValues

/**
 * HRV blind mode across a restore (spec 3.11, 4): a restore must not show values that are hidden now, and it never
 * makes restored measurements "unseen" again.
 *
 * - Blind mode on (or not readable) on the phone: on after the restore.
 * - Otherwise the backup's own setting applies.
 * - On after the restore always means a new blind period, so no restored measurement can collect a blind note again.
 */
object BlindRestore {
    /** The setting value after the restore. */
    fun settingAfterRestore(phoneHidesValues: Boolean, restored: String?, newPeriod: String): String =
        if (phoneHidesValues || HrvBlindMode.decode(restored).hidesValues) "on:$newPeriod" else "off"

    /** Rewrites the blind-mode setting in the staged, migrated database [connection]. */
    fun apply(connection: SQLiteConnection, phoneHidesValues: Boolean, newPeriod: String = HrvBlindMode.newPeriodId()) {
        val restored = connection.prepare("SELECT value FROM setting WHERE `key` = ?").use { st ->
            st.bindText(1, HrvBlindMode.KEY)
            if (st.step()) st.getText(0) else null
        }
        connection.prepare("INSERT OR REPLACE INTO setting (`key`, value) VALUES (?, ?)").use { st ->
            st.bindText(1, HrvBlindMode.KEY)
            st.bindText(2, settingAfterRestore(phoneHidesValues, restored, newPeriod))
            st.step()
        }
    }
}
