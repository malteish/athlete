package malteish.athlete.training

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import malteish.athlete.data.FieldTestEntity
import malteish.athlete.data.HrZoneSetEntity
import malteish.athlete.data.RestDayEntity
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.data.TrainingDao
import malteish.athlete.recording.Sport
import malteish.athlete.recording.Uuid7

/** Load settings (spec 3.9); stored in the `setting` table so they travel with the backup. */
data class LoadSettings(
    val shortDays: Int = LoadParams.SHORT_DAYS,
    val longDays: Int = LoadParams.LONG_DAYS,
    /** TRIMP is optional; null: off. */
    val trimp: TrimpCoefficients? = null,
)

/** A stored field test with its inputs decoded. */
data class StoredTest(val id: String, val kind: TestKind, val methodVersion: Int, val date: LocalDate, val createdUtcMs: Long, val sessionId: String?, val inputs: Map<String, String>, val note: String?)

@Singleton
class TrainingRepository @Inject constructor(private val dao: TrainingDao, private val settings: SettingDao) {
    fun observeZoneSets(): Flow<List<ZoneSet>> = dao.observeZoneSets().map { rows -> rows.mapNotNull { it.toZoneSet() } }

    suspend fun zoneSets(): List<ZoneSet> = dao.zoneSets().mapNotNull { it.toZoneSet() }

    /** Saves [set] as a new row; zone sets are never changed in place. */
    suspend fun addZoneSet(set: ZoneSet) {
        val now = System.currentTimeMillis()
        dao.insertZoneSet(set.toEntity(Uuid7.generate(now), now))
    }

    suspend fun deleteZoneSet(id: String) = dao.deleteZoneSet(id)

    fun observeRestDays(): Flow<Set<LocalDate>> = dao.observeRestDays().map { rows -> rows.mapNotNull { runCatching { LocalDate.parse(it.localDate) }.getOrNull() }.toSet() }

    suspend fun setRestDay(date: LocalDate, rest: Boolean) {
        if (rest) dao.putRestDay(RestDayEntity(date.toString(), System.currentTimeMillis())) else dao.deleteRestDay(date.toString())
    }

    fun observeTests(): Flow<List<StoredTest>> = dao.observeFieldTests().map { rows ->
        rows.mapNotNull { r ->
            val kind = runCatching { TestKind.valueOf(r.kind) }.getOrNull() ?: return@mapNotNull null
            val date = runCatching { LocalDate.parse(r.localDate) }.getOrNull() ?: return@mapNotNull null
            StoredTest(r.id, kind, r.methodVersion, date, r.createdUtcMs, r.sourceSessionId, decodeInputs(r.inputs), r.note)
        }
    }

    suspend fun saveTest(kind: TestKind, date: LocalDate, sessionId: String?, inputs: Map<String, String>, note: String?) {
        val now = System.currentTimeMillis()
        dao.insertFieldTest(FieldTestEntity(Uuid7.generate(now), kind.name, kind.version, date.toString(), now, sessionId, encodeInputs(inputs), note?.trim()?.ifEmpty { null }))
    }

    suspend fun deleteTest(id: String) = dao.deleteFieldTest(id)

    suspend fun loadSettings(): LoadSettings = LoadSettings(
        shortDays = settings.get(KEY_SHORT)?.toIntOrNull()?.takeIf { it in LoadParams.DAYS_RANGE } ?: LoadParams.SHORT_DAYS,
        longDays = settings.get(KEY_LONG)?.toIntOrNull()?.takeIf { it in LoadParams.DAYS_RANGE } ?: LoadParams.LONG_DAYS,
        trimp = settings.get(KEY_TRIMP)?.let { v -> runCatching { TrimpCoefficients.valueOf(v) }.getOrNull() },
    )

    suspend fun saveLoadSettings(s: LoadSettings) {
        settings.put(SettingEntity(KEY_SHORT, s.shortDays.toString()))
        settings.put(SettingEntity(KEY_LONG, s.longDays.toString()))
        settings.put(SettingEntity(KEY_TRIMP, s.trimp?.name ?: "off"))
    }

    /** Test kinds the user hid from the list (spec 3.9: "bei unpassendem Profil ausblendbar"). */
    suspend fun hiddenTests(): Set<TestKind> =
        settings.get(KEY_HIDDEN).orEmpty().split(',').mapNotNull { n -> runCatching { TestKind.valueOf(n) }.getOrNull() }.toSet()

    suspend fun setHiddenTests(kinds: Set<TestKind>) = settings.put(SettingEntity(KEY_HIDDEN, kinds.joinToString(",") { it.name }))

    companion object {
        const val KEY_SHORT = "load_short_days"
        const val KEY_LONG = "load_long_days"
        const val KEY_TRIMP = "load_trimp"
        const val KEY_HIDDEN = "tests_hidden"

        fun encodeInputs(inputs: Map<String, String>): String =
            inputs.entries.joinToString(";") { (k, v) -> "$k=" + URLEncoder.encode(v, Charsets.UTF_8) }

        fun decodeInputs(text: String): Map<String, String> = text.split(';').filter { it.isNotEmpty() }.mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i) to runCatching { URLDecoder.decode(part.substring(i + 1), Charsets.UTF_8) }.getOrDefault("")
        }.toMap()
    }
}

private fun HrZoneSetEntity.toZoneSet(): ZoneSet? = runCatching {
    ZoneSet(
        id = id, sport = Sport.valueOf(sport), validFrom = LocalDate.parse(validFrom), anchor = ZoneAnchor.valueOf(anchor),
        threshold1Bpm = threshold1Bpm, threshold2Bpm = threshold2Bpm, restBpm = restBpm, maxBpm = maxBpm,
        maxSource = maxSource?.let(MaxSource::valueOf), ageYears = ageYears, scheme = scheme?.let(FiveZoneScheme::valueOf),
        percents = percents.split(',').mapNotNull { it.trim().toDoubleOrNull() }, upperInclusive = upperInclusive,
        source = source, protocol = protocol,
    )
}.getOrNull()

private fun ZoneSet.toEntity(id: String, now: Long) = HrZoneSetEntity(
    id = id, sport = sport.name, validFrom = validFrom.toString(), createdUtcMs = now, anchor = anchor.name,
    threshold1Bpm = threshold1Bpm, threshold2Bpm = threshold2Bpm, restBpm = restBpm, maxBpm = maxBpm, maxSource = maxSource?.name,
    ageYears = ageYears, scheme = scheme?.name, percents = percents.joinToString(",") { it.toString() }, upperInclusive = upperInclusive,
    source = source.trim(), protocol = protocol?.trim()?.ifEmpty { null },
)
