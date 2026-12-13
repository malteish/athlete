package malteish.athlete.ui.training

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import malteish.athlete.data.MorningDao
import malteish.athlete.data.MorningListRow
import malteish.athlete.morning.BlindMode
import malteish.athlete.morning.HrvBlindMode
import malteish.athlete.morning.hidesValues
import malteish.athlete.data.PlanDao
import malteish.athlete.plan.Activity
import malteish.athlete.plan.KIND_ENDURANCE
import malteish.athlete.recording.SessionDetails
import malteish.athlete.recording.SessionSummaries
import malteish.athlete.recording.Sport
import malteish.athlete.strength.StrengthRepository
import malteish.athlete.training.DerivedCache
import malteish.athlete.training.HrBand
import malteish.athlete.training.HrZones
import malteish.athlete.training.LoadSettings
import malteish.athlete.training.MaxSource
import malteish.athlete.training.RestingHrOffer
import malteish.athlete.training.RestingHrOffers
import malteish.athlete.training.SimilarHr
import malteish.athlete.training.SimilarHrKey
import malteish.athlete.training.SimilarHrResult
import malteish.athlete.training.StoredTest
import malteish.athlete.training.TestKind
import malteish.athlete.training.TrainingRepository
import malteish.athlete.training.Trimp
import malteish.athlete.training.TrimpKey
import malteish.athlete.training.TrimpResult
import malteish.athlete.training.ZoneSet

