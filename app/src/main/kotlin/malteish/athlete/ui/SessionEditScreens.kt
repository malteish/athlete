package malteish.athlete.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import malteish.athlete.R
import malteish.athlete.data.ManualSession
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEditing
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.toCorrection
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.CorrectionLayer
import malteish.athlete.recording.RecordingEngine
import malteish.athlete.recording.SessionSummaries
import malteish.athlete.recording.Sport

/** Lets screens deep in the tree navigate without passing the navigator through every signature. */
val LocalNavigator = compositionLocalOf<Navigator?> { null }

@HiltViewModel
class ManualEntryViewModel @Inject constructor(
    private val editing: SessionEditing,
    private val engine: RecordingEngine,
) : ViewModel() {
    fun now(): Long = engine.clock.nowUtcMs()

    suspend fun overlapping(entry: ManualSession): List<SessionEntity> = withContext(Dispatchers.IO) {
        editing.overlapping(entry.startUtcMs, entry.endUtcMs)
    }

    suspend fun save(entry: ManualSession): String = withContext(Dispatchers.IO) { editing.createManual(entry, now()) }
}

@HiltViewModel
class SessionEditViewModel @Inject constructor(
    private val editing: SessionEditing,
    private val dao: SessionDao,
    private val summaries: SessionSummaries,
    private val engine: RecordingEngine,
) : ViewModel() {
    private val id = MutableStateFlow<String?>(null)
    private val _recordedDistanceM = MutableStateFlow<Double?>(null)

    /** Distance measured by GPS, before any correction. */
    val recordedDistanceM: StateFlow<Double?> = _recordedDistanceM.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val session: StateFlow<SessionEntity?> = id.filterNotNull().flatMapLatest { dao.observeSession(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val layer: StateFlow<CorrectionLayer?> = id.filterNotNull()
        .flatMapLatest { dao.observeCorrections(it) }
        .map { rows -> CorrectionLayer(rows.mapNotNull { it.toCorrection() }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun load(sessionId: String) {
        if (id.value == sessionId) return
        id.value = sessionId
        viewModelScope.launch(Dispatchers.IO) {
            _recordedDistanceM.value = runCatching { summaries.details(sessionId, engine.clock.nowUtcMs())?.track?.distanceM }.getOrNull()
        }
    }

    fun correct(field: CorrectionField, storedValue: String?) {
        val sessionId = id.value ?: return
        viewModelScope.launch(Dispatchers.IO) { editing.correct(sessionId, field, storedValue, engine.clock.nowUtcMs()) }
    }

    fun revoke(correctionId: String) {
        val sessionId = id.value ?: return
        viewModelScope.launch(Dispatchers.IO) { editing.revoke(sessionId, correctionId, engine.clock.nowUtcMs()) }
    }
}

/** Enter a past session without sensor data (spec 3.3). Overlapping sessions are shown before saving. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualEntryScreen(onSaved: (String) -> Unit) {
    val vm: ManualEntryViewModel = viewModel()
    val scope = rememberCoroutineScope()
    val zone = ZoneId.systemDefault()
    val now = vm.now()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

    var sport by rememberSaveable { mutableStateOf(Sport.RUNNING) }
    var outdoor by rememberSaveable { mutableStateOf(true) }
    var dateEpochDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    var minuteOfDay by rememberSaveable {
        mutableStateOf(Instant.ofEpochMilli(now).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }.let { (it - 60).coerceAtLeast(0) })
    }
    var durationMin by rememberSaveable { mutableStateOf("45") }
    var distanceKm by rememberSaveable { mutableStateOf("") }
    var rpe by rememberSaveable { mutableStateOf<Int?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    var duplicates by remember { mutableStateOf<List<String>?>(null) }
    var saving by remember { mutableStateOf(false) }

    val date = LocalDate.ofEpochDay(dateEpochDay)
    val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
    val distanceStored = distanceKm.trim().takeIf { it.isNotEmpty() }?.let { km ->
        km.replace(',', '.').toDoubleOrNull()?.let { CorrectionField.DISTANCE_M.validate((it * 1000).toString()) }
    }
    val distanceInvalid = distanceKm.isNotBlank() && distanceStored == null
    val entry = durationMin.trim().toLongOrNull()?.let { min ->
        ManualSession(
            sport = sport, outdoor = outdoor, date = date, startTime = time, durationMs = min * 60_000, zone = zone,
            distanceM = distanceStored, rpe = rpe?.toString(), note = CorrectionField.NOTE.validate(note)?.takeIf { it.isNotEmpty() },
        )
    }
    val problem = if (entry == null) ManualSession.Problem.DURATION else entry.problem(now)

    fun save(e: ManualSession) {
        saving = true
        scope.launch {
            val id = runCatching { vm.save(e) }.getOrNull()
            saving = false
            if (id != null) onSaved(id)
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(stringResource(R.string.manual_what)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Sport.entries.forEach { s ->
                    ChoiceChip(selected = sport == s, onClick = { sport = s }, label = { Text(stringResource(Format.sportLabel(s))) })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(selected = outdoor, onClick = { outdoor = true }, label = { Text(stringResource(R.string.env_outdoor)) })
                ChoiceChip(selected = !outdoor, onClick = { outdoor = false }, label = { Text(stringResource(R.string.env_indoor)) })
            }
        }
        SectionCard(stringResource(R.string.manual_when)) {
            val locale = LocalConfiguration.current.locales[0]
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }) {
                    Text(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date))
                }
                OutlinedButton(onClick = { pickTime = true }) {
                    Text(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(time))
                }
            }
            NumberField(stringResource(R.string.manual_duration_min), durationMin, Modifier.fillMaxWidth()) { durationMin = it }
            Muted(stringResource(R.string.manual_zone, zone.id))
            when (problem) {
                ManualSession.Problem.DURATION -> Text(stringResource(R.string.manual_problem_duration), color = MaterialTheme.colorScheme.error)
                ManualSession.Problem.IN_FUTURE -> Text(stringResource(R.string.manual_problem_future), color = MaterialTheme.colorScheme.error)
                null -> Unit
            }
        }
        Disclosure(stringResource(R.string.manual_optional), summary = if (distanceInvalid) stringResource(R.string.edit_distance_invalid) else null) {
            NumberField(stringResource(R.string.edit_distance_km), distanceKm, Modifier.fillMaxWidth(), decimal = true) { distanceKm = it }
            if (distanceInvalid) Text(stringResource(R.string.edit_distance_invalid), color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.edit_rpe), style = MaterialTheme.typography.titleSmall)
            RpeChooser(rpe) { rpe = it }
            OutlinedTextField(
                value = note, onValueChange = { note = it.take(CorrectionField.MAX_NOTE_LENGTH) },
                label = { Text(stringResource(R.string.edit_note)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).then(rememberKeepAboveKeyboard(below = 88.dp)),
            )
        }
        Button(
            enabled = entry != null && problem == null && !distanceInvalid && !saving,
            onClick = {
                val e = entry ?: return@Button
                scope.launch {
                    val overlap = vm.overlapping(e)
                    if (overlap.isEmpty()) save(e) else duplicates = overlap.map { s -> describe(s) }
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text(stringResource(R.string.action_save)) }
        Muted(stringResource(R.string.manual_explain))
    }

    if (pickDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { dateEpochDay = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() }
                    pickDate = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = {
                    minuteOfDay = state.hour * 60 + state.minute
                    pickTime = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text(stringResource(R.string.action_cancel)) } },
            text = { TimePicker(state) },
        )
    }
    duplicates?.let { list ->
        AlertDialog(
            onDismissRequest = { duplicates = null },
            title = { Text(stringResource(R.string.manual_duplicate_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.manual_duplicate_text))
                    list.forEach { Muted(it) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    duplicates = null
                    entry?.let(::save)
                }) { Text(stringResource(R.string.manual_duplicate_save_anyway)) }
            },
            dismissButton = { TextButton(onClick = { duplicates = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun describe(s: SessionEntity): String {
    val zone = runCatching { ZoneId.of(s.timeZone) }.getOrDefault(ZoneId.systemDefault())
    val end = s.endUtcMs ?: s.lastPersistedUtcMs
    return Format.dateTime(s.startUtcMs, zone) + (end?.let { " – " + Format.time(it, zone) } ?: "") + " · " + s.sport.lowercase(Locale.ROOT)
}

/** Exertion 0–10 with labelled anchors (spec 3.1); every value is a labelled radio row, no colour needed. */
@Composable
fun RpeChooser(selected: Int?, onSelect: (Int?) -> Unit) {
    Column {
        (0..10).forEach { v ->
            val anchor = rpeAnchor(v)
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = selected == v, role = Role.RadioButton) { onSelect(if (selected == v) null else v) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == v, onClick = null)
                Text("$v" + (anchor?.let { "  " + stringResource(it) } ?: ""), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Anchors of the category-ratio scale 0–10. */
fun rpeAnchor(v: Int): Int? = when (v) {
    0 -> R.string.rpe_0
    1 -> R.string.rpe_1
    2 -> R.string.rpe_2
    3 -> R.string.rpe_3
    5 -> R.string.rpe_5
    7 -> R.string.rpe_7
    10 -> R.string.rpe_10
    else -> null
}

/**
 * Exertion, note and distance after a session, and corrections later (spec 3.1, 3.3). Every change is a new row in
 * the correction layer; the history below shows all of them and lets the one in force be taken back.
 */
@Composable
fun SessionEditScreen(sessionId: String) {
    val vm: SessionEditViewModel = viewModel(key = "edit-$sessionId")
    LaunchedEffect(sessionId) { vm.load(sessionId) }
    val session by vm.session.collectAsStateWithLifecycle()
    val layer by vm.layer.collectAsStateWithLifecycle()
    val recordedM by vm.recordedDistanceM.collectAsStateWithLifecycle()
    val s = session
    val l = layer
    if (s == null || l == null) {
        Column(Modifier.padding(16.dp)) { Muted("…") }
        return
    }
    val locale = LocalConfiguration.current.locales[0]
    val zone = runCatching { ZoneId.of(s.timeZone) }.getOrDefault(ZoneId.systemDefault())

    var rpe by rememberSaveable(l.rpe()) { mutableStateOf(l.rpe()) }
    var note by rememberSaveable(l.note()) { mutableStateOf(l.note().orEmpty()) }
    val currentKm = l.distanceM(recordedM)?.let { String.format(locale, "%.2f", it / 1000) }.orEmpty()
    var distanceKm by rememberSaveable(currentKm) { mutableStateOf(currentKm) }

    val storedDistance = distanceKm.trim().replace(',', '.').toDoubleOrNull()?.let { CorrectionField.DISTANCE_M.validate((it * 1000).toString()) }
    val invalidDistance = distanceKm.isNotBlank() && storedDistance == null
    val hasChanges = rpe != l.rpe() || note.trim() != l.note().orEmpty() || (storedDistance != null && distanceKm != currentKm)
    val navigator = LocalNavigator.current
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${stringResource(Format.sportLabel(Sport.valueOf(s.sport)))} · ${Format.dateTime(s.startUtcMs, zone)}",
                style = MaterialTheme.typography.titleMedium,
            )

            Disclosure(stringResource(R.string.edit_rpe), summary = rpe?.let { "$it / 10" }, initiallyExpanded = true) {
                RpeChooser(rpe) { rpe = it }
                Button(enabled = rpe != l.rpe(), onClick = { vm.correct(CorrectionField.RPE, rpe?.toString()) }) {
                    Text(stringResource(R.string.action_save))
                }
            }
            Disclosure(stringResource(R.string.edit_note), summary = note.takeIf { it.isNotBlank() }, icon = R.drawable.ic_note) {
                OutlinedTextField(
                    value = note, onValueChange = { note = it.take(CorrectionField.MAX_NOTE_LENGTH) },
                    label = { Text(stringResource(R.string.edit_note)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).then(rememberKeepAboveKeyboard(below = 64.dp)),
                )
                Button(enabled = note.trim() != l.note().orEmpty(), onClick = { vm.correct(CorrectionField.NOTE, CorrectionField.NOTE.validate(note)) }) {
                    Text(stringResource(R.string.action_save))
                }
            }
            Disclosure(stringResource(R.string.edit_distance), summary = currentKm.takeIf { it.isNotBlank() }?.let { "$it km" }) {
                recordedM?.let { MetricRow(stringResource(R.string.edit_distance_recorded), Format.distanceKm(it, locale) + " km", stringResource(R.string.origin_calculated_gps)) }
                NumberField(stringResource(R.string.edit_distance_km), distanceKm, Modifier.fillMaxWidth(), decimal = true) { distanceKm = it }
                if (invalidDistance) Text(stringResource(R.string.edit_distance_invalid), color = MaterialTheme.colorScheme.error)
                Button(enabled = storedDistance != null && distanceKm != currentKm, onClick = { vm.correct(CorrectionField.DISTANCE_M, storedDistance) }) {
                    Text(stringResource(R.string.action_save))
                }
            }
            Disclosure(stringResource(R.string.edit_history)) {
                Muted(stringResource(R.string.edit_explain))
                if (l.history.isEmpty()) Muted(stringResource(R.string.edit_history_empty))
                l.history.asReversed().forEach { c ->
                    HorizontalDivider()
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("${stringResource(fieldLabel(c.field))}: ${displayValue(c.field, c.value, locale)}", style = MaterialTheme.typography.bodyMedium)
                        Muted(stringResource(R.string.edit_history_at, Format.dateTime(c.createdUtcMs)))
                        when {
                            c.revokedUtcMs != null -> Muted(stringResource(R.string.edit_history_revoked, Format.dateTime(c.revokedUtcMs!!)))
                            c.field == CorrectionField.RECORDED_DISTANCE_M -> Muted(stringResource(R.string.edit_history_recorded_kept))
                            l.active(c.field)?.id == c.id -> TextButton(onClick = { vm.revoke(c.id) }) { Text(stringResource(R.string.action_revoke)) }
                            else -> Muted(stringResource(R.string.edit_history_replaced))
                        }
                    }
                }
            }
        }
        if (navigator != null) Surface(color = MaterialTheme.colorScheme.background) {
            Button(
                enabled = !invalidDistance,
                onClick = {
                    if (rpe != l.rpe()) vm.correct(CorrectionField.RPE, rpe?.toString())
                    if (note.trim() != l.note().orEmpty()) vm.correct(CorrectionField.NOTE, CorrectionField.NOTE.validate(note))
                    if (storedDistance != null && distanceKm != currentKm) vm.correct(CorrectionField.DISTANCE_M, storedDistance)
                    navigator.back()
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 54.dp),
            ) { Text(stringResource(if (hasChanges) R.string.ux_save_and_done else R.string.ux_done)) }
        }
    }
}

private fun fieldLabel(f: CorrectionField): Int = when (f) {
    CorrectionField.DISTANCE_M -> R.string.edit_distance
    CorrectionField.RPE -> R.string.edit_rpe
    CorrectionField.NOTE -> R.string.edit_note
    CorrectionField.RECORDED_DISTANCE_M -> R.string.edit_recorded_distance
}

private fun displayValue(f: CorrectionField, value: String?, locale: Locale): String = when {
    value == null -> "–"
    f == CorrectionField.DISTANCE_M || f == CorrectionField.RECORDED_DISTANCE_M -> value.toDoubleOrNull()?.let { Format.distanceKm(it, locale) + " km" } ?: value
    f == CorrectionField.NOTE -> "„" + value.take(80) + (if (value.length > 80) "…" else "") + "“"
    else -> value
}

/**
 * Values entered or corrected after the session (exertion, note, corrected distance), shown on the session page
 * with the way to change them. Kept apart from the figures so the measured values stay as measured.
 */
@Composable
fun SessionEntriesCard(sessionId: String) {
    val vm: SessionEditViewModel = viewModel(key = "edit-$sessionId")
    LaunchedEffect(sessionId) { vm.load(sessionId) }
    val layer by vm.layer.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val navigator = LocalNavigator.current
    val locale = LocalConfiguration.current.locales[0]
    val l = layer ?: return
    SectionCard(stringResource(R.string.edit_card_title)) {
        if (session?.manual == true) Muted(stringResource(R.string.edit_manual_origin))
        MetricRow(stringResource(R.string.edit_rpe), l.rpe()?.let { v -> v.toString() + (rpeAnchor(v)?.let { " (" + stringResource(it) + ")" } ?: "") } ?: "–")
        l.active(CorrectionField.DISTANCE_M)?.let { c ->
            MetricRow(stringResource(R.string.edit_distance), displayValue(CorrectionField.DISTANCE_M, c.value, locale), stringResource(R.string.origin_entered))
        }
        l.note()?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (navigator != null) {
            OutlinedButton(onClick = { navigator.push(Route.EditSession(sessionId)) }) { Text(stringResource(R.string.action_edit_entries)) }
        }
    }
}
