package malteish.athlete.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import malteish.athlete.R
import malteish.athlete.ui.morning.MorningMeasureScreen
import malteish.athlete.ui.morning.MorningProtocolScreen
import malteish.athlete.ui.morning.MorningResultScreen
import malteish.athlete.ui.morning.MorningTrendScreen
import malteish.athlete.ui.strength.CatalogueScreen
import malteish.athlete.ui.strength.ExerciseDetailScreen
import malteish.athlete.ui.strength.StrengthDataScreen
import malteish.athlete.ui.strength.StrengthInsightsScreen
import malteish.athlete.ui.strength.TemplateEditScreen
import malteish.athlete.ui.strength.TemplatesScreen
import malteish.athlete.ui.strength.WorkoutScreen

/** The four areas of spec 6; Profile is reached from the top bar. */
enum class Tab(val title: Int, val icon: Int) {
    TODAY(R.string.tab_today, R.drawable.ic_today),
    TRAINING(R.string.tab_training, R.drawable.ic_training),
    INSIGHTS(R.string.tab_insights, R.drawable.ic_insights),
    PLAN(R.string.tab_plan, R.drawable.ic_plan),
}

/** Destinations, encoded as strings so the back stack survives configuration changes. */
sealed interface Route {
    data class Main(val tab: Tab) : Route
    data object Live : Route
    data class Detail(val sessionId: String) : Route
    data object Profile : Route
    data object Sensor : Route
    data object About : Route
    data object ManualEntry : Route
    data class EditSession(val sessionId: String) : Route
    data object Data : Route
    data object Morning : Route
    data class MorningResult(val id: String) : Route
    data object MorningTrend : Route
    data object MorningProtocol : Route
    data class Workout(val id: String) : Route
    data class ExerciseDetail(val ref: String) : Route
    data object Catalogue : Route
    data object Templates : Route
    data class TemplateEdit(val id: String) : Route
    data object StrengthInsights : Route
    data object StrengthData : Route

    fun encode(): String = when (this) {
        is Main -> "main:${tab.name}"
        Live -> "live"
        is Detail -> "detail:$sessionId"
        Profile -> "profile"
        Sensor -> "sensor"
        About -> "about"
        ManualEntry -> "manual"
        is EditSession -> "edit:$sessionId"
        Data -> "data"
        Morning -> "morning"
        is MorningResult -> "morning-result:$id"
        MorningTrend -> "morning-trend"
        MorningProtocol -> "morning-protocol"
        is Workout -> "workout:$id"
        is ExerciseDetail -> "exercise:$ref"
        Catalogue -> "catalogue"
        Templates -> "templates"
        is TemplateEdit -> "template:$id"
        StrengthInsights -> "strength-insights"
        StrengthData -> "strength-data"
    }

