package malteish.athlete.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import malteish.athlete.R
import malteish.athlete.plan.KIND_ENDURANCE
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.Sport
import malteish.athlete.recording.paceSecondsPerKm
import malteish.athlete.training.CriticalSpeedResult
import malteish.athlete.training.FieldTestParams
import malteish.athlete.training.FieldTests
import malteish.athlete.training.RockportInput
import malteish.athlete.training.RockportSex
import malteish.athlete.training.StoredTest
import malteish.athlete.training.TalkAnswer
import malteish.athlete.training.TalkStage
import malteish.athlete.training.TestKind
import malteish.athlete.training.TestProblem
import malteish.athlete.training.Trial
import malteish.athlete.training.ZoneOffer
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.plan.DateField
import malteish.athlete.ui.plan.PlanTextField
import malteish.athlete.ui.plan.dateText
import malteish.athlete.ui.plan.decimal

@Composable
fun testName(k: TestKind): String = stringResource(
    when (k) {
        TestKind.HR_PEAK -> R.string.test_peak
        TestKind.TIME_TRIAL_30 -> R.string.test_tt30
        TestKind.TALK -> R.string.test_talk
        TestKind.ROCKPORT -> R.string.test_rockport
        TestKind.COOPER -> R.string.test_cooper
        TestKind.RUN_2400 -> R.string.test_2400
        TestKind.CRITICAL_SPEED -> R.string.test_cs
    },
)

@Composable
private fun testProtocol(k: TestKind): String = stringResource(
    when (k) {
        TestKind.HR_PEAK -> R.string.test_peak_protocol
        TestKind.TIME_TRIAL_30 -> R.string.test_tt30_protocol
        TestKind.TALK -> R.string.test_talk_protocol
        TestKind.ROCKPORT -> R.string.test_rockport_protocol
        TestKind.COOPER -> R.string.test_cooper_protocol
        TestKind.RUN_2400 -> R.string.test_2400_protocol
        TestKind.CRITICAL_SPEED -> R.string.test_cs_protocol
    },
)

@Composable
private fun testReference(k: TestKind): String = stringResource(
    when (k) {
        TestKind.HR_PEAK -> R.string.test_peak_reference
        TestKind.TIME_TRIAL_30 -> R.string.test_tt30_reference
        TestKind.TALK -> R.string.test_talk_reference
        TestKind.ROCKPORT -> R.string.test_rockport_reference
        TestKind.COOPER -> R.string.test_cooper_reference
        TestKind.RUN_2400 -> R.string.test_2400_reference
        TestKind.CRITICAL_SPEED -> R.string.test_cs_reference
    },
)

@Composable
private fun problemText(p: TestProblem): String = stringResource(
    when (p) {
        TestProblem.NO_HR -> R.string.test_problem_no_hr
        TestProblem.TOO_SHORT -> R.string.test_problem_short
        TestProblem.PAUSED -> R.string.test_problem_paused
        TestProblem.TOO_LITTLE_HR -> R.string.test_problem_coverage
        TestProblem.NO_COMFORTABLE_STAGE -> R.string.test_problem_talk
        TestProblem.AGE_OUTSIDE_REFERENCE -> R.string.test_problem_age
        TestProblem.TOO_FEW_TRIALS -> R.string.test_problem_trials
        TestProblem.TRIAL_OUT_OF_RANGE -> R.string.test_problem_trial_range
        TestProblem.DURATIONS_TOO_CLOSE -> R.string.test_problem_durations
        TestProblem.NOT_INCREASING -> R.string.test_problem_increasing
    },
)

/** "m:ss" or plain seconds → seconds. */
fun parseMinSec(text: String): Double? {
    val t = text.trim()
    if (':' in t) {
        val (m, s) = t.split(':', limit = 2)
        val min = m.trim().toIntOrNull() ?: return null
        val sec = decimal(s) ?: return null
        if (min < 0 || sec < 0 || sec >= 60) return null
        return (min * 60.0 + sec).takeIf { it > 0 }
    }
    return decimal(t)?.takeIf { it > 0 }
}

