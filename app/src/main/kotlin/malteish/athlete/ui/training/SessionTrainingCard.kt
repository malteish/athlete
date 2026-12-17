package malteish.athlete.ui.training

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import malteish.athlete.R
import malteish.athlete.recording.CorrectionField
import malteish.athlete.recording.EventType
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.SessionStateMachine
import malteish.athlete.recording.TimedEvent
import malteish.athlete.training.Efficiency
import malteish.athlete.training.EfficiencyParams
import malteish.athlete.training.EfficiencyProblem
import malteish.athlete.training.EfficiencyResult
import malteish.athlete.training.HrZones
import malteish.athlete.training.LoadParams
import malteish.athlete.training.MaxSource
import malteish.athlete.training.RecoveryHr
import malteish.athlete.training.RecoveryMark
import malteish.athlete.training.RecoveryMode
import malteish.athlete.training.RecoveryPosture
import malteish.athlete.training.RecoveryProblem
import malteish.athlete.training.RecoveryResult
import malteish.athlete.training.SubjectiveLoads
import malteish.athlete.training.TimeInZoneCalc
import malteish.athlete.training.Trimp
import malteish.athlete.training.TrimpProblem
import malteish.athlete.training.TrimpResult
import malteish.athlete.training.ZoneParams
import malteish.athlete.training.ZoneResult
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.LocalNavigator
import malteish.athlete.ui.MetricRow
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.SessionEditViewModel
import malteish.athlete.ui.plan.dateText

private fun f(locale: Locale, v: Double, decimals: Int) = String.format(locale, "%.${decimals}f", v)

@Composable
fun trimpProblemText(p: TrimpProblem, coverage: Double?, locale: Locale): String = when (p) {
    TrimpProblem.REST_OR_MAX_IMPLAUSIBLE -> stringResource(R.string.trimp_problem_values)
    TrimpProblem.MAX_ESTIMATED -> stringResource(R.string.trimp_problem_estimated)
    TrimpProblem.TOO_LITTLE_HR -> stringResource(R.string.trimp_problem_coverage, f(locale, (coverage ?: 0.0) * 100, 0), (LoadParams.TRIMP_MIN_COVERAGE * 100).toInt())
    TrimpProblem.NO_ACTIVE_TIME -> stringResource(R.string.trimp_problem_no_time)
}

@Composable
fun postureText(p: RecoveryPosture): String = stringResource(
    when (p) {
        RecoveryPosture.STANDING -> R.string.recovery_standing
        RecoveryPosture.SITTING -> R.string.recovery_sitting
        RecoveryPosture.LYING -> R.string.recovery_lying
        RecoveryPosture.WALKING -> R.string.recovery_walking
    },
)

@Composable
fun modeText(m: RecoveryMode): String = stringResource(if (m == RecoveryMode.PASSIVE) R.string.recovery_passive else R.string.recovery_active)

/**
 * Zones, load and speed per heart rate of one endurance session (spec 3.1 "[Ausbau]", 3.9).
 * Every figure names the setting it rests on (spec 3.8).
 */
