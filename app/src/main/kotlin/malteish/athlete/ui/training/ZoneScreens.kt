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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import malteish.athlete.R
import malteish.athlete.recording.Sport
import malteish.athlete.training.FiveZoneScheme
import malteish.athlete.training.HrZones
import malteish.athlete.training.MaxSource
import malteish.athlete.training.ZoneAnchor
import malteish.athlete.training.ZoneOffer
import malteish.athlete.training.ZoneParams
import malteish.athlete.training.ZoneProblem
import malteish.athlete.training.ZoneResult
import malteish.athlete.training.ZoneSet
import malteish.athlete.training.Zones
import malteish.athlete.ui.ChoiceChip
import malteish.athlete.ui.Disclosure
import malteish.athlete.ui.Format
import malteish.athlete.ui.HrvValues
import malteish.athlete.ui.Muted
import malteish.athlete.ui.Navigator
import malteish.athlete.ui.Route
import malteish.athlete.ui.SectionCard
import malteish.athlete.ui.plan.DateField
import malteish.athlete.ui.plan.PlanTextField
import malteish.athlete.ui.plan.dateText
import malteish.athlete.ui.plan.decimal

/**
 * Range of zone [i] in whole bpm, as heart rate is recorded. The first and last value are both inside the zone, so
 * the text is the same whether boundaries are lower or upper limits (a boundary of 143.99 as an upper limit reads
 * "bis 143", the next zone "144–…"); see [Zones.wholeBpmRange].
 */
@Composable
fun zoneRangeText(zones: Zones, i: Int): String {
    val (lo, hi) = zones.wholeBpmRange(i)
    return when {
        lo != null && hi != null && lo > hi -> stringResource(R.string.zone_empty_range)
        lo == null -> stringResource(R.string.zone_up_to, hi!!.toString())
        hi == null -> stringResource(R.string.zone_from, lo.toString())
        else -> stringResource(R.string.zone_range, lo.toString(), hi.toString())
    }
}

@Composable
fun zoneProblemText(p: ZoneProblem): String = stringResource(
    when (p) {
        ZoneProblem.FRIEL_SPORT -> R.string.friel_sport
        ZoneProblem.NO_THRESHOLD -> R.string.zone_problem_no_threshold
        ZoneProblem.THRESHOLD_IMPLAUSIBLE -> R.string.zone_problem_threshold
        ZoneProblem.THRESHOLDS_NOT_ASCENDING -> R.string.zone_problem_order
        ZoneProblem.REST_IMPLAUSIBLE -> R.string.zone_problem_rest
        ZoneProblem.MAX_IMPLAUSIBLE -> R.string.zone_problem_max
        ZoneProblem.RESERVE_TOO_SMALL -> R.string.zone_problem_reserve
        ZoneProblem.MAX_ESTIMATED_FOR_RESERVE -> R.string.zone_problem_estimated
        ZoneProblem.NO_PERCENTS -> R.string.zone_problem_no_percents
        ZoneProblem.TOO_MANY_PERCENTS -> R.string.zone_problem_too_many_percents
        ZoneProblem.PERCENTS_NOT_ASCENDING -> R.string.zone_problem_percents
        ZoneProblem.SCHEME_ANCHOR_MISMATCH -> R.string.zone_problem_scheme
        ZoneProblem.AGE_OUTSIDE_TANAKA -> R.string.zone_problem_age
    },
)

@Composable
fun schemeName(s: FiveZoneScheme): String = stringResource(
    when (s) {
        FiveZoneScheme.ACSM_HRR -> R.string.zone_scheme_acsm_hrr
        FiveZoneScheme.ACSM_HRMAX -> R.string.zone_scheme_acsm_hrmax
        FiveZoneScheme.EDWARDS_HRMAX -> R.string.zone_scheme_edwards
    },
)

@Composable
fun anchorName(a: ZoneAnchor): String = stringResource(
    when (a) {
        ZoneAnchor.THRESHOLDS -> R.string.zone_anchor_thresholds
        ZoneAnchor.FRIEL_LTHR -> R.string.friel_anchor
        ZoneAnchor.HEART_RATE_RESERVE -> R.string.zone_anchor_reserve
        ZoneAnchor.PERCENT_MAX -> R.string.zone_anchor_max
    },
)

