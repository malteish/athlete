package malteish.athlete.training

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class CacheTest {
    @Test
    fun computesOncePerKeyAndForgetsTheLeastRecentlyUsed() {
        val cache = DerivedCache<TrimpKey, Double>(maxEntries = 2)
        var calls = 0
        val a = TrimpKey("a", 60, 60_000, 61_000, 50, 190, TrimpCoefficients.MEN)
        val b = a.copy(sessionId = "b")
        val c = a.copy(sessionId = "c")
        assertEquals(1.0, cache.getOrCompute(a) { calls++; 1.0 })
        assertEquals(1.0, cache.getOrCompute(a) { calls++; 9.0 })
        assertEquals(1, calls)
        // Another parameter is another key.
        assertEquals(2.0, cache.getOrCompute(a.copy(maxBpm = 191)) { calls++; 2.0 })
        assertNull(cache.get(a.copy(restBpm = 51)))
        assertNull(cache.get(a.copy(lastSeq = a.lastSeq + 1)))
        assertNull(cache.get(a.copy(version = a.version + 1)))
        cache.getOrCompute(b) { 3.0 }
        cache.getOrCompute(c) { 4.0 }
        assertEquals(2, cache.size())
        assertNull(cache.get(a))
        // A null result is not stored.
        assertNull(cache.getOrCompute(a.copy(sessionId = "gone")) { null })
        assertNull(cache.get(a.copy(sessionId = "gone")))
    }
}
