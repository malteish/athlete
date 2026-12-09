package malteish.athlete.recording

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class HeartRateTest {
    private fun series(fromS: Int, toS: Int, bpm: (Int) -> Int) = (fromS..toS).map { HrPoint(it * 1000L, bpm(it)) }

    @Test
    fun statsByHand() {
        // 0–9 s: 100..109 bpm, one value without contact, then a 20 s gap, then 30–34 s at 150.
        val points = series(0, 9) { 100 + it } + HrPoint(10_000, 0) + series(30, 34) { 150 }
        val s = hrStats(points, listOf(Interval(0, 60_000)))
        assertEquals(15, s.validCount)
        assertEquals((100..109).sum() + 5 * 150, (s.averageBpm!! * 15).toInt())
        assertEquals(150, s.maxBpm)
        assertEquals(100, s.minBpm)
        assertEquals(9_000 + 4_000, s.validMs)
        assertEquals(1, s.gapCount)
    }

    @Test
    fun pausedTimeIsExcluded() {
        val points = series(0, 59) { if (it in 20..39) 180 else 120 }
        val s = hrStats(points, listOf(Interval(0, 20_000), Interval(40_000, 60_000)))
        assertEquals(120, s.maxBpm)
        assertEquals(40, s.validCount)
        assertEquals(38_000, s.validMs, "no coverage across the pause")
        assertEquals(0, s.gapCount)
    }

    @Test
    fun noValidValues() {
        val s = hrStats(listOf(HrPoint(0, 0), HrPoint(1000, 90, valid = false)), listOf(Interval(0, 5000)))
        assertNull(s.averageBpm)
        assertEquals(0, s.validMs)
    }

    @Test
    fun downsamplingKeepsExtremesAndGaps() {
        // One hour at 1 Hz with a single spike, then a 2-minute gap, then 10 minutes more.
        val points = series(0, 3599) { if (it == 1234) 199 else 130 } + series(3720, 4320) { 140 }
        val runs = minMaxRuns(points, bucketCount = 200)
        assertEquals(2, runs.size, "gap must split the line")
        assertEquals(199, runs.flatten().maxOf { it.max })
        assertEquals(130, runs.flatten().minOf { it.min })
        assert(runs.sumOf { it.size } <= 202)
    }
}
