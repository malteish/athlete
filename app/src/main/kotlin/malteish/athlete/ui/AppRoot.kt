package malteish.athlete.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import malteish.athlete.R
import malteish.athlete.ui.morning.MorningMeasureScreen
import malteish.athlete.ui.morning.MorningNotesScreen
import malteish.athlete.ui.morning.MorningProtocolScreen
import malteish.athlete.ui.morning.MorningResultMenu
import malteish.athlete.ui.morning.MorningResultScreen
import malteish.athlete.ui.morning.MorningTrendScreen
import malteish.athlete.ui.plan.AbilitiesScreen
import malteish.athlete.ui.plan.CalendarScreen
import malteish.athlete.ui.plan.EvaluationExportScreen
import malteish.athlete.ui.plan.GoalDetailScreen
import malteish.athlete.ui.plan.GoalEditScreen
import malteish.athlete.ui.plan.PlanDetailScreen
import malteish.athlete.ui.plan.PlanHistoryScreen
import malteish.athlete.ui.plan.PlanHomeScreen
import malteish.athlete.ui.plan.PlanImportScreen
import malteish.athlete.ui.plan.PlanSessionEditScreen
import malteish.athlete.ui.plan.PlanStructureScreen
import malteish.athlete.ui.plan.PlanVsActualScreen
import malteish.athlete.ui.plan.PlannedSessionScreen
import malteish.athlete.ui.plan.WeeklyVolumesScreen
import malteish.athlete.ui.strength.CatalogueScreen
import malteish.athlete.ui.strength.ExerciseDetailScreen
import malteish.athlete.ui.strength.StrengthDataScreen
import malteish.athlete.ui.strength.StrengthInsightsScreen
import malteish.athlete.ui.strength.StrengthViewModel
import malteish.athlete.ui.strength.TemplateEditScreen
import malteish.athlete.ui.strength.TemplatesScreen
import malteish.athlete.ui.strength.WorkoutScreen

/** Primary destinations in display order; Profile is reached from the top bar. */
enum class Tab(val title: Int, val icon: Int) {
    START(R.string.tab_start, R.drawable.ic_pulse),
    PLAN(R.string.tab_plan, R.drawable.ic_plan),
    INSIGHTS(R.string.tab_insights, R.drawable.ic_insights),
}

/** Destinations, encoded as strings so the back stack survives configuration changes. */
sealed interface Route {
    data class Main(val tab: Tab) : Route
    data object EnduranceStart : Route
    data object StrengthStart : Route
    data object Live : Route
    data class Detail(val sessionId: String) : Route
    data class Sessions(val enduranceOnly: Boolean = false) : Route
    data object Profile : Route
    data object Sensor : Route
    data object About : Route
    data object ManualEntry : Route
    data class EditSession(val sessionId: String) : Route
    data object Data : Route
    data object Morning : Route
    data class MorningResult(val id: String, val fromTrend: Boolean = false) : Route
    data object MorningTrend : Route
    data object MorningProtocol : Route
    data object MorningNotes : Route
    data class Workout(val id: String) : Route
    data class ExerciseDetail(val ref: String) : Route
    data object Catalogue : Route
    data object Templates : Route
    data class TemplateEdit(val id: String) : Route
    data object StrengthInsights : Route
    data object StrengthData : Route
    data class PlanDetail(val planId: String) : Route
    data object PlanImport : Route
    data class PlannedSession(val planId: String, val key: String) : Route
    /** [key] empty: a new session in the week starting [weekStart]. */
    data class PlanSessionEdit(val planId: String, val key: String, val weekStart: String) : Route
    data class PlanStructure(val planId: String) : Route
    /** [week]: start of the week to show (empty: this week). */
    data class PlanQuota(val planId: String, val key: String, val week: String = "") : Route
    /** [key] empty: a new weekly quota. */
    data class PlanQuotaEdit(val planId: String, val key: String) : Route
    data class PlanHistory(val planId: String) : Route
    data object PlanCalendar : Route
    data object PlanVsActual : Route
    data object WeeklyVolumes : Route
    data object EvaluationExport : Route
    data object Abilities : Route
    data class GoalDetail(val key: String) : Route
    /** [key] empty: a new goal. */
    data class GoalEdit(val key: String) : Route
    data object Zones : Route
    /** [baseId] empty: no base set; [offer] empty or a [malteish.athlete.ui.training.ZoneChange]. */
    data class ZoneEdit(val baseId: String, val offer: String) : Route
    data object Load : Route
    data object Tests : Route
    data class TestEntry(val kind: String) : Route
    data object Days : Route
    data object Benchmarks : Route
    data class BenchmarkDetail(val id: String) : Route

