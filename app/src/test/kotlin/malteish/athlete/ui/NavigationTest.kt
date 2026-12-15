package malteish.athlete.ui

import androidx.compose.runtime.mutableStateListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTest {
    @Test
    fun legacyTabNamesRestoreToStart() {
        val start = Route.Main(Tab.START)
        assertEquals(start, Route.decode("main:TODAY"))
        assertEquals(start, Route.decode("main:TRAINING"))
        assertEquals(listOf(start, Route.ManualEntry), restoreRoutes(listOf("main:TRAINING", "manual")))
        assertEquals(listOf(start), restoreRoutes(emptyList()))
    }

    @Test
    fun eachEntryScreenHasItsOwnRoute() {
        for (route in listOf(Route.EnduranceStart, Route.StrengthStart, Route.Sessions(), Route.Sessions(enduranceOnly = true))) {
            assertEquals(route, Route.decode(route.encode()))
        }
        assertEquals(listOf(Tab.START, Tab.PLAN, Tab.INSIGHTS), Tab.entries.toList())
    }

    @Test
    fun aMeasurementOpenedFromTrendReturnsThereAfterRestoration() {
        val legacy = restoreRoutes(listOf("main:INSIGHTS", "morning-trend", "morning-result:record"))
        val result = Route.MorningResult("record", fromTrend = true)
        assertEquals(result, legacy.last())
        assertEquals(result, Route.decode(result.encode()))
        val navigator = Navigator(mutableStateListOf<Route>().apply { addAll(legacy) })
        navigator.finishMorningResult(result)
        assertEquals(Route.MorningTrend, navigator.current)
        assertEquals(Route.Main(Tab.INSIGHTS), navigator.stack.first())
    }

    @Test
    fun completingFromNotificationClearsTheStackToStart() {
        val result = Route.MorningResult("record")
        val navigator = Navigator(mutableStateListOf<Route>(Route.Main(Tab.PLAN), Route.Profile, result))
        navigator.finishMorningResult(result)
        assertEquals(listOf(Route.Main(Tab.START)), navigator.stack.toList())
    }
}