@Composable
fun SessionTrainingCard(d: SessionDetails) {
    val vm: TrainingViewModel = viewModel()
    val edit: SessionEditViewModel = viewModel(key = "edit-${d.session.id}")
    LaunchedEffect(d.session.id) { edit.load(d.session.id) }
    val sets by vm.zoneSets.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val layer by edit.layer.collectAsStateWithLifecycle()
    val navigator = LocalNavigator.current
    val locale = LocalConfiguration.current.locales[0]
    val zone = runCatching { ZoneId.of(d.session.timeZone) }.getOrDefault(ZoneId.systemDefault())
    val date = runCatching { LocalDate.parse(d.session.localDate) }.getOrNull() ?: return
    val set = sets?.let { HrZones.validOn(it, d.sport, date) }

    Disclosure(stringResource(R.string.session_zones_title)) {
        when {
            sets == null -> Muted("…")
            set == null -> {
                Muted(stringResource(R.string.session_zones_none, stringResource(Format.sportLabel(d.sport))))
            }
            else -> {
                Muted(stringResource(R.string.session_zones_set, dateText(set.validFrom), set.source))
                when (val r = HrZones.zones(set)) {
                    is ZoneResult.NotAvailable -> Text(stringResource(R.string.zone_none, zoneProblemText(r.problem)))
                    is ZoneResult.Ok -> {
                        if (r.onlyOneThreshold) Muted(stringResource(R.string.zone_only_one_threshold))
                        if (r.estimated) Muted(stringResource(R.string.zone_estimated))
                        val t = remember(d, set) { TimeInZoneCalc.compute(d.hr, d.active, r.zones) }
                        val explain = stringResource(R.string.explain_time_in_zone, (ZoneParams.MAX_SPACING_MS / 1000).toInt(), ZoneParams.VERSION)
                        t.zoneMs.forEachIndexed { i, ms ->
                            MetricRow(
                                stringResource(R.string.zone_line, r.zones.label(i), zoneRangeText(r.zones, i)),
                                Format.duration(ms) + share(ms, t.activeMs, locale),
                                stringResource(R.string.origin_calculated), explain,
                            )
                        }
                        MetricRow(stringResource(R.string.zone_without_hr), Format.duration(t.withoutHrMs) + share(t.withoutHrMs, t.activeMs, locale), stringResource(R.string.origin_calculated), explain)
                    }
                }
            }
        }
        if (navigator != null) OutlinedButton(onClick = { navigator.push(Route.Zones) }) { Text(stringResource(R.string.zones_title)) }
    }

    Disclosure(stringResource(R.string.session_load_title)) {
        val rpe = layer?.rpe()
        val rated = layer?.active(CorrectionField.RPE)?.createdUtcMs
        val load = SubjectiveLoads.of(rpe, d.activeMs, rated)
        MetricRow(
            stringResource(R.string.load_subjective),
            load?.let { stringResource(R.string.load_subjective_value, it.rpe, f(locale, it.minutes, 1), f(locale, it.au, 0)) } ?: stringResource(R.string.load_no_rating),
            load?.ratedUtcMs?.let { stringResource(R.string.load_rated_at, Format.dateTime(it, zone)) } ?: stringResource(R.string.origin_calculated),
            stringResource(R.string.explain_subjective_load, LoadParams.VERSION),
        )
        val s = settings
        if (s?.trimp != null) {
            val r = remember(d, set, s) { Trimp.banister(d.hr, d.active, set?.restBpm, set?.maxBpm, set?.maxSource == MaxSource.TANAKA, s.trimp) }
            MetricRow(
                stringResource(R.string.load_trimp),
                when (r) {
                    is TrimpResult.Ok -> f(locale, r.trimp, 1)
                    is TrimpResult.NotAvailable -> stringResource(R.string.not_given)
                },
                when (r) {
                    is TrimpResult.Ok -> stringResource(R.string.trimp_origin, set?.restBpm ?: 0, set?.maxBpm ?: 0, f(locale, r.coverage * 100, 0), s.trimp.a.toString(), s.trimp.b.toString())
                    is TrimpResult.NotAvailable -> trimpProblemText(r.problem, r.coverage, locale)
                },
                stringResource(R.string.explain_trimp, (LoadParams.TRIMP_MIN_COVERAGE * 100).toInt(), LoadParams.VERSION),
            )
        }
        Muted(stringResource(R.string.load_never_added))
    }

    if (d.track != null) {
        Disclosure(stringResource(R.string.efficiency_title)) {
            when (val r = remember(d) { Efficiency.analyse(d.hr, d.active, d.track.segments) }) {
                is EfficiencyResult.Ok -> {
                    val explain = stringResource(
                        R.string.explain_efficiency, (EfficiencyParams.WARM_UP_MS / 60_000).toInt(), (EfficiencyParams.MIN_SECTION_MS / 60_000).toInt(),
                        (EfficiencyParams.MAX_SPEED_CV * 100).toInt(), (EfficiencyParams.MIN_HR_COVERAGE * 100).toInt(), EfficiencyParams.VERSION,
                    )
                    Muted(stringResource(R.string.efficiency_section, Format.duration(r.startMs - d.session.startUtcMs), Format.duration(r.endMs - d.session.startUtcMs), f(locale, r.speedCv * 100, 1)))
                    MetricRow(stringResource(R.string.efficiency_quotient), stringResource(R.string.efficiency_quotient_value, f(locale, r.quotient, 3)), stringResource(R.string.origin_calculated), explain)
                    MetricRow(
                        stringResource(R.string.efficiency_halves),
                        stringResource(R.string.efficiency_halves_value, f(locale, r.first.quotient, 3), f(locale, r.second.quotient, 3)),
                        stringResource(R.string.efficiency_halves_origin, f(locale, r.first.speedMPerMin, 0), f(locale, r.first.meanHr, 0), f(locale, r.second.speedMPerMin, 0), f(locale, r.second.meanHr, 0)),
                        explain,
                    )
                    MetricRow(stringResource(R.string.efficiency_drift), f(locale, r.driftPercent, 1) + " %", stringResource(R.string.origin_calculated), stringResource(R.string.explain_drift))
                }
                is EfficiencyResult.NotAvailable -> Muted(
                    stringResource(
                        when (r.problem) {
                            EfficiencyProblem.NO_TRACK -> R.string.efficiency_no_track
                            EfficiencyProblem.TOO_SHORT -> R.string.efficiency_too_short
                            EfficiencyProblem.GPS_GAP -> R.string.efficiency_gps_gap
                            EfficiencyProblem.NOT_MOVING -> R.string.efficiency_not_moving
                            EfficiencyProblem.NOT_STEADY -> R.string.efficiency_not_steady
                            EfficiencyProblem.TOO_LITTLE_HR -> R.string.efficiency_too_little_hr
                        },
                    ),
                )
            }
        }
    }
}

