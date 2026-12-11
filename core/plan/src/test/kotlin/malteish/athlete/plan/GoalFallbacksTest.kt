package malteish.athlete.plan

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class GoalFallbacksTest {
    private val refs = mapOf("ultra" to "marathon", "marathon" to "half", "half" to null, "other" to null)

    @Test
    fun cyclesAreRefused() {
        assertTrue(GoalFallbacks.wouldCycle(refs, "half", "ultra"), "half → ultra → marathon → half")
        assertTrue(GoalFallbacks.wouldCycle(refs, "half", "half"), "a goal is not its own fallback")
        assertFalse(GoalFallbacks.wouldCycle(refs, "half", "other"))
        assertFalse(GoalFallbacks.wouldCycle(refs, "ultra", null))
    }

    @Test
    fun chainFollowsFallbacks() {
        assertEquals(listOf("marathon", "half"), GoalFallbacks.chain(refs, "ultra"))
        assertEquals(emptyList(), GoalFallbacks.chain(refs, "half"))
    }
}
