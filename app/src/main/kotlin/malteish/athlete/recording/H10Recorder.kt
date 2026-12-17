package malteish.athlete.recording

import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import malteish.athlete.data.HrSampleEntity
import malteish.athlete.data.SessionDao
import malteish.athlete.data.SessionEntity
import malteish.athlete.data.SessionEventEntity
import malteish.athlete.data.SettingDao
import malteish.athlete.data.SettingEntity
import malteish.athlete.plan.ACTIVITY_ENDURANCE
import malteish.athlete.plan.StoredWeekUpdater
import malteish.athlete.sensor.H10Device

const val H10_SOURCE = "H10_MEMORY"

enum class MemoryState { FREE, RECORDING, STORED, IMPORTED, UNKNOWN }
enum class MemoryAction { REFRESH, START, STOP, IMPORT, ERASE }

data class H10Start(val id: String, val sport: Sport, val zone: ZoneId) {
    val utcMs = Uuid7.unixMillis(id)
    val key = "A" + id.replace("-", "").uppercase()
}

data class MemoryStatus(val device: String, val state: MemoryState, val start: H10Start? = null)

/** The H10 lists an identifier but no reliable start time. Persist intent before the BLE command,
 * including when the acknowledgement is lost. No command is replayed automatically on reconnect. */
@Singleton
class H10Recorder @Inject constructor(
    private val device: H10Device,
    private val sessions: SessionDao,
    private val settings: SettingDao,
    private val weeks: StoredWeekUpdater,
) {
    private val mutex = Mutex()

    private fun setting(id: String) = "h10.start.$id"

    private suspend fun inspect(id: String): MemoryStatus {
        val slot = device.slot(id)
        if (!slot.ongoing && slot.key == null) return MemoryStatus(id, MemoryState.FREE)
        val saved = settings.get(setting(id))
        val start = saved?.let {
            runCatching {
                val (uuid, sport, zone) = it.split('|')
                H10Start(uuid, Sport.valueOf(sport), ZoneId.of(zone))
            }.getOrNull()
        }
        if (start == null || start.key != slot.key) return MemoryStatus(id, MemoryState.UNKNOWN)
        val state = when {
            slot.ongoing -> MemoryState.RECORDING
            sessions.session(start.id) == null -> MemoryState.STORED
            else -> MemoryState.IMPORTED
        }
        return MemoryStatus(id, state, start)
    }

    suspend fun execute(
        id: String,
        action: MemoryAction = MemoryAction.REFRESH,
        expected: MemoryStatus? = null,
        sport: Sport? = null,
    ): MemoryStatus = mutex.withLock {
        val current = inspect(id)
        if (action == MemoryAction.REFRESH) return@withLock current
        check(current == expected)
        when (action) {
            MemoryAction.START -> {
                check(current.state == MemoryState.FREE)
                val start = H10Start(Uuid7.generate(System.currentTimeMillis()), checkNotNull(sport), ZoneId.systemDefault())
                settings.put(SettingEntity(setting(id), "${start.id}|${start.sport}|${start.zone.id}"))
                device.startMemory(id, start.key)
            }
            MemoryAction.STOP -> {
                check(current.state == MemoryState.RECORDING)
                device.stopMemory(id)
            }
            MemoryAction.IMPORT, MemoryAction.ERASE -> {
                val erase = action == MemoryAction.ERASE
                check(current.state == if (erase) MemoryState.IMPORTED else MemoryState.STORED)
                val start = checkNotNull(current.start)
                val values = device.readMemory(id, start.key)
                check(values.isNotEmpty() && values.all { it in 0..255 })
                if (erase) {
                    // Verify the exact raw series again, even after a restore or a process restart.
                    val local = sessions.session(start.id)
                    check(local == session(id, start, values.size))
                    check(sessions.events(start.id).firstOrNull()?.detail == H10_SOURCE)
                    val rows = sessions.hrSamples(start.id)
                    check(rows.size == values.size && rows.indices.all { i ->
                        val row = rows[i]
                        row.seq == i + 2L && row.utcMs == start.utcMs + i * 1000L && row.bpm == values[i]
                    })
                    check(inspect(id) == current)
                    device.clearMemory(id, start.key)
                } else {
                    check(inspect(id) == current)
                    store(id, start, values)
                }
            }
            MemoryAction.REFRESH -> return@withLock current
        }
        inspect(id)
    }

    private fun session(deviceId: String, start: H10Start, count: Int): SessionEntity {
        val end = start.utcMs + count * 1000L
        return SessionEntity(
            id = start.id, sport = start.sport.name, outdoor = false, state = SessionState.FINISHED.name,
            startUtcMs = start.utcMs, endUtcMs = end, timeZone = start.zone.id,
            localDate = Instant.ofEpochMilli(start.utcMs).atZone(start.zone).toLocalDate().toString(),
            lastSeq = count + 2L, lastPersistedUtcMs = end, sensorId = deviceId, sensorName = "Polar H10",
        )
    }

    private suspend fun store(deviceId: String, start: H10Start, values: List<Int>) {
        val session = session(deviceId, start, values.size)
        val events = listOf(
            SessionEventEntity(start.id, 1, EventType.START.name, start.utcMs, 0, H10_SOURCE),
            SessionEventEntity(start.id, session.lastSeq, EventType.STOP.name, session.endUtcMs!!, values.size * 1_000_000_000L, null),
        )
        val rows = values.mapIndexed { i, bpm ->
            HrSampleEntity(start.id, i + 2L, start.utcMs + i * 1000L, i * 1_000_000_000L, bpm, null, null)
        }
        val summary = SessionSummaries.summaryOf(session, events, rows, emptyList(), emptyList(), System.currentTimeMillis())
        weeks.change {
            check(sessions.session(start.id) == null)
            sessions.insertSession(session)
            sessions.insertEvents(events)
            for (batch in rows.asSequence().chunked(500)) sessions.insertHr(batch)
            check(sessions.hrSampleCount(start.id) == rows.size.toLong())
            sessions.upsertSummary(summary)
            activity(ACTIVITY_ENDURANCE, start.id)
        }
    }
}