fun minSec(seconds: Double): String {
    val s = seconds.roundToInt()
    return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

private fun f(locale: Locale, v: Double, decimals: Int) = String.format(locale, "%.${decimals}f", v)

internal fun encodeStages(stages: List<TalkStage>) = stages.joinToString(",") { "${it.bpm}:${it.answer.name}" }
internal fun decodeStages(s: String?): List<TalkStage> = s.orEmpty().split(',').mapNotNull { p ->
    val (b, a) = p.split(':', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
    TalkStage(b.toIntOrNull() ?: return@mapNotNull null, runCatching { TalkAnswer.valueOf(a) }.getOrNull() ?: return@mapNotNull null)
}

internal fun encodeTrials(trials: List<Trial>) = trials.joinToString(",") { "${it.distanceM}@${it.timeS}" }
internal fun decodeTrials(s: String?): List<Trial> = s.orEmpty().split(',').mapNotNull { p ->
    val (d, t) = p.split('@', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
    Trial(d.toDoubleOrNull() ?: return@mapNotNull null, t.toDoubleOrNull() ?: return@mapNotNull null)
}

/** One line with the result of a stored test, recomputed from its inputs. */
@Composable
fun testSummary(t: StoredTest, locale: Locale): String {
    val i = t.inputs
    return when (t.kind) {
        TestKind.HR_PEAK -> stringResource(R.string.test_peak_result, i["peak_bpm"] ?: "–")
        TestKind.TIME_TRIAL_30 -> stringResource(R.string.test_tt30_result, i["mean_hr"]?.toDoubleOrNull()?.let { f(locale, it, 1) } ?: "–", i["coverage"] ?: "–")
        TestKind.TALK -> FieldTests.talk(decodeStages(i["stages"]))?.let { stringResource(R.string.test_talk_result, it.lastComfortableBpm, it.stage) }
            ?: problemText(TestProblem.NO_COMFORTABLE_STAGE)
        TestKind.ROCKPORT -> rockportSummary(i, locale)
        TestKind.COOPER -> stringResource(R.string.test_cooper_result, i["distance_m"] ?: "–")
        TestKind.RUN_2400 -> stringResource(R.string.test_2400_result, i["time_s"]?.toDoubleOrNull()?.let(::minSec) ?: "–")
        TestKind.CRITICAL_SPEED -> {
            val trials = decodeTrials(i["trials"])
            val (r, problem) = FieldTests.criticalSpeed(trials)
            if (r == null) problemText(problem!!) else criticalSpeedSummary(trials, r, locale)
        }
    }
}

@Composable
private fun rockportSummary(inputs: Map<String, String>, locale: Locale): String {
    val seconds = inputs["time_s"]?.toDoubleOrNull() ?: return "–"
    val time = stringResource(R.string.test_walk_time, minSec(seconds))
    val age = inputs["age"]?.toIntOrNull()
    if (age != null && age !in FieldTestParams.ROCKPORT_AGE_RANGE) {
        return time + " · " + problemText(TestProblem.AGE_OUTSIDE_REFERENCE)
    }
    val input = rockportInput(inputs) ?: return time + " · " + stringResource(R.string.test_rockport_inputs_missing)
    val result = FieldTests.rockport(input)
    return time + " · " + stringResource(R.string.test_rockport_result, f(locale, result.relativeMlKgMin!!, 1), f(locale, result.absoluteLMin!!, 2))
}

@Composable
private fun criticalSpeedSummary(trials: List<Trial>, r: CriticalSpeedResult, locale: Locale): String {
    val resources = LocalContext.current.resources
    val result = stringResource(R.string.test_cs_result, f(locale, r.csMps, 2), Format.pace(paceSecondsPerKm(r.csMps)), f(locale, r.dPrimeM, 0))
    val fit = stringResource(R.string.test_cs_fit, f(locale, r.rSquared, 4), r.csStandardErrorMps?.let { f(locale, it, 3) } ?: "–")
    val residuals = trials.zip(r.residualsM).map { (t, d) ->
        resources.getString(R.string.test_cs_residual, f(locale, t.distanceM, 0), minSec(t.timeS), f(locale, d, 1))
    }
    return (listOf(result, fit) + residuals).joinToString("\n")
}

private fun rockportInput(i: Map<String, String>): RockportInput? = runCatching {
    RockportInput(i.getValue("time_s").toDouble(), i.getValue("end_hr").toInt(), i.getValue("age").toInt(), i.getValue("weight_kg").toDouble(), RockportSex.valueOf(i.getValue("sex")))
}.getOrNull()

/** The zone change a stored test offers, if it concerns zones (spec 3.9: "Nur Ergebnisse, die Bereiche betreffen"). */
fun zoneChangeOf(t: StoredTest, sourceText: String): ZoneChange? {
    val offer = t.kind.zoneOffer ?: return null
    val sport = t.inputs["sport"]?.let { runCatching { Sport.valueOf(it) }.getOrNull() } ?: return null
    val bpm = when (offer) {
        ZoneOffer.MAXIMUM -> t.inputs["peak_bpm"]?.toIntOrNull()
        ZoneOffer.THRESHOLD_2 -> t.inputs["mean_hr"]?.toDoubleOrNull()?.roundToInt()
        ZoneOffer.THRESHOLD_1 -> FieldTests.talk(decodeStages(t.inputs["stages"]))?.lastComfortableBpm
    } ?: return null
    return ZoneChange(sport, offer, bpm, sourceText)
}

/** The list of tests with their results (spec 3.9 "Tests"). */
@Composable
fun TestsScreen(vm: TrainingViewModel, navigator: Navigator) {
    val tests by vm.tests.collectAsStateWithLifecycle()
    val hidden by vm.hidden.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(stringResource(R.string.tests_intro))
        TestKind.entries.filter { it !in hidden }.forEach { kind ->
            androidx.compose.runtime.key(kind) {
                Disclosure(testName(kind)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { navigator.push(Route.TestEntry(kind.name)) }) { Text(stringResource(R.string.tests_enter)) }
                        TextButton(onClick = { vm.setHidden(kind, true) }) { Text(stringResource(R.string.tests_hide)) }
                    }
                    tests.orEmpty().filter { it.kind == kind }.sortedByDescending { it.date }.forEach { t ->
                        Text(dateText(t.date) + " · " + testSummary(t, locale), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                        t.note?.let { Muted(it) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val source = stringResource(R.string.test_zone_source, testName(t.kind), t.date.toString())
                            zoneChangeOf(t, source)?.let { c ->
                                OutlinedButton(onClick = { navigator.push(Route.ZoneEdit("", c.encode())) }) { Text(stringResource(R.string.tests_offer_zone)) }
                            }
                            TextButton(onClick = { deleting = t.id }) { Text(stringResource(R.string.action_delete)) }
                        }
                    }
                }
            }
        }
        if (hidden.isNotEmpty()) {
            Disclosure(stringResource(R.string.tests_hidden)) {
                hidden.forEach { k -> OutlinedButton(onClick = { vm.setHidden(k, false) }) { Text(stringResource(R.string.tests_show, testName(k))) } }
            }
        }
    }
    deleting?.let { id ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.tests_delete_title)) },
            text = { Text(stringResource(R.string.tests_delete_text)) },
            confirmButton = { TextButton(onClick = { vm.deleteTest(id); deleting = null }) { Text(stringResource(R.string.action_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * Enters one test. Nothing is stored until "Speichern"; "Abbrechen" (or back) leaves no trace (spec 3.9: "Ein
 * abgebrochener Test ändert nichts").
 */
@Composable
fun TestEntryScreen(kindName: String, vm: TrainingViewModel, navigator: Navigator) {
    val kind = runCatching { TestKind.valueOf(kindName) }.getOrNull() ?: return
    val acts by vm.activities.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    var date by rememberSaveable { mutableStateOf(vm.today().toString()) }
    var note by rememberSaveable { mutableStateOf("") }
    var sessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var offset by rememberSaveable { mutableStateOf("0") }
    var sport by rememberSaveable { mutableStateOf(Sport.RUNNING) }
    var stages by rememberSaveable { mutableStateOf("") }
    var stageBpm by rememberSaveable { mutableStateOf("") }
    var stageAnswer by rememberSaveable { mutableStateOf(TalkAnswer.COMFORTABLE) }
    var time by rememberSaveable { mutableStateOf("") }
    var endHr by rememberSaveable { mutableStateOf("") }
    var age by rememberSaveable { mutableStateOf("") }
    var weight by rememberSaveable { mutableStateOf("") }
    var sex by rememberSaveable { mutableStateOf<RockportSex?>(null) }
    var distance by rememberSaveable { mutableStateOf("") }
    var trials by rememberSaveable { mutableStateOf("") }
    var trialDistance by rememberSaveable { mutableStateOf("") }
    var trialTime by rememberSaveable { mutableStateOf("") }
    var details by remember { mutableStateOf<SessionDetails?>(null) }
    LaunchedEffect(sessionId) { details = sessionId?.let { vm.details(it) } }

    val parsedDate = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
    // Inputs to store and the result line, or the reason why it cannot be saved.
    var inputs: Map<String, String>? = null
    var result: String? = null
    when (kind) {
        TestKind.HR_PEAK -> details?.takeIf { it.session.id == sessionId }?.let { d ->
            val p = FieldTests.peak(d.hr, d.active)
            if (p == null) result = stringResource(R.string.test_problem_no_hr)
            else {
                inputs = mapOf("sport" to d.sport.name, "peak_bpm" to p.bpm.toString(), "at_ms" to (p.atUtcMs - d.session.startUtcMs).toString())
                result = stringResource(R.string.test_peak_result, p.bpm.toString()) + " · " + Format.duration(p.atUtcMs - d.session.startUtcMs)
            }
        }
        TestKind.TIME_TRIAL_30 -> details?.takeIf { it.session.id == sessionId }?.let { d ->
            val off = offset.trim().toIntOrNull()?.takeIf { it >= 0 }
            if (off == null) result = stringResource(R.string.test_offset_invalid)
            else {
                val (r, p) = FieldTests.timeTrial30(d.hr, d.active, off * 60_000L)
                if (r == null) result = problemText(p!!)
                else {
                    val cov = f(Locale.ROOT, r.coverage * 100, 0)
                    inputs = mapOf("sport" to d.sport.name, "offset_min" to off.toString(), "mean_hr" to r.meanHr.toString(), "coverage" to cov)
                    result = stringResource(R.string.test_tt30_result, f(locale, r.meanHr, 1), cov)
                }
            }
        }
        TestKind.TALK -> {
            val r = FieldTests.talk(decodeStages(stages))
            if (r != null) {
                inputs = mapOf("sport" to sport.name, "stages" to stages)
                result = stringResource(R.string.test_talk_result, r.lastComfortableBpm, r.stage)
            } else if (stages.isNotEmpty()) result = problemText(TestProblem.NO_COMFORTABLE_STAGE)
        }
        TestKind.ROCKPORT -> {
            val t = parseMinSec(time)
            val hr = endHr.trim().toIntOrNull()?.takeIf { it in 30..250 }
            val a = age.trim().toIntOrNull()?.takeIf { it in 1..120 }
            val w = decimal(weight)?.takeIf { it in 20.0..300.0 }
            val sx = sex
            if (t != null) {
                val walk = buildMap {
                    put("time_s", t.toString())
                    hr?.let { put("end_hr", it.toString()) }
                    a?.let { put("age", it.toString()) }
                    w?.let { put("weight_kg", it.toString()) }
                    sx?.let { put("sex", it.name) }
                }
                inputs = walk
                result = rockportSummary(walk, locale)
            }
        }
        TestKind.COOPER -> decimal(distance)?.takeIf { it > 0 && it < 10_000 }?.let { m ->
            inputs = mapOf("distance_m" to m.roundToInt().toString())
            result = stringResource(R.string.test_cooper_result, m.roundToInt().toString())
        }
        TestKind.RUN_2400 -> parseMinSec(time)?.let { t ->
            inputs = mapOf("time_s" to t.toString())
            result = stringResource(R.string.test_2400_result, minSec(t))
        }
        TestKind.CRITICAL_SPEED -> {
            val list = decodeTrials(trials)
            val (r, problem) = FieldTests.criticalSpeed(list)
            if (r != null) {
                inputs = mapOf("trials" to trials)
                result = criticalSpeedSummary(list, r, locale)
            } else if (list.isNotEmpty()) {
                result = problemText(problem!!)
            }
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(testName(kind), style = MaterialTheme.typography.headlineSmall)
        SectionCard(stringResource(R.string.tests_protocol)) {
            Text(testProtocol(kind))
            Muted(testReference(kind))
            Muted(stringResource(R.string.tests_voluntary))
        }
        DateField(stringResource(R.string.tests_date), date, { date = it })
        when (kind) {
            TestKind.HR_PEAK, TestKind.TIME_TRIAL_30 -> {
                Text(stringResource(R.string.tests_pick_session), style = MaterialTheme.typography.titleSmall)
                val sessions = acts.orEmpty().filter { it.kind == KIND_ENDURANCE && !it.manual }.sortedByDescending { it.startUtcMs }.take(15)
                if (sessions.isEmpty()) Muted(stringResource(R.string.tests_no_sessions))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sessions.forEach { a ->
                        ChoiceChip(sessionId == a.id, onClick = { sessionId = a.id; date = a.localDate.toString() }, label = {
                            Text(dateText(a.localDate) + " · " + stringResource(Format.sportLabel(a.sport ?: Sport.OTHER)) + " · " + Format.duration(a.activeMs ?: 0))
                        })
                    }
                }
                if (kind == TestKind.TIME_TRIAL_30) PlanTextField(stringResource(R.string.test_offset), offset, { offset = it.take(3) }, number = true)
            }
            TestKind.TALK -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Sport.entries.forEach { s -> ChoiceChip(sport == s, onClick = { sport = s }, label = { Text(stringResource(Format.sportLabel(s))) }) }
                }
                Text(stringResource(R.string.test_talk_text), style = MaterialTheme.typography.bodyLarge)
                decodeStages(stages).forEachIndexed { i, s ->
                    Text(stringResource(R.string.test_talk_stage, i + 1, s.bpm, talkAnswerText(s.answer)))
                }
                PlanTextField(stringResource(R.string.test_talk_bpm), stageBpm, { stageBpm = it.take(3) }, number = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TalkAnswer.entries.forEach { a -> ChoiceChip(stageAnswer == a, onClick = { stageAnswer = a }, label = { Text(talkAnswerText(a)) }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val bpm = stageBpm.trim().toIntOrNull()?.takeIf { it in 30..250 }
                    OutlinedButton(enabled = bpm != null, onClick = {
                        stages = encodeStages(decodeStages(stages) + TalkStage(bpm!!, stageAnswer))
                        stageBpm = ""
                    }) { Text(stringResource(R.string.test_talk_add)) }
                    TextButton(enabled = stages.isNotEmpty(), onClick = { stages = encodeStages(decodeStages(stages).dropLast(1)) }) { Text(stringResource(R.string.test_remove_last)) }
                }
            }
            TestKind.ROCKPORT -> {
                PlanTextField(stringResource(R.string.test_walk_time_input), time, { time = it.take(8) })
                PlanTextField(stringResource(R.string.test_end_hr), endHr, { endHr = it.take(3) }, number = true)
                PlanTextField(stringResource(R.string.test_age), age, { age = it.take(3) }, number = true)
                PlanTextField(stringResource(R.string.test_weight), weight, { weight = it.take(6) }, number = true)
                Muted(stringResource(R.string.test_sex_hint))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(sex == RockportSex.MALE, onClick = { sex = RockportSex.MALE }, label = { Text(stringResource(R.string.test_sex_male)) })
                    ChoiceChip(sex == RockportSex.FEMALE, onClick = { sex = RockportSex.FEMALE }, label = { Text(stringResource(R.string.test_sex_female)) })
                }
            }
            TestKind.COOPER -> PlanTextField(stringResource(R.string.test_distance), distance, { distance = it.take(6) }, number = true)
            TestKind.RUN_2400 -> PlanTextField(stringResource(R.string.test_run_time_input), time, { time = it.take(8) })
            TestKind.CRITICAL_SPEED -> {
                Muted(stringResource(R.string.test_cs_rules, FieldTestParams.CS_MIN_TRIALS, FieldTestParams.CS_MIN_S / 60, FieldTestParams.CS_MAX_S / 60, FieldTestParams.CS_MIN_DURATION_STEP_S))
                decodeTrials(trials).forEachIndexed { i, t -> Text(stringResource(R.string.test_cs_trial, i + 1, f(locale, t.distanceM, 0), minSec(t.timeS))) }
                PlanTextField(stringResource(R.string.test_distance), trialDistance, { trialDistance = it.take(6) }, number = true)
                PlanTextField(stringResource(R.string.test_run_time_input), trialTime, { trialTime = it.take(8) })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val d = decimal(trialDistance)?.takeIf { it > 0 }
                    val t = parseMinSec(trialTime)
                    OutlinedButton(enabled = d != null && t != null, onClick = {
                        trials = encodeTrials(decodeTrials(trials) + Trial(d!!, t!!))
                        trialDistance = ""
                        trialTime = ""
                    }) { Text(stringResource(R.string.test_cs_add)) }
                    TextButton(enabled = trials.isNotEmpty(), onClick = { trials = encodeTrials(decodeTrials(trials).dropLast(1)) }) { Text(stringResource(R.string.test_remove_last)) }
                }
            }
        }
        PlanTextField(stringResource(R.string.tests_note), note, { note = it.take(2000) }, singleLine = false)
        SectionCard(stringResource(R.string.tests_result)) {
            Text(result ?: stringResource(R.string.tests_result_missing))
            kind.zoneOffer?.let { Muted(stringResource(R.string.tests_zone_offer_hint)) }
        }
        Button(
            enabled = inputs != null && parsedDate != null,
            onClick = { vm.saveTest(kind, parsedDate!!, sessionId, inputs!!, note) { navigator.back() } },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.action_save)) }
        OutlinedButton(onClick = { navigator.back() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.tests_cancel)) }
    }
}

@Composable
private fun talkAnswerText(a: TalkAnswer): String = stringResource(
    when (a) {
        TalkAnswer.COMFORTABLE -> R.string.talk_comfortable
        TalkAnswer.UNSURE -> R.string.talk_unsure
        TalkAnswer.NOT_COMFORTABLE -> R.string.talk_not_comfortable
    },
)