    /** [id] empty: a new benchmark. */
    data class BenchmarkEdit(val id: String) : Route
    data object SimilarHr : Route

    fun encode(): String = when (this) {
        is Main -> "main:${tab.name}"
        EnduranceStart -> "endurance-start"
        StrengthStart -> "strength-start"
        Live -> "live"
        is Detail -> "detail:$sessionId"
        is Sessions -> if (enduranceOnly) "endurance-sessions" else "sessions"
        Profile -> "profile"
        Sensor -> "sensor"
        About -> "about"
        ManualEntry -> "manual"
        is EditSession -> "edit:$sessionId"
        Data -> "data"
        Morning -> "morning"
        is MorningResult -> if (fromTrend) "morning-result-trend:$id" else "morning-result:$id"
        MorningTrend -> "morning-trend"
        MorningProtocol -> "morning-protocol"
        MorningNotes -> "morning-notes"
        is Workout -> "workout:$id"
        is ExerciseDetail -> "exercise:$ref"
        Catalogue -> "catalogue"
        Templates -> "templates"
        is TemplateEdit -> "template:$id"
        StrengthInsights -> "strength-insights"
        StrengthData -> "strength-data"
        is PlanDetail -> "plan:$planId"
        PlanImport -> "plan-import"
        is PlannedSession -> "planned:${join(planId, key)}"
        is PlanSessionEdit -> "plan-session-edit:${join(planId, key, weekStart)}"
        is PlanStructure -> "plan-structure:$planId"
        is PlanQuota -> "plan-quota:${join(planId, key, week)}"
        is PlanQuotaEdit -> "plan-quota-edit:${join(planId, key)}"
        is PlanHistory -> "plan-history:$planId"
        PlanCalendar -> "plan-calendar"
        PlanVsActual -> "plan-vs-actual"
        WeeklyVolumes -> "weekly-volumes"
        EvaluationExport -> "evaluation-export"
        Abilities -> "abilities"
        is GoalDetail -> "goal:$key"
        is GoalEdit -> "goal-edit:$key"
        Zones -> "zones"
        is ZoneEdit -> "zone-edit:$baseId|$offer"
        Load -> "load"
        Tests -> "tests"
        is TestEntry -> "test-entry:$kind"
        Days -> "days"
        Benchmarks -> "benchmarks"
        is BenchmarkDetail -> "benchmark:$id"
        is BenchmarkEdit -> "benchmark-edit:$id"
        SimilarHr -> "similar-hr"
    }