/** Recovery measurements are visible even while the session is recording. */
@Composable
fun SessionRecoveryCard(d: SessionDetails) {
    val locale = LocalConfiguration.current.locales[0]
    val marks = remember(d) {
        d.events.filter { it.type == EventType.RECOVERY_START.name }.mapNotNull { e ->
            RecoveryMark.decode(e.utcMs, e.detail)?.let { e.seq to it }
        }
    }
    if (marks.isNotEmpty()) {
        SectionCard(stringResource(R.string.recovery_title)) {
            marks.forEach { (seq, m) ->
                val label = stringResource(R.string.recovery_at, Format.duration(m.endUtcMs - d.session.startUtcMs), postureText(m.posture), modeText(m.mode))
                when (val r = remember(d, seq) {
                    val events = d.events.filter { it.seq > seq }.mapNotNull { e ->
                        runCatching { TimedEvent(EventType.valueOf(e.type), e.utcMs) }.getOrNull()
                    }
                    RecoveryHr.compute(d.hr, m.endUtcMs, events, d.endUtcMs, sessionOpen = SessionStateMachine.isLive(d.state))
                }) {
                    is RecoveryResult.Ok -> MetricRow(
                        label, stringResource(R.string.recovery_value, f(locale, r.dropBpm, 0)),
                        stringResource(R.string.recovery_origin, f(locale, r.atEndBpm, 0), f(locale, r.after60Bpm, 0)),
                        stringResource(R.string.explain_recovery),
                    )
                    is RecoveryResult.NotAvailable -> {
                        val status = stringResource(
                            when (r.problem) {
                                RecoveryProblem.STILL_RUNNING -> R.string.recovery_still_running
                                RecoveryProblem.ENDED_EARLY -> R.string.recovery_ended_early
                                RecoveryProblem.NO_VALUES_AT_END -> R.string.recovery_no_end
                                RecoveryProblem.NO_VALUES_AFTER_60_S -> R.string.recovery_no_after
                            },
                        )
                        if (r.problem == RecoveryProblem.STILL_RUNNING) MetricRow(label, status)
                        else MetricRow(label, stringResource(R.string.not_given), status, stringResource(R.string.explain_recovery))
                    }
                }
            }
        }
    }
}

private fun share(ms: Long, total: Long, locale: Locale): String =
    if (total <= 0) "" else " (" + String.format(locale, "%.0f", ms * 100.0 / total) + " %)"