/** Zones, load and field tests (spec 3.9). */
@HiltViewModel
class TrainingViewModel @Inject constructor(
    private val repo: TrainingRepository,
    private val summaries: SessionSummaries,
    planDao: PlanDao,
    morningDao: MorningDao,
    blindMode: HrvBlindMode,
    strength: StrengthRepository,
) : ViewModel() {
    val zoneSets: StateFlow<List<ZoneSet>?> = repo.observeZoneSets().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val restDays: StateFlow<Set<LocalDate>?> = repo.observeRestDays().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val tests: StateFlow<List<StoredTest>?> = repo.observeTests().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activities: StateFlow<List<Activity>?> = combine(planDao.observeEndurance(), planDao.observeSessionCorrections(), strength.data) { e, c, s ->
        Activity.build(e, c, s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The resting heart rate offered from the morning measurement (never applied by itself); none in blind mode. */
    val restingOffer: StateFlow<RestingHrOffer?> = combine(morningDao.observeList(), blindMode.mode) { rows, mode ->
        restingOffer(rows, mode, today())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _settings = MutableStateFlow<LoadSettings?>(null)
    val settings: StateFlow<LoadSettings?> = _settings.asStateFlow()

    private val _hidden = MutableStateFlow<Set<TestKind>>(emptySet())
    val hidden: StateFlow<Set<TestKind>> = _hidden.asStateFlow()

    init {
        viewModelScope.launch {
            _settings.value = repo.loadSettings()
            _hidden.value = repo.hiddenTests()
        }
    }

    fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())

    fun addZoneSet(set: ZoneSet, onDone: () -> Unit) = viewModelScope.launch {
        repo.addZoneSet(set)
        onDone()
    }

    fun deleteZoneSet(id: String) = viewModelScope.launch { repo.deleteZoneSet(id) }

    fun setRestDay(date: LocalDate, rest: Boolean) = viewModelScope.launch { repo.setRestDay(date, rest) }

    fun saveSettings(s: LoadSettings) = viewModelScope.launch {
        repo.saveLoadSettings(s)
        _settings.value = s
    }

    fun setHidden(kind: TestKind, hide: Boolean) = viewModelScope.launch {
        val next = if (hide) _hidden.value + kind else _hidden.value - kind
        repo.setHiddenTests(next)
        _hidden.value = next
    }

    fun saveTest(kind: TestKind, date: LocalDate, sessionId: String?, inputs: Map<String, String>, note: String?, onDone: () -> Unit) = viewModelScope.launch {
        repo.saveTest(kind, date, sessionId, inputs, note)
        onDone()
    }

    fun deleteTest(id: String) = viewModelScope.launch { repo.deleteTest(id) }

    suspend fun details(sessionId: String): SessionDetails? = withContext(Dispatchers.IO) { summaries.details(sessionId) }

    /**
     * Uses the full history through [until] so both averages start at the first day with data. Each session's TRIMP
     * is cached per session, recording sequence, durations, resting and maximum value, coefficients and method version
     * ([TrimpKey]), so opening the load view again only reads sessions that are new or changed; and only heart rate
     * and events are read, not the whole session detail.
     */
    suspend fun computeTrimp(acts: List<Activity>, sets: List<ZoneSet>, settings: LoadSettings, until: LocalDate): Map<String, TrimpResult> {
        val coefficients = settings.trimp ?: return emptyMap()
        return withContext(Dispatchers.IO) {
            acts.filter { it.kind == KIND_ENDURANCE && it.sport != null && !it.localDate.isAfter(until) }.mapNotNull { a ->
                val set = HrZones.validOn(sets, a.sport!!, a.localDate)
                if (!HrZones.reservePlausible(set?.restBpm, set?.maxBpm) || set?.maxSource == MaxSource.TANAKA) return@mapNotNull null
                val sequence = a.lastRecordedSequence ?: return@mapNotNull null
                val key = TrimpKey(a.id, sequence, a.activeMs, a.elapsedMs, set!!.restBpm!!, set.maxBpm!!, coefficients)
                val r = trimpCache.getOrCompute(key) {
                    val d = summaries.light(a.id) ?: return@getOrCompute null
                    if (d.session.lastSeq != sequence) return@getOrCompute null
                    Trimp.banister(d.hr, d.active, set.restBpm, set.maxBpm, false, coefficients)
                } ?: return@mapNotNull null
                a.id to r
            }.toMap()
        }
    }

    /**
     * Speed at similar heart rate (docs/methods/speed-at-similar-hr.md) for every finished outdoor session of [sport]
     * with sensor data, oldest first; cached per session, band and method version like TRIMP.
     */
    suspend fun computeSimilarHr(acts: List<Activity>, sport: Sport, band: HrBand): List<Pair<Activity, SimilarHrResult>> = withContext(Dispatchers.IO) {
        acts.filter { it.kind == KIND_ENDURANCE && it.sport == sport && it.outdoor == true && it.finished && !it.manual }
            .sortedBy { it.startUtcMs }
            .mapNotNull { a ->
                val sequence = a.lastRecordedSequence ?: return@mapNotNull null
                val r = similarHrCache.getOrCompute(SimilarHrKey(a.id, sequence, a.activeMs, a.elapsedMs, band)) {
                    val d = summaries.light(a.id, withTrack = true) ?: return@getOrCompute null
                    if (d.session.lastSeq != sequence) return@getOrCompute null
                    SimilarHr.session(d.hr, d.active, d.track?.segments.orEmpty(), band)
                } ?: return@mapNotNull null
                a to r
            }
    }

    companion object {
        /** Lives as long as the process; see [DerivedCache]. */
        private val trimpCache = DerivedCache<TrimpKey, TrimpResult>()
        private val similarHrCache = DerivedCache<SimilarHrKey, SimilarHrResult>()
    }
}

/** The resting heart rate the zone editor offers from morning measurements; null while blind mode hides values. */
internal fun restingOffer(rows: List<MorningListRow>, mode: BlindMode, today: LocalDate): RestingHrOffer? {
    if (mode.hidesValues) return null
    val values = rows.filter { it.restingHrValid == true && it.restingHrBpm != null }
        .mapNotNull { r -> runCatching { LocalDate.parse(r.localDate) to r.restingHrBpm!! }.getOrNull() }
    return RestingHrOffers.offer(values, today)
}