    companion object {
        fun decode(s: String): Route = when {
            s.startsWith("main:") -> Main(Tab.entries.firstOrNull { it.name == s.removePrefix("main:") } ?: Tab.START)
            s == "endurance-start" -> EnduranceStart
            s == "strength-start" -> StrengthStart
            s == "live" -> Live
            s.startsWith("detail:") -> Detail(s.removePrefix("detail:"))
            s == "sessions" -> Sessions()
            s == "endurance-sessions" -> Sessions(enduranceOnly = true)
            s == "profile" -> Profile
            s == "sensor" -> Sensor
            s == "about" -> About
            s == "manual" -> ManualEntry
            s.startsWith("edit:") -> EditSession(s.removePrefix("edit:"))
            s == "data" -> Data
            s == "morning" -> Morning
            s.startsWith("morning-result-trend:") -> MorningResult(s.removePrefix("morning-result-trend:"), fromTrend = true)
            s.startsWith("morning-result:") -> MorningResult(s.removePrefix("morning-result:"))
            s == "morning-trend" -> MorningTrend
            s == "morning-protocol" -> MorningProtocol
            s == "morning-notes" -> MorningNotes
            s.startsWith("workout:") -> Workout(s.removePrefix("workout:"))
            s.startsWith("exercise:") -> ExerciseDetail(s.removePrefix("exercise:"))
            s == "catalogue" -> Catalogue
            s == "templates" -> Templates
            s.startsWith("template:") -> TemplateEdit(s.removePrefix("template:"))
            s == "strength-insights" -> StrengthInsights
            s == "strength-data" -> StrengthData
            s.startsWith("plan:") -> PlanDetail(s.removePrefix("plan:"))
            s == "plan-import" -> PlanImport
            s.startsWith("planned:") -> split(s.removePrefix("planned:"), 2).let { PlannedSession(it[0], it[1]) }
            s.startsWith("plan-session-edit:") -> split(s.removePrefix("plan-session-edit:"), 3).let { PlanSessionEdit(it[0], it[1], it[2]) }
            s.startsWith("plan-structure:") -> PlanStructure(s.removePrefix("plan-structure:"))
            s.startsWith("plan-quota-edit:") -> split(s.removePrefix("plan-quota-edit:"), 2).let { PlanQuotaEdit(it[0], it[1]) }
            s.startsWith("plan-quota:") -> split(s.removePrefix("plan-quota:"), 3).let { PlanQuota(it[0], it[1], it[2]) }
            s.startsWith("plan-history:") -> PlanHistory(s.removePrefix("plan-history:"))
            s == "plan-calendar" -> PlanCalendar
            s == "plan-vs-actual" -> PlanVsActual
            s == "weekly-volumes" -> WeeklyVolumes
            s == "evaluation-export" -> EvaluationExport
            s == "abilities" -> Abilities
            s.startsWith("goal:") -> GoalDetail(s.removePrefix("goal:"))
            s.startsWith("goal-edit:") -> GoalEdit(s.removePrefix("goal-edit:"))
            s == "zones" -> Zones
            s.startsWith("zone-edit:") -> s.removePrefix("zone-edit:").split('|', limit = 2).let { ZoneEdit(it[0], it.getOrElse(1) { "" }) }
            s == "load" -> Load
            s == "tests" -> Tests
            s.startsWith("test-entry:") -> TestEntry(s.removePrefix("test-entry:"))
            s == "days" -> Days
            s == "benchmarks" -> Benchmarks
            s.startsWith("benchmark:") -> BenchmarkDetail(s.removePrefix("benchmark:"))
            s.startsWith("benchmark-edit:") -> BenchmarkEdit(s.removePrefix("benchmark-edit:"))
            s == "similar-hr" -> SimilarHr
            else -> Main(Tab.START)
        }

        /** Plan ids and keys never contain '|' (plan-format: [a-z0-9-]). */
        private fun join(vararg parts: String) = parts.joinToString("|")
        private fun split(s: String, n: Int): List<String> = s.split('|').let { p -> List(n) { p.getOrElse(it) { "" } } }
    }
}

class Navigator(val stack: SnapshotStateList<Route>) {
    val current: Route get() = stack.last()
    fun push(route: Route) {
        if (current != route) stack.add(route)
    }

    fun replaceTop(route: Route) {
        stack[stack.lastIndex] = route
    }

    fun selectTab(tab: Tab) {
        stack.clear()
        stack.add(Route.Main(tab))
    }

    fun openMorningTrend() {
        if (stack.getOrNull(stack.lastIndex - 1) == Route.MorningTrend) {
            back()
        } else {
            selectTab(Tab.INSIGHTS)
            push(Route.MorningTrend)
        }
    }

    fun finishMorningResult(result: Route.MorningResult) {
        if (result.fromTrend) openMorningTrend() else selectTab(Tab.START)
    }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}

internal fun restoreRoutes(saved: List<String>): List<Route> = buildList {
    for (encoded in saved) {
        val route = Route.decode(encoded)
        if (route == lastOrNull()) continue
        add(
            if (route is Route.MorningResult && lastOrNull() == Route.MorningTrend) route.copy(fromTrend = true)
            else route,
        )
    }
    if (firstOrNull() !is Route.Main) add(0, Route.Main(Tab.START))
}

