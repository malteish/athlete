package malteish.athlete.plan

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import malteish.athlete.data.AppDatabase
import malteish.athlete.training.DayRepository
import org.junit.Test

/** Probe: the Room database and the plan store run in a plain JVM test. */
class PlanStoreTest {
    @Test
    fun roomRunsOnTheJvm() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        val store = PlanStore(db.planDao(), db.strengthDao(), DayRepository(db.dayDao()), db)
        store.now = { 1_800_000_000_000 }
        store.create("p", "Plan", "Europe/Berlin")
        assertEquals(1, db.planDao().revisions().size)
        db.close()
    }
}