    companion object {
        fun decode(s: String): Route = when {
            s.startsWith("main:") -> Main(Tab.valueOf(s.removePrefix("main:")))
            s == "live" -> Live
            s.startsWith("detail:") -> Detail(s.removePrefix("detail:"))
            s == "profile" -> Profile
            s == "sensor" -> Sensor
            s == "about" -> About
            s == "manual" -> ManualEntry
            s.startsWith("edit:") -> EditSession(s.removePrefix("edit:"))
            s == "data" -> Data
            s == "morning" -> Morning
            s.startsWith("morning-result:") -> MorningResult(s.removePrefix("morning-result:"))
            s == "morning-trend" -> MorningTrend
            s == "morning-protocol" -> MorningProtocol
            s.startsWith("workout:") -> Workout(s.removePrefix("workout:"))
            s.startsWith("exercise:") -> ExerciseDetail(s.removePrefix("exercise:"))
            s == "catalogue" -> Catalogue
            s == "templates" -> Templates
            s.startsWith("template:") -> TemplateEdit(s.removePrefix("template:"))
            s == "strength-insights" -> StrengthInsights
            s == "strength-data" -> StrengthData
            else -> Main(Tab.TODAY)
        }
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

    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}

@Composable
fun rememberNavigator(): Navigator {
    val stack = rememberSaveable(
        saver = listSaver<SnapshotStateList<Route>, String>(
            save = { list -> list.map { it.encode() } },
            restore = { saved -> mutableStateListOf<Route>().apply { addAll(saved.map(Route::decode)) } },
        ),
    ) { mutableStateListOf<Route>(Route.Main(Tab.TODAY)) }
    return Navigator(stack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(app: AppViewModel, navigator: Navigator, openLiveRequests: Int, openMorningRequests: Int = 0) {
    LaunchedEffect(openLiveRequests) {
        if (openLiveRequests > 0) navigator.push(Route.Live)
    }
    LaunchedEffect(openMorningRequests) {
        if (openMorningRequests > 0) navigator.push(Route.Morning)
    }
    BackHandler(enabled = navigator.stack.size > 1) { navigator.back() }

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
    CompositionLocalProvider(LocalNavigator provides navigator) { MainScaffold(app, navigator, route) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(app: AppViewModel, navigator: Navigator, route: Route) {
    val live by app.live.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(titleOf(route))) },
                navigationIcon = {
                    if (route !is Route.Main) {
                        IconButton(onClick = { navigator.back() }) {
                            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    if (route is Route.Main) {
                        IconButton(onClick = { navigator.push(Route.Profile) }) {
                            Icon(painterResource(R.drawable.ic_profile), contentDescription = stringResource(R.string.title_profile))
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column {
                if (live.sessionId != null) RunningBanner(app) { navigator.push(Route.Live) }
                if (route is Route.Main) {
                    NavigationBar {
                        Tab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = route.tab == tab,
                                onClick = { navigator.selectTab(tab) },
                                icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                                label = { Text(stringResource(tab.title)) },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        // Edge to edge: the keyboard does not resize the window. The content leaves room for it beyond what the bars
        // already take, so a scrolling screen can still show the focused field (see rememberKeepAboveKeyboard).
        Surface(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), color = MaterialTheme.colorScheme.background) {
            when (route) {
                is Route.Main -> when (route.tab) {
                    Tab.TODAY -> TodayScreen(app, navigator)
                    Tab.TRAINING -> TrainingScreen(app, navigator)
                    Tab.INSIGHTS -> HistoryScreen(app, navigator)
                    Tab.PLAN -> PlanScreen()
                }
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
                is Route.MorningResult -> MorningResultScreen(route.id, viewModel(), onDeleted = { navigator.back() })
                Route.MorningTrend -> MorningTrendScreen(viewModel(), navigator)
                Route.MorningProtocol -> MorningProtocolScreen(viewModel(), onDone = { navigator.back() })
                is Route.Workout -> WorkoutScreen(route.id, viewModel(), navigator)
                is Route.ExerciseDetail -> ExerciseDetailScreen(route.ref, viewModel(), navigator)
                Route.Catalogue -> CatalogueScreen(viewModel(), navigator)
                Route.Templates -> TemplatesScreen(viewModel(), navigator)
                is Route.TemplateEdit -> TemplateEditScreen(route.id, viewModel(), navigator)
                Route.StrengthInsights -> StrengthInsightsScreen(viewModel(), navigator)
                Route.StrengthData -> StrengthDataScreen(viewModel())
            }
        }
    }
}

private fun titleOf(route: Route): Int = when (route) {
    is Route.Main -> route.tab.title
    Route.Live -> R.string.title_live
    is Route.Detail -> R.string.title_session
    Route.Profile -> R.string.title_profile
    Route.Sensor -> R.string.title_sensor
    Route.About -> R.string.title_about
    Route.ManualEntry -> R.string.title_manual
    is Route.EditSession -> R.string.title_edit_session
    Route.Data -> R.string.profile_data
    Route.Morning -> R.string.morning_title
    is Route.MorningResult -> R.string.morning_result_title
    Route.MorningTrend -> R.string.morning_trend_title
    Route.MorningProtocol -> R.string.morning_protocol
    is Route.Workout -> R.string.strength_workout_title
    is Route.ExerciseDetail -> R.string.strength_exercise_title
    Route.Catalogue -> R.string.strength_catalogue
    Route.Templates -> R.string.strength_templates
    is Route.TemplateEdit -> R.string.strength_template_title
    Route.StrengthInsights -> R.string.strength_insights_title
    Route.StrengthData -> R.string.strength_data_title
}

/** The running session is one tap away from every area (spec 6). */
@Composable
private fun RunningBanner(app: AppViewModel, onOpen: () -> Unit) {
    val live by app.live.collectAsStateWithLifecycle()
    val now by ticker(app)
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val stateText = stringResource(
                if (live.state == malteish.athlete.recording.SessionState.PAUSED) R.string.live_paused else R.string.live_recording,
            )
            Text("● $stateText · ${stringResource(Format.sportLabel(live.sport))}", style = MaterialTheme.typography.titleSmall)
            Text(Format.duration(live.activeMs(now)), style = MaterialTheme.typography.titleMedium.tabular())
            Text(stringResource(R.string.action_open), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun PlanScreen() {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(stringResource(R.string.plan_title)) { NotYet(stringResource(R.string.plan_not_yet)) }
    }
}

val ScreenPadding = PaddingValues(16.dp)
