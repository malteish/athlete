package malteish.athlete.recording

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import malteish.athlete.data.AppDatabase
import malteish.athlete.plan.StoredWeekUpdater
import malteish.athlete.sensor.H10Device
import malteish.athlete.sensor.H10Slot
import org.junit.After
import org.junit.Test

class H10RecorderTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO).build()
    private val dao = db.sessionDao()
    private val id = "H10"
    private val empty = H10Slot(false, null)
    private var slot = empty
    private var values = List(1002) { if (it == 50) 0 else 120 + it % 10 }
    private var failRead = false
    private var failStartAck = false
    private val device = object : H10Device {
        override suspend fun slot(id: String) = slot
        override suspend fun startMemory(id: String, key: String) {
            check(slot == empty)
            slot = H10Slot(true, key)
            if (failStartAck) error("Disconnected after start")
        }
        override suspend fun stopMemory(id: String) {
            slot = slot.copy(ongoing = false)
        }
        override suspend fun readMemory(id: String, key: String): List<Int> {
            check(!failRead && slot == H10Slot(false, key))
            return values
        }
        override suspend fun clearMemory(id: String, key: String) {
            check(slot == H10Slot(false, key))
            slot = empty
        }
    }
    private fun recorder() = H10Recorder(device, dao, db.settingDao(), StoredWeekUpdater(db))
    private suspend fun start() = recorder().execute(id, MemoryAction.START, recorder().execute(id), Sport.CYCLING)
    private suspend fun stop() = recorder().execute(id, MemoryAction.STOP, recorder().execute(id))

    @After
    fun close() = db.close()

    @Test
    fun reconnectAfterLostStartAckAndRetryTransfer() = runBlocking {
        failStartAck = true
        assertFailsWith<IllegalStateException> { start() }
        val running = recorder().execute(id)
        assertEquals(MemoryState.RECORDING, running.state)
        val start = assertNotNull(running.start)
        assertEquals(MemoryState.UNKNOWN, recorder().execute("different").state)
        val stored = stop()
        assertEquals(MemoryState.STORED, stored.state)
        failRead = true
        assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.IMPORT, stored) }
        assertNull(dao.session(start.id))
        assertEquals(stored, recorder().execute(id))
        failRead = false
        val imported = recorder().execute(id, MemoryAction.IMPORT, stored)
        assertEquals(MemoryState.IMPORTED, imported.state)
        val session = assertNotNull(dao.session(start.id))
        assertEquals(Sport.CYCLING.name, session.sport)
        assertEquals(Instant.ofEpochMilli(start.utcMs).atZone(start.zone).toLocalDate().toString(), session.localDate)
        assertEquals(start.utcMs + 1002000, session.endUtcMs)
        assertEquals(1002000L, dao.summary(start.id)?.activeMs)
        assertEquals(H10_SOURCE, dao.events(start.id).first().detail)
        assertEquals(values, dao.hrSamples(start.id).map { it.bpm })
        assertTrue(dao.hrSamples(start.id).all { it.rr1024 == null && it.contact == null })
        assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.IMPORT, stored) }
        values = values.reversed()
        assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.ERASE, imported) }
        assertEquals(imported, recorder().execute(id))
        values = values.reversed()
        assertEquals(MemoryState.FREE, recorder().execute(id, MemoryAction.ERASE, imported).state)
        assertEquals(1002L, dao.hrSampleCount(start.id))
    }

    @Test
    fun refusesUnknownOrReplacedRecordingAndStaleStart() = runBlocking {
        val free = recorder().execute(id)
        val running = start()
        for (foreign in listOf(H10Slot(true, "foreign"), H10Slot(false, "foreign"), H10Slot(false, ""))) {
            slot = foreign
            assertEquals(MemoryState.UNKNOWN, recorder().execute(id).state)
            assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.START, free, Sport.RUNNING) }
            assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.STOP, running) }
            assertEquals(foreign, slot)
        }
    }

    @Test
    fun noEraseUntilValidImportAndWhileLocalCopyMissing() = runBlocking {
        start()
        val stored = stop()
        assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.ERASE, stored) }
        for (bad in listOf(emptyList(), listOf(123, 256))) {
            values = bad
            assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.IMPORT, stored) }
            assertNull(dao.session(stored.start!!.id))
        }
        values = listOf(112, 118, 120)
        val imported = recorder().execute(id, MemoryAction.IMPORT, stored)
        dao.deleteSession(stored.start!!.id)
        assertFailsWith<IllegalStateException> { recorder().execute(id, MemoryAction.ERASE, imported) }
        assertEquals(stored, recorder().execute(id))
    }
}