/** The zones of a set as lines, or why there are none. */
@Composable
fun ZoneSetBody(set: ZoneSet) {
    Muted(stringResource(R.string.zone_set_header, dateText(set.validFrom), set.source) + (set.protocol?.let { " · $it" } ?: ""))
    Muted(anchorName(set.anchor) + (set.scheme?.let { " · " + schemeName(it) + " (" + it.citation + ")" } ?: ""))
    val values = buildList {
        set.threshold1Bpm?.let { add(stringResource(R.string.zone_value_t1, it)) }
        set.threshold2Bpm?.let { add(stringResource(R.string.zone_value_t2, it)) }
        set.restBpm?.let { add(stringResource(R.string.zone_value_rest, it)) }
        set.maxBpm?.let {
            add(
                if (set.maxSource == MaxSource.TANAKA) stringResource(R.string.zone_value_max_tanaka, it, set.ageYears ?: 0)
                else stringResource(R.string.zone_value_max, it),
            )
        }
    }
    if (values.isNotEmpty()) Muted(values.joinToString(" · "))
    when (val r = HrZones.zones(set)) {
        is ZoneResult.NotAvailable -> Text(stringResource(R.string.zone_none, zoneProblemText(r.problem)))
        is ZoneResult.Ok -> {
            if (r.onlyOneThreshold) Text(stringResource(R.string.zone_only_one_threshold))
            if (r.estimated) Text(stringResource(R.string.zone_estimated))
            for (i in 0 until r.zones.count) Text(stringResource(R.string.zone_line, r.zones.label(i), zoneRangeText(r.zones, i)))
            Muted(stringResource(if (r.zones.upperInclusive) R.string.zone_bounds_upper else R.string.zone_bounds_lower))
        }
    }
}

