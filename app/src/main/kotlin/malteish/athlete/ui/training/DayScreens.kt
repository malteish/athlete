package malteish.athlete.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import malteish.athlete.R
import malteish.athlete.plan.PauseKind
import malteish.athlete.plan.StayReason
import malteish.athlete.training.DayEntry
import malteish.athlete.training.DayRepository
import malteish.athlete.ui.Muted
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.plan.DateField
import malteish.athlete.ui.plan.PlanTextField
import malteish.athlete.ui.plan.PlanViewModel
import malteish.athlete.ui.plan.dateText

/** Day notes and pause markers (spec 3.11, 3.4). */
@HiltViewModel
class DaysViewModel @Inject constructor(private val repo: DayRepository) : ViewModel() {
    val days: StateFlow<List<DayEntry>?> = repo.observeDays().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())

    fun setDay(date: LocalDate, pause: PauseKind?, note: String?) = viewModelScope.launch { repo.setDay(date, pause, note) }

    fun setPause(from: LocalDate, to: LocalDate, pause: PauseKind?) = viewModelScope.launch { repo.setPause(from, to, pause) }
}

@Composable
fun pauseText(k: PauseKind): String = stringResource(
    when (k) {
        PauseKind.SICK -> R.string.pause_sick
        PauseKind.TRAVEL -> R.string.pause_travel
        PauseKind.PAUSE -> R.string.pause_pause
    },
)

/** Days shown in the list, back from today; future entries are always shown. */
private const val LIST_DAYS = 60L
private const val MAX_RANGE_DAYS = 366L

/**
 * One screen for a day's note and pause marker, marking a range of days, the list of entries, and the pause shift
 * proposal for each plan (spec 3.4 "[Ausbau] Verschieben … nach einer Vorschau").
 */
@Composable
fun DaysScreen(vm: DaysViewModel, plan: PlanViewModel) {
    val days by vm.days.collectAsStateWithLifecycle()
    val today = vm.today()
    val byDate = days.orEmpty().associateBy { it.date }
    var dateText by rememberSaveable { mutableStateOf(today.toString()) }
    val date = runCatching { LocalDate.parse(dateText.trim()) }.getOrNull()
    val stored = date?.let { byDate[it] }
    var pause by rememberSaveable(date, stored) { mutableStateOf(stored?.pause) }
    var note by rememberSaveable(date, stored) { mutableStateOf(stored?.note.orEmpty()) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(stringResource(R.string.days_intro))
        SectionCard(stringResource(R.string.days_day)) {
            DateField(stringResource(R.string.days_date), dateText, { dateText = it })
            Text(stringResource(R.string.days_pause), style = MaterialTheme.typography.titleSmall)
            PauseChips(pause) { pause = it }
            PlanTextField(stringResource(R.string.days_note), note, { note = it.take(2_000) }, singleLine = false)
            Button(
                enabled = date != null && (pause != stored?.pause || note.trim() != stored?.note.orEmpty()),
                onClick = { date?.let { vm.setDay(it, pause, note) } },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.action_save)) }
        }
        RangeCard(vm, today)
        SectionCard(stringResource(R.string.days_list)) {
            val shown = days.orEmpty().filter { !it.date.isBefore(today.minusDays(LIST_DAYS)) }.sortedByDescending { it.date }
            if (days == null) Muted("…") else if (shown.isEmpty()) Muted(stringResource(R.string.days_empty))
            shown.forEach { e ->
                Text(dateText(e.date) + (e.pause?.let { " · " + pauseText(it) } ?: ""), style = MaterialTheme.typography.titleSmall)
                e.note?.let { Muted(it) }
            }
        }
        ShiftCard(plan, days.orEmpty().filter { it.pause != null }.map { it.date }.toSet())
    }
}

@Composable
private fun PauseChips(selected: PauseKind?, onSelect: (PauseKind?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.pause_none)) })
        PauseKind.entries.forEach { k -> FilterChip(selected == k, onClick = { onSelect(k) }, label = { Text(pauseText(k)) }) }
    }
}

@Composable
private fun RangeCard(vm: DaysViewModel, today: LocalDate) {
    var from by rememberSaveable { mutableStateOf(today.toString()) }
    var to by rememberSaveable { mutableStateOf(today.toString()) }
    var pause by rememberSaveable { mutableStateOf<PauseKind?>(PauseKind.SICK) }
    val f = runCatching { LocalDate.parse(from.trim()) }.getOrNull()
    val t = runCatching { LocalDate.parse(to.trim()) }.getOrNull()
    val valid = f != null && t != null && ChronoUnit.DAYS.between(f, t) in 0..MAX_RANGE_DAYS
    SectionCard(stringResource(R.string.days_range)) {
        Muted(stringResource(R.string.days_range_hint))
        DateField(stringResource(R.string.days_from), from, { from = it })
        DateField(stringResource(R.string.days_to), to, { to = it })
        PauseChips(pause) { pause = it }
        Button(enabled = valid, onClick = { vm.setPause(f!!, t!!, pause) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (pause == null) R.string.days_range_clear else R.string.days_range_mark))
        }
    }
}

@Composable
private fun stayText(r: StayReason): String = stringResource(
    when (r) {
        StayReason.FIXED -> R.string.shift_stay_fixed
        StayReason.NO_WINDOW -> R.string.shift_stay_no_window
        StayReason.NO_FREE_DAY_IN_WINDOW -> R.string.shift_stay_no_day
    },
)

/** The pause shift proposal of every plan; nothing changes until the user applies it, and it can be undone. */
@Composable
private fun ShiftCard(plan: PlanViewModel, paused: Set<LocalDate>) {
    val data by plan.data.collectAsStateWithLifecycle()
    val d = data ?: return
    var now by remember(d, paused) { mutableStateOf(Instant.ofEpochMilli(plan.now())) }
    SectionCard(stringResource(R.string.shift_title)) {
        Muted(stringResource(R.string.shift_hint))
        var any = false
        d.plans.forEach { p ->
            val lines = d.tracker.pauseShiftAt(p.planId, paused, now)
            if (lines.isEmpty()) return@forEach
            any = true
            Text(p.plan.name, style = MaterialTheme.typography.titleSmall)
            lines.forEach { l ->
                val to = l.to
                Text(
                    if (to != null) stringResource(R.string.shift_move, l.title, dateText(l.from), dateText(to))
                    else stringResource(R.string.shift_stay, l.title, dateText(l.from), stayText(l.stay!!)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            val moves = lines.count { it.to != null }
            if (moves > 0) OutlinedButton(onClick = {
                plan.applyPauseShift(p.planId, p.head.id, lines) { now = Instant.ofEpochMilli(plan.now()) }
            }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.shift_apply, moves))
            }
        }
        if (!any) Muted(stringResource(R.string.shift_nothing))
    }
}
