package malteish.athlete.backup

import kotlin.test.Test
import kotlin.test.assertEquals

class RetentionTest {
    private val r = BackupRetention("athlete-backup-", keep = 2)

    @Test
    fun keepsNewestAndRemovesInterruptedRuns() {
        val names = listOf(
            "athlete-backup-20261201-010000.zip",
            "athlete-backup-20261202-010000.zip.enc",
            "athlete-backup-20261203-010000.zip",
            "athlete-backup-20261203-020000.zip.partial",
            "other.zip",
        )
        assertEquals(
            listOf("athlete-backup-20261201-010000.zip", "athlete-backup-20261203-020000.zip.partial"),
            r.stale(names, emptySet(), current = "athlete-backup-20261203-010000.zip"),
        )
    }

    @Test
    fun checkedBackupsThatCouldNotBeRenamedAreKept() {
        // A provider without rename: every checked backup keeps its .partial name.
        val first = "athlete-backup-20261201-010000.zip.partial"
        val second = "athlete-backup-20261202-010000.zip.partial"
        val third = "athlete-backup-20261203-010000.zip.partial"
        val interrupted = "athlete-backup-20261202-120000.zip.partial"
        assertEquals(emptyList(), r.stale(listOf(first, second), setOf(first), current = second))
        assertEquals(
            listOf(first, interrupted),
            r.stale(listOf(first, second, interrupted, third), setOf(first, second), current = third),
        )
    }

    @Test
    fun currentBackupIsNeverDeleted() {
        val names = listOf("athlete-backup-20261205-010000.zip", "athlete-backup-20261204-010000.zip", "athlete-backup-20261201-010000.zip.partial")
        // E.g. the clock was set back: the backup just written sorts oldest, but stays.
        assertEquals(emptyList(), r.stale(names, emptySet(), current = "athlete-backup-20261201-010000.zip.partial"))
    }
}