/** All zone sets by sport (spec 3.9, 7 "Profil: Bereiche und Schwellen, datiert, je Sportart, mit Quelle"). */
@Composable
fun ZonesScreen(vm: TrainingViewModel, navigator: Navigator) {
    val sets by vm.zoneSets.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = { navigator.push(Route.ZoneEdit("", "")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.zones_new)) }
        val list = sets
        if (list == null) Muted("…")
        else if (list.isEmpty()) Muted(stringResource(R.string.zones_empty))
        Sport.entries.forEach { sport ->
            val forSport = list.orEmpty().filter { it.sport == sport }.sortedByDescending { it.validFrom }
            if (forSport.isEmpty()) return@forEach
            androidx.compose.runtime.key(sport) {
                Disclosure(stringResource(Format.sportLabel(sport))) {
                    val current = HrZones.validOn(forSport, sport, vm.today())
                    forSport.forEach { set ->
                        Text(
                            if (set.id == current?.id) stringResource(R.string.zones_current) else stringResource(R.string.zones_other),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        ZoneSetBody(set)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { navigator.push(Route.ZoneEdit(set.id, "")) }) { Text(stringResource(R.string.zones_copy)) }
                            TextButton(onClick = { deleting = set.id }) { Text(stringResource(R.string.action_delete)) }
                        }
                    }
                }
            }
        }
        Muted(stringResource(R.string.zones_intro))
    }
    deleting?.let { id ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.zones_delete_title)) },
            text = { Text(stringResource(R.string.zones_delete_text)) },
            confirmButton = { TextButton(onClick = { vm.deleteZoneSet(id); deleting = null }) { Text(stringResource(R.string.action_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** A zone change offered by a test result: sport, which value, the new bpm. Encoded as `SPORT|OFFER|bpm|source`. */
data class ZoneChange(val sport: Sport, val offer: ZoneOffer, val bpm: Int, val source: String) {
    fun encode() = listOf(sport.name, offer.name, bpm.toString(), source.replace("|", "/")).joinToString("|")

    companion object {
        fun decode(s: String): ZoneChange? = runCatching {
            val p = s.split('|', limit = 4)
            ZoneChange(Sport.valueOf(p[0]), ZoneOffer.valueOf(p[1]), p[2].toInt(), p.getOrElse(3) { "" })
        }.getOrNull()
    }
}

private fun intOrNull(s: String): Int? = s.trim().toIntOrNull()

/**
 * Enter a new zone set. [baseId] prefills from an existing set (a new set is still saved as a new row); [offer] is a
 * zone change offered by a test result, prefilled and shown, saved only when the user taps save.
 */
@Composable
fun ZoneEditScreen(baseId: String, offer: String, vm: TrainingViewModel, navigator: Navigator) {
    val sets by vm.zoneSets.collectAsStateWithLifecycle()
    val restingOffer by vm.restingOffer.collectAsStateWithLifecycle()
    val all = sets ?: run {
        Muted("…", Modifier.padding(16.dp))
        return
    }
    val change = ZoneChange.decode(offer)
    val base = all.firstOrNull { it.id == baseId } ?: change?.let { c -> HrZones.validOn(all, c.sport, vm.today()) }
    val key = "$baseId/$offer"
    var sport by rememberSaveable(key) { mutableStateOf(change?.sport ?: base?.sport ?: Sport.RUNNING) }
    var validFrom by rememberSaveable(key) { mutableStateOf(vm.today().toString()) }
    var anchor by rememberSaveable(key) { mutableStateOf(base?.anchor ?: ZoneAnchor.THRESHOLDS) }
    var t1 by rememberSaveable(key) { mutableStateOf((if (change?.offer == ZoneOffer.THRESHOLD_1) change.bpm else base?.threshold1Bpm)?.toString().orEmpty()) }
    var t2 by rememberSaveable(key) { mutableStateOf((if (change?.offer == ZoneOffer.THRESHOLD_2) change.bpm else base?.threshold2Bpm)?.toString().orEmpty()) }
    var rest by rememberSaveable(key) { mutableStateOf(base?.restBpm?.toString().orEmpty()) }
    var max by rememberSaveable(key) { mutableStateOf((if (change?.offer == ZoneOffer.MAXIMUM) change.bpm else base?.maxBpm)?.toString().orEmpty()) }
    var tanaka by rememberSaveable(key) { mutableStateOf(change?.offer != ZoneOffer.MAXIMUM && base?.maxSource == MaxSource.TANAKA) }
    var age by rememberSaveable(key) { mutableStateOf(base?.ageYears?.toString().orEmpty()) }
    var scheme by rememberSaveable(key) { mutableStateOf(base?.scheme) }
    var percent1 by rememberSaveable(key) { mutableStateOf(base?.percents?.getOrNull(0)?.toString().orEmpty()) }
    var percent2 by rememberSaveable(key) { mutableStateOf(base?.percents?.getOrNull(1)?.toString().orEmpty()) }
    var upperInclusive by rememberSaveable(key) { mutableStateOf(base?.upperInclusive ?: false) }
    var source by rememberSaveable(key) { mutableStateOf(change?.source ?: base?.source.orEmpty()) }
    var protocol by rememberSaveable(key) { mutableStateOf(if (change != null) "" else base?.protocol.orEmpty()) }

    val date = runCatching { LocalDate.parse(validFrom.trim()) }.getOrNull()
    val tanakaMax = if (tanaka) intOrNull(age)?.let(HrZones::tanakaMax) else null
    val effectiveScheme = scheme?.takeIf { it.anchor == anchor }
    val friel = anchor == ZoneAnchor.FRIEL_LTHR
    val ownPercentages = anchor != ZoneAnchor.THRESHOLDS && !friel && effectiveScheme == null
    val p1 = decimal(percent1)
    val p2 = decimal(percent2)
    val badP1 = ownPercentages && percent1.isNotBlank() && p1 == null
    val badP2 = ownPercentages && percent2.isNotBlank() && p2 == null
    val draft = ZoneSet(
        id = "", sport = sport, validFrom = date ?: vm.today(), anchor = anchor,
        threshold1Bpm = if (friel) null else intOrNull(t1), threshold2Bpm = intOrNull(t2), restBpm = intOrNull(rest),
        maxBpm = if (tanaka) tanakaMax else intOrNull(max),
        maxSource = if (tanaka) MaxSource.TANAKA else intOrNull(max)?.let { MaxSource.ENTERED },
        ageYears = if (tanaka) intOrNull(age) else null,
        scheme = effectiveScheme, percents = if (ownPercentages) listOfNotNull(p1, p2) else emptyList(),
        upperInclusive = !friel && upperInclusive, source = source.trim(), protocol = protocol.trim().ifEmpty { null },
    )
    val result = if (badP1 || badP2) ZoneResult.NotAvailable(ZoneProblem.PERCENTS_NOT_ASCENDING) else HrZones.zones(draft)

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (change != null) {
            SectionCard(stringResource(R.string.zone_offer_title)) {
                Text(
                    stringResource(
                        when (change.offer) {
                            ZoneOffer.MAXIMUM -> R.string.zone_offer_max
                            ZoneOffer.THRESHOLD_1 -> R.string.zone_offer_t1
                            ZoneOffer.THRESHOLD_2 -> R.string.zone_offer_t2
                        },
                        change.bpm,
                    ),
                )
                Muted(stringResource(R.string.zone_offer_hint))
            }
        }
        Muted(stringResource(R.string.zone_edit_intro))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Sport.entries.forEach { s ->
                ChoiceChip(sport == s, onClick = {
                    if (s != sport && friel) t2 = ""
                    sport = s
                }, label = { Text(stringResource(Format.sportLabel(s))) })
            }
        }
        DateField(stringResource(R.string.zone_valid_from), validFrom, { validFrom = it })
        Text(stringResource(R.string.zone_anchor), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ZoneAnchor.entries.forEach { a -> ChoiceChip(anchor == a, onClick = { anchor = a }, label = { Text(anchorName(a)) }) }
        }
        when (anchor) {
            ZoneAnchor.FRIEL_LTHR -> {
                Muted(stringResource(R.string.friel_help))
                PlanTextField(stringResource(R.string.friel_lthr), t2, { t2 = it.take(3) }, number = true)
            }
            ZoneAnchor.THRESHOLDS -> {
                Muted(stringResource(R.string.zone_thresholds_hint))
                PlanTextField(stringResource(R.string.zone_t1), t1, { t1 = it.take(3) }, number = true)
                PlanTextField(stringResource(R.string.zone_t2), t2, { t2 = it.take(3) }, number = true)
            }
            ZoneAnchor.HEART_RATE_RESERVE, ZoneAnchor.PERCENT_MAX -> {
                Text(stringResource(R.string.zone_scheme), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(ownPercentages, onClick = { scheme = null }, label = { Text(stringResource(R.string.zone_own_percents)) })
                    FiveZoneScheme.entries.filter { it.anchor == anchor }.forEach { s ->
                        ChoiceChip(effectiveScheme == s, onClick = { scheme = s }, label = { Text(schemeName(s)) })
                    }
                }
                effectiveScheme?.let { Muted(it.citation) }
                if (ownPercentages) {
                    PlanTextField(stringResource(R.string.zone_percent_1), percent1, { percent1 = it.take(16) }, number = true, isError = badP1)
                    PlanTextField(stringResource(R.string.zone_percent_2), percent2, { percent2 = it.take(16) }, number = true, isError = badP2)
                }
            }
        }
        Text(stringResource(R.string.zone_rest_max), style = MaterialTheme.typography.titleSmall)
        Muted(stringResource(R.string.zone_rest_max_hint, ZoneParams.REST_RANGE.first, ZoneParams.REST_RANGE.last, ZoneParams.MAX_RANGE.first, ZoneParams.MAX_RANGE.last, ZoneParams.MIN_RESERVE_BPM))
        PlanTextField(stringResource(R.string.zone_rest), rest, { rest = it.take(3) }, number = true)
        // The offer comes from the morning measurement: hidden with the eye (spec 3.11), including its button.
        restingOffer?.let { o ->
            HrvValues {
                Muted(stringResource(R.string.zone_rest_offer, o.bpm, o.measurements, dateText(o.from), dateText(o.to)))
                OutlinedButton(onClick = { rest = o.bpm.toString() }) { Text(stringResource(R.string.zone_rest_offer_apply, o.bpm)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(!tanaka, onClick = { tanaka = false }, label = { Text(stringResource(R.string.zone_max_entered)) })
            ChoiceChip(tanaka, onClick = { tanaka = true }, label = { Text(stringResource(R.string.zone_max_tanaka)) })
        }
        if (tanaka) {
            PlanTextField(stringResource(R.string.zone_age), age, { age = it.take(3) }, number = true)
            Muted(
                tanakaMax?.let { stringResource(R.string.zone_tanaka_value, it, ZoneParams.TANAKA_SD_BPM.first, ZoneParams.TANAKA_SD_BPM.last) }
                    ?: stringResource(R.string.zone_tanaka_range, ZoneParams.TANAKA_AGE_RANGE.first, ZoneParams.TANAKA_AGE_RANGE.last),
            )
        } else {
            PlanTextField(stringResource(R.string.zone_max), max, { max = it.take(3) }, number = true)
        }
        if (!friel) {
            Text(stringResource(R.string.zone_bounds), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(!upperInclusive, onClick = { upperInclusive = false }, label = { Text(stringResource(R.string.zone_bounds_lower_short)) })
                ChoiceChip(upperInclusive, onClick = { upperInclusive = true }, label = { Text(stringResource(R.string.zone_bounds_upper_short)) })
            }
        }
        PlanTextField(stringResource(R.string.zone_source), source, { source = it.take(200) })
        PlanTextField(stringResource(R.string.zone_protocol), protocol, { protocol = it.take(500) }, singleLine = false)
        SectionCard(stringResource(R.string.zone_preview)) {
            when (result) {
                is ZoneResult.NotAvailable -> Text(stringResource(R.string.zone_none, zoneProblemText(result.problem)))
                is ZoneResult.Ok -> {
                    if (result.onlyOneThreshold) Text(stringResource(R.string.zone_only_one_threshold))
                    if (result.estimated) Text(stringResource(R.string.zone_estimated))
                    for (i in 0 until result.zones.count) Text(stringResource(R.string.zone_line, result.zones.label(i), zoneRangeText(result.zones, i)))
                }
            }
        }
        Button(
            enabled = date != null && source.isNotBlank() && result is ZoneResult.Ok,
            onClick = { vm.addZoneSet(draft) { navigator.back() } },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.action_save)) }
        if (source.isBlank()) Muted(stringResource(R.string.zone_source_needed))
        OutlinedButton(onClick = { navigator.back() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
    }
}