@Composable
fun rememberNavigator(): Navigator {
    val stack = rememberSaveable(
        saver = listSaver<SnapshotStateList<Route>, String>(
            save = { list -> list.map { it.encode() } },
            restore = { saved -> mutableStateListOf<Route>().apply { addAll(restoreRoutes(saved)) } },
        ),
    ) { mutableStateListOf<Route>(Route.Main(Tab.START)) }
    return Navigator(stack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(app: AppViewModel, navigator: Navigator, openLiveRequests: Int, openMorningRequests: Int = 0) {
    // Whether HRV values are shown on screen (spec 3.11): one value for the whole app, toggled by every eye icon.
    val shown by app.hrvShown.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalHrvHidden provides !shown, LocalSetHrvShown provides app::setHrvShown) {
        AppContent(app, navigator, openLiveRequests, openMorningRequests)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppContent(app: AppViewModel, navigator: Navigator, openLiveRequests: Int, openMorningRequests: Int) {
    LaunchedEffect(openLiveRequests) {
        if (openLiveRequests > 0) navigator.push(Route.Live)
    }
    LaunchedEffect(openMorningRequests) {
        if (openMorningRequests > 0) navigator.push(Route.Morning)
    }
    BackHandler(enabled = navigator.stack.size > 1) { navigator.back() }

    val states = rememberSaveableStateHolder()
    val previousRoutes = remember { mutableSetOf<String>() }
    val routes = navigator.stack.map(Route::encode).toSet()
    LaunchedEffect(routes) {
        (previousRoutes - routes).filterNot { it.startsWith("main:") }.forEach(states::removeState)
        previousRoutes.clear()
        previousRoutes.addAll(routes)
    }

    val route = navigator.current
    if (route == Route.Live) {
        LiveScreen(app, onClose = { navigator.back() }, onFinished = { id ->
            if (id != null) {
                // After the session: exertion and note (spec 3.1); back leads to the session page.
                navigator.replaceTop(Route.Detail(id))
                navigator.push(Route.EditSession(id))
            } else {
                navigator.back()
            }
        })
        return
    }
    CompositionLocalProvider(LocalNavigator provides navigator) { MainScaffold(app, navigator, route, states) }
}

/** Screens that show HRV or morning-measurement values carry the eye icon in their top bar (spec 3.11). */
private fun Route.showsHrvValues(): Boolean = when (this) {
    is Route.Detail, Route.Morning, is Route.MorningResult, Route.MorningTrend, Route.MorningNotes, Route.Zones, is Route.ZoneEdit -> true
    else -> false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(app: AppViewModel, navigator: Navigator, route: Route, states: SaveableStateHolder) {
    val morning by app.morningLive.collectAsStateWithLifecycle()
    val background = if (route == Route.Morning && morning.measurementId != null) Color(AthletePalette.LIVE_BACKGROUND)
        else MaterialTheme.colorScheme.background
    Scaffold(
        containerColor = background,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = background),
                    title = {
                        Text(
                            stringResource(titleOf(route)),
                            style = if (route is Route.Main) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        )
                    },
                    navigationIcon = {
                        if (route !is Route.Main) {
                            IconButton(onClick = { navigator.back() }) {
                                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.action_back))
                            }
                        }
                    },
                    actions = {
                        if (route.showsHrvValues()) HrvEye()
                        if (route is Route.MorningResult) MorningResultMenu(route, viewModel(), navigator)
                        if (route is Route.Main) {
                            IconButton(onClick = { navigator.push(Route.Profile) }) {
                                Icon(painterResource(R.drawable.ic_profile), contentDescription = stringResource(R.string.title_profile))
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            // NavigationBar handles its own insets. On detail pages reserve the system gesture area here.
            Column(if (route is Route.Main) Modifier else Modifier.navigationBarsPadding()) {
                if (route is Route.Main) {
                    ResumeActivity(app, navigator)
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Tab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = route.tab == tab,
                                onClick = { navigator.selectTab(tab) },
                                icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                                label = { Text(stringResource(tab.title)) },
                                // The active tab is a light pill with a dark icon, not a shade near the bar's grey.
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = MaterialTheme.colorScheme.primary,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        // Edge to edge: the keyboard does not resize the window. The content leaves room for it beyond what the bars
        // already take, so a scrolling screen can still show the focused field (see rememberKeepAboveKeyboard).
        Surface(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), color = background) {
            states.SaveableStateProvider(route.encode()) {
                when (route) {
                    is Route.Main -> when (route.tab) {
                        Tab.START -> StartScreen(app, navigator)
                        Tab.INSIGHTS -> HistoryScreen(app, navigator)
                        Tab.PLAN -> PlanHomeScreen(viewModel(), navigator)
                    }
                    Route.EnduranceStart -> EnduranceStartScreen(app, navigator)
                    Route.StrengthStart -> malteish.athlete.ui.strength.StrengthStartScreen(app, viewModel(), navigator)
                    is Route.Sessions -> SessionsScreen(route.enduranceOnly, app, navigator)
                    is Route.Detail -> SessionDetailScreen(route.sessionId, app, onDeleted = { navigator.back() })
                    Route.Profile -> ProfileScreen(app, navigator)
                    Route.Sensor -> SensorScreen()
                    Route.About -> {
                        val status by app.status.collectAsStateWithLifecycle()
                        StatusScreen(status)
                    }
                    Route.ManualEntry -> ManualEntryScreen(onSaved = { id ->
                        navigator.replaceTop(Route.Detail(id))
                    })
                    is Route.EditSession -> SessionEditScreen(route.sessionId)
                    Route.Data -> DataScreen(app)
                    Route.Live -> Unit
                    Route.Morning -> MorningMeasureScreen(viewModel(), navigator)
                    // Closed once, whether deleted here (the button) or noticed as gone (also deleted elsewhere).
                    is Route.MorningResult -> MorningResultScreen(
                        route, viewModel(), navigator,
                        onDeleted = { if (navigator.current == route) navigator.finishMorningResult(route) },
                    )
                    Route.MorningTrend -> MorningTrendScreen(viewModel(), navigator)
                    Route.MorningProtocol -> MorningProtocolScreen(viewModel(), onDone = { navigator.back() })
                    Route.MorningNotes -> MorningNotesScreen(viewModel(), viewModel())
                    is Route.Workout -> WorkoutScreen(route.id, viewModel(), navigator)
                    is Route.ExerciseDetail -> ExerciseDetailScreen(route.ref, viewModel(), navigator)
                    Route.Catalogue -> CatalogueScreen(viewModel(), navigator)
                    Route.Templates -> TemplatesScreen(viewModel(), navigator)
                    is Route.TemplateEdit -> TemplateEditScreen(route.id, viewModel(), navigator)
                    Route.StrengthInsights -> StrengthInsightsScreen(viewModel(), navigator)
                    Route.StrengthData -> StrengthDataScreen(viewModel())
                    is Route.PlanDetail -> PlanDetailScreen(route.planId, viewModel(), navigator)
                    Route.PlanImport -> PlanImportScreen(viewModel(), navigator)
                    is Route.PlannedSession -> PlannedSessionScreen(route.planId, route.key, viewModel(), app, navigator)
                    is Route.PlanSessionEdit -> PlanSessionEditScreen(route.planId, route.key, route.weekStart, viewModel(), navigator)
                    is Route.PlanStructure -> PlanStructureScreen(route.planId, viewModel())
                    is Route.PlanQuota -> malteish.athlete.ui.plan.QuotaScreen(route.planId, route.key, route.week, viewModel(), app, navigator)
                    is Route.PlanQuotaEdit -> malteish.athlete.ui.plan.QuotaEditScreen(route.planId, route.key, viewModel(), navigator)
                    is Route.PlanHistory -> PlanHistoryScreen(route.planId, viewModel())
                    Route.PlanCalendar -> CalendarScreen(viewModel(), navigator)
                    Route.PlanVsActual -> PlanVsActualScreen(viewModel(), navigator)
                    Route.WeeklyVolumes -> WeeklyVolumesScreen(viewModel())
                    Route.EvaluationExport -> EvaluationExportScreen(viewModel())
                    Route.Abilities -> AbilitiesScreen(viewModel())
                    is Route.GoalDetail -> GoalDetailScreen(route.key, viewModel(), navigator)
                    is Route.GoalEdit -> GoalEditScreen(route.key, viewModel(), navigator)
                    Route.Zones -> malteish.athlete.ui.training.ZonesScreen(viewModel(), navigator)
                    is Route.ZoneEdit -> malteish.athlete.ui.training.ZoneEditScreen(route.baseId, route.offer, viewModel(), navigator)
                    Route.Load -> malteish.athlete.ui.training.LoadScreen(viewModel())
                    Route.Tests -> malteish.athlete.ui.training.TestsScreen(viewModel(), navigator)
                    is Route.TestEntry -> malteish.athlete.ui.training.TestEntryScreen(route.kind, viewModel(), navigator)
                    Route.Days -> malteish.athlete.ui.training.DaysScreen(viewModel(), viewModel())
                    Route.Benchmarks -> malteish.athlete.ui.training.BenchmarksScreen(viewModel(), navigator)
                    is Route.BenchmarkDetail -> malteish.athlete.ui.training.BenchmarkDetailScreen(route.id, viewModel(), navigator)
                    is Route.BenchmarkEdit -> malteish.athlete.ui.training.BenchmarkEditScreen(route.id, viewModel(), viewModel(), navigator)
                    Route.SimilarHr -> malteish.athlete.ui.training.SimilarHrScreen(viewModel(), viewModel())
                }
            }
        }
    }
}

private fun titleOf(route: Route): Int = when (route) {
    is Route.Main -> route.tab.title
    Route.EnduranceStart -> R.string.training_endurance
    Route.StrengthStart -> R.string.ux_strength_workout
    Route.Live -> R.string.title_live
    is Route.Detail -> R.string.title_session
    is Route.Sessions -> if (route.enduranceOnly) R.string.training_endurance else R.string.insights_timeline
    Route.Profile -> R.string.title_profile
    Route.Sensor -> R.string.title_sensor
    Route.About -> R.string.title_about
    Route.ManualEntry -> R.string.title_manual
    is Route.EditSession -> R.string.title_edit_session
    Route.Data -> R.string.profile_data
    Route.Morning -> R.string.morning_title
    is Route.MorningResult -> R.string.morning_title
    Route.MorningTrend -> R.string.morning_trend_title
    Route.MorningProtocol -> R.string.morning_protocol
    Route.MorningNotes -> R.string.compare_title
    is Route.Workout -> R.string.strength_workout_title
    is Route.ExerciseDetail -> R.string.strength_exercise_title
    Route.Catalogue -> R.string.strength_catalogue
    Route.Templates -> R.string.strength_templates
    is Route.TemplateEdit -> R.string.strength_template_title
    Route.StrengthInsights -> R.string.strength_insights_title
    Route.StrengthData -> R.string.strength_data_title
    is Route.PlanDetail -> R.string.plan_title
    Route.PlanImport -> R.string.plan_import
    is Route.PlannedSession -> R.string.plan_session_title
    is Route.PlanSessionEdit -> R.string.plan_edit
    is Route.PlanStructure -> R.string.plan_structure
    is Route.PlanQuota -> R.string.quota_title
    is Route.PlanQuotaEdit -> R.string.quota_edit
    is Route.PlanHistory -> R.string.plan_history
    Route.PlanCalendar -> R.string.plan_calendar
    Route.PlanVsActual -> R.string.plan_vs_actual
    Route.WeeklyVolumes -> R.string.volumes_title
    Route.EvaluationExport -> R.string.eval_title
    Route.Abilities -> R.string.abilities_title
    is Route.GoalDetail -> R.string.goals_title
    is Route.GoalEdit -> R.string.goal_edit
    Route.Zones -> R.string.zones_title
    is Route.ZoneEdit -> R.string.zone_edit_title
    Route.Load -> R.string.load_title
    Route.Tests -> R.string.tests_title
    is Route.TestEntry -> R.string.tests_title
    Route.Days -> R.string.days_title
    Route.Benchmarks -> R.string.benchmarks_title
    is Route.BenchmarkDetail -> R.string.benchmark_title
    is Route.BenchmarkEdit -> R.string.benchmark_edit
    Route.SimilarHr -> R.string.similar_title
}

/** One place to resume an activity from any of the primary destinations. */
@Composable
private fun ResumeActivity(app: AppViewModel, navigator: Navigator, strength: StrengthViewModel = viewModel()) {
    val live by app.live.collectAsStateWithLifecycle()
    val morning by app.morningLive.collectAsStateWithLifecycle()
    val data by strength.data.collectAsStateWithLifecycle()
    val workout = strength.active(data)
    val recording = if (live.sessionId == null) null else stringResource(
        if (live.state == malteish.athlete.recording.SessionState.PAUSED) R.string.live_paused else R.string.live_recording,
    ) + " · " + stringResource(Format.sportLabel(live.sport))
    val routes = buildList {
        recording?.let { add(Triple(it, R.drawable.ic_endurance, Route.Live)) }
        if (morning.measurementId != null) add(Triple(stringResource(R.string.morning_running), R.drawable.ic_sunrise, Route.Morning))
        if (workout != null) add(Triple(stringResource(R.string.strength_continue), R.drawable.ic_dumbbell, Route.Workout(workout.id)))
    }
    if (routes.size == 1) {
        val (title, icon, route) = routes.single()
        NavigationRow(title, icon = icon) { navigator.push(route) }
    } else if (routes.isNotEmpty()) {
        Disclosure(stringResource(R.string.ux_resume_activity), icon = R.drawable.ic_pulse) {
            routes.forEach { (title, icon, route) ->
                NavigationRow(title, icon = icon) { navigator.push(route) }
            }
        }
    }
}

val ScreenPadding = PaddingValues(16.dp)
