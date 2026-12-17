package malteish.athlete.ui.plan

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import malteish.athlete.R
import malteish.athlete.backup.RestoreSwitch
import malteish.athlete.data.LinkedStart
import malteish.athlete.data.PlanDao
import java.util.Locale
import malteish.athlete.plan.Activity
import malteish.athlete.plan.BalanceStatus
import malteish.athlete.plan.EvalActivity
import malteish.athlete.plan.EvalExercise
import malteish.athlete.plan.CountedBy
import malteish.athlete.plan.EvalPlanned
import malteish.athlete.plan.EvalQuotaCount
import malteish.athlete.plan.EvalSet
import malteish.athlete.plan.EvalVolume
import malteish.athlete.plan.EvalWeek
import malteish.athlete.plan.LinkResult
import malteish.athlete.plan.Evaluation
import malteish.athlete.plan.EvaluationOptions
import malteish.athlete.plan.KIND_ENDURANCE
import malteish.athlete.recording.Volumes
import malteish.athlete.strength.Catalogue
import malteish.athlete.strength.effectiveEntries
import malteish.athlete.strength.loadUnit
import malteish.athlete.plan.ApplyResult
import malteish.athlete.plan.Choice
import malteish.athlete.plan.EditOperations
import malteish.athlete.plan.EditResult
import malteish.athlete.plan.Goal
import malteish.athlete.plan.ImportPreview
import malteish.athlete.plan.KIND_STRENGTH
import malteish.athlete.plan.Milestone
import malteish.athlete.plan.PlanData
import malteish.athlete.plan.PlanEdits
import malteish.athlete.plan.PlanError
import malteish.athlete.plan.PlanStore
import malteish.athlete.plan.PreviewResult
import malteish.athlete.plan.ShiftLine
import malteish.athlete.plan.toJson
import malteish.athlete.plan.toTemplate
import malteish.athlete.strength.StrengthRepository

/** State of a plan import as the import screen shows it. */
sealed interface PlanImportUi {
    data object Idle : PlanImportUi
    data object Working : PlanImportUi
    data class Preview(val preview: ImportPreview) : PlanImportUi
    data class Rejected(val errors: List<PlanError>, val report: String) : PlanImportUi
    data class Done(val result: ApplyResult) : PlanImportUi
    data class Failed(val message: String?) : PlanImportUi
}

@HiltViewModel
class PlanViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: PlanStore,
    private val strength: StrengthRepository,
    private val planDao: PlanDao,
    private val days: malteish.athlete.training.DayRepository,
) : ViewModel() {
    /**
     * The plan data while a screen shows it. When a week has ended since it was last stored, it is stored now (the
     * "first evaluation after the week ended", core:plan Quotas.kt); the data then comes again without pending facts.
     */
    val data: StateFlow<PlanData?> = store.data
        // PlanData works out its pending weeks while it is built, on a background thread (PlanStore.data).
        .onEach { d -> if (d.pendingWeeks.isNotEmpty()) viewModelScope.launch { store.closeWeeks() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Days marked as a pause (spec 3.4, 3.11), as ISO dates: open sessions on them count as paused. */
    val benchmarks = days.observeBenchmarks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val pausedDays: StateFlow<Set<String>> = days.observePausedDays().map { set -> set.map { it.toString() }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Every logged workout with corrections applied. */
    val activities: StateFlow<List<Activity>?> = combine(planDao.observeEndurance(), planDao.observeSessionCorrections(), strength.data) { e, c, s ->
        Activity.build(e, c, s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val strengthData = strength.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _import = MutableStateFlow<PlanImportUi>(PlanImportUi.Idle)
    val import: StateFlow<PlanImportUi> = _import.asStateFlow()

    fun now(): Long = store.now()
    fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())

    private fun report(result: ApplyResult) {
        val message = when (result) {
            is ApplyResult.Applied, ApplyResult.NoChange -> null
            is ApplyResult.Invalid -> context.getString(R.string.plan_edit_invalid, result.errors.firstOrNull()?.message.orEmpty())
            ApplyResult.Stale -> context.getString(R.string.plan_edit_stale)
            is ApplyResult.Undecided -> context.getString(R.string.plan_import_undecided, result.changeIds.size)
        }
        message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    private fun refused(reason: String) {
        val text = when (reason) {
            PlanEdits.REFUSED_FIXED_DATE -> R.string.plan_refused_fixed
            PlanEdits.REFUSED_KEY_TAKEN -> R.string.plan_refused_key
            else -> R.string.plan_refused_unknown
        }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    /** Applies a local edit; [onDone] gets true if a revision was stored. */
    fun edit(planId: String, result: EditResult, onDone: (Boolean) -> Unit = {}) {
        when (result) {
            is EditResult.Refused -> {
                refused(result.reason)
                onDone(false)
            }
            is EditResult.Ok -> edit(planId, result.operations, onDone)
        }
    }

    fun edit(planId: String, operations: EditOperations, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val r = store.edit(planId, operations)
            report(r)
            onDone(r is ApplyResult.Applied || r == ApplyResult.NoChange)
        }
    }

    fun applyPauseShift(planId: String, revisionId: String, preview: List<ShiftLine>, onStale: () -> Unit) = viewModelScope.launch {
        when (val result = store.applyPauseShift(planId, revisionId, preview)) {
            ApplyResult.Stale -> {
                onStale()
                Toast.makeText(context, R.string.shift_preview_stale, Toast.LENGTH_LONG).show()
            }
            else -> report(result)
        }
    }

    fun create(name: String, timeZone: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val existing = data.value?.plans?.map { it.planId }.orEmpty().toSet()
            val id = PlanEdits.uniqueKey(name, existing)
            val r = store.create(id, name, timeZone)
            report(r)
            onDone(id.takeIf { r is ApplyResult.Applied })
        }
    }

    fun copy(planId: String, name: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val existing = data.value?.plans?.map { it.planId }.orEmpty().toSet()
            val id = PlanEdits.uniqueKey(name, existing)
            val r = store.copy(planId, id, name)
            report(r)
            onDone(id.takeIf { r is ApplyResult.Applied })
        }
    }

    fun delete(planId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            store.deletePlan(planId)
            onDone()
        }
    }

    fun revert(planId: String) {
        viewModelScope.launch { report(store.revert(planId)) }
    }

    // ------------------------------------------------------------ import and export

    fun importFrom(uri: Uri) {
        _import.value = PlanImportUi.Working
        viewModelScope.launch {
            _import.value = try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        val bytes = input.readNBytes(MAX_IMPORT_BYTES + 1)
                        require(bytes.size <= MAX_IMPORT_BYTES) { "file larger than ${MAX_IMPORT_BYTES / 1_000_000} MB" }
                        bytes.toString(Charsets.UTF_8)
                    }
                }
                when (val p = store.preview(text)) {
                    is PreviewResult.Ready -> PlanImportUi.Preview(p.preview)
                    is PreviewResult.Rejected -> PlanImportUi.Rejected(p.errors, store.errorReport(p.errors))
                }
            } catch (e: Exception) {
                PlanImportUi.Failed(e.message)
            }
        }
    }

    fun applyImport(preview: ImportPreview, choices: Map<String, Choice>) {
        _import.value = PlanImportUi.Working
        viewModelScope.launch {
            _import.value = when (val r = store.apply(preview, choices)) {
                is ApplyResult.Invalid -> PlanImportUi.Rejected(r.errors, store.errorReport(r.errors))
                else -> PlanImportUi.Done(r)
            }
        }
    }

    fun clearImport() {
        _import.value = PlanImportUi.Idle
    }

    fun export(planId: String, uri: Uri, onDone: (Boolean) -> Unit) = write(uri, onDone) { store.export(planId) ?: error("no plan") }

    /** Writes [content] to [uri] (a document the user picked). */
    fun write(uri: Uri, onDone: (Boolean) -> Unit, content: suspend () -> String) {
        viewModelScope.launch {
            val ok = runCatching {
                val text = content()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
            }.isSuccess
            Toast.makeText(context, if (ok) R.string.plan_file_saved else R.string.plan_file_failed, Toast.LENGTH_SHORT).show()
            onDone(ok)
        }
    }

    // ------------------------------------------------------------ start from the plan and links

    /** Prepares the optional plan target for a new endurance recording. */
    fun pinForEnduranceStart(planId: String, sessionKey: String, onPinned: (String?) -> Unit) {
        viewModelScope.launch {
            val target = try {
                store.pin(planId, sessionKey)?.toJson()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PlanViewModel", "Could not pin endurance plan target", e)
                null
            }
            onPinned(target)
        }
    }

    /** Starts a strength workout from a planned session, linked to its pinned target. */
    fun startStrength(planId: String, sessionKey: String, onStarted: (String) -> Unit) {
        viewModelScope.launch {
            val target = store.pin(planId, sessionKey) ?: return@launch
            val id = RestoreSwitch.recordingStart.withLock {
                if (RestoreSwitch.pending(context.filesDir)) {
                    Toast.makeText(context, R.string.restore_pending_blocks_recording, Toast.LENGTH_LONG).show()
                    return@launch
                }
                strength.startFromPlan(target.session.toTemplate("plan", now()), { store.linkRow(it, KIND_STRENGTH, target) })
            }
            when (id) {
                is LinkedStart.Started -> onStarted(id.id)
                LinkedStart.Active -> Toast.makeText(context, R.string.plan_start_strength_active, Toast.LENGTH_LONG).show()
                // Another workout took the session meanwhile: nothing is started, unlinked or otherwise.
                LinkedStart.SessionTaken -> Toast.makeText(context, R.string.plan_session_taken, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The workout was deleted while its page or a dialog was open: nothing was changed, and the user is told so. */
    private fun workoutGone(done: Boolean) {
        if (!done) Toast.makeText(context, R.string.plan_link_workout_gone, Toast.LENGTH_LONG).show()
    }

    fun link(activityId: String, kind: String, planId: String, sessionKey: String) {
        viewModelScope.launch {
            val target = store.pin(planId, sessionKey) ?: return@launch
            when (store.link(activityId, kind, target)) {
                LinkResult.LINKED -> Unit
                LinkResult.WORKOUT_GONE -> workoutGone(false)
                LinkResult.SESSION_TAKEN -> Toast.makeText(context, R.string.plan_session_taken, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun unlink(kind: String, activityId: String) {
        viewModelScope.launch { workoutGone(store.unlink(kind, activityId)) }
    }

    // ------------------------------------------------------------ weekly quotas

    /** The quota no longer applies today (changed meanwhile): nothing is started, and the user is told so. */
    private fun quotaGone() = Toast.makeText(context, R.string.quota_start_gone, Toast.LENGTH_LONG).show()

    /** Starts a strength workout from a quota: its template, pre-filled from last time, counted for the quota. */
    fun startQuotaStrength(planId: String, quotaKey: String, onStarted: (String) -> Unit) {
        viewModelScope.launch {
            val target = store.pinQuota(planId, quotaKey, today(), CountedBy.STARTED) ?: return@launch quotaGone()
            val template = target.quota.strengthTemplateId?.let { id -> strength.snapshot().templates.firstOrNull { it.id == id } }
            if (RestoreSwitch.pending(context.filesDir)) {
                Toast.makeText(context, R.string.restore_pending_blocks_recording, Toast.LENGTH_LONG).show()
                return@launch
            }
            val id = strength.startFromQuota(template, { store.quotaLinkRow(it, KIND_STRENGTH, target) })
            if (id == null) {
                Toast.makeText(context, R.string.plan_start_strength_active, Toast.LENGTH_LONG).show()
                return@launch
            }
            onStarted(id)
        }
    }

    /**
     * Prepares the quota target for a new endurance recording ("other" quotas record as sport other). If the quota no
     * longer applies today (it was changed or removed while the permission dialog was open), [onPinned] is not called:
     * the recording is not started, never started without its link, and the user is told why.
     */
    fun pinQuotaForEnduranceStart(planId: String, quotaKey: String, onPinned: (String) -> Unit) {
        viewModelScope.launch {
            val target = try {
                store.pinQuota(planId, quotaKey, today(), CountedBy.STARTED)?.toJson()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PlanViewModel", "Could not pin quota target", e)
                null
            }
            if (target == null) quotaGone() else onPinned(target)
        }
    }

    /**
     * Saves a quota ([quota] with the key chosen on the screen). A new one gets a fresh key if that one was taken or
     * retired meanwhile (PlanStore.editWithKeys); [onDone] gets the key it was saved under, or null.
     */
    fun putQuota(planId: String, operations: EditOperations, key: String, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val (r, renamed) = store.editWithKeys(planId, operations)
            report(r)
            onDone(if (r is ApplyResult.Applied || r == ApplyResult.NoChange) renamed[key] ?: key else null)
        }
    }

    /** Counts an existing workout on [date] for a quota (spec 3.4: "Nachträglich zuordnen"). */
    fun linkQuota(activityId: String, kind: String, planId: String, quotaKey: String, date: LocalDate) {
        viewModelScope.launch {
            val target = store.pinQuota(planId, quotaKey, date, CountedBy.ASSIGNED) ?: return@launch
            workoutGone(store.linkQuota(activityId, kind, target))
        }
    }

    /** Stops an automatic count ("do not count"); the workout can still be assigned by hand. */
    fun detachAutomatic(activityId: String, kind: String, date: LocalDate) {
        viewModelScope.launch { workoutGone(store.detachAutomatic(activityId, kind, date)) }
    }

    // ------------------------------------------------------------ abilities and goals

    fun addAbility(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { store.addAbility(name) }
    }

    fun saveGoal(goal: Goal, isNew: Boolean, onDone: (String) -> Unit) {
        viewModelScope.launch {
            onDone(store.saveGoal(goal, isNew))
        }
    }

    /** Sets or removes the fallback of [key]; [onRefused] when it would close a cycle (spec 3.6). */
    fun setFallback(key: String, fallbackKey: String?, onRefused: () -> Unit) {
        viewModelScope.launch { if (!store.setFallback(key, fallbackKey)) onRefused() }
    }

    /** Only ever on the user's explicit action (spec 3.6). */
    fun activateFallback(key: String, active: Boolean) {
        viewModelScope.launch { store.activateFallback(key, active) }
    }

    fun deleteGoal(key: String, onDone: () -> Unit) {
        viewModelScope.launch {
            store.deleteGoal(key)
            onDone()
        }
    }

    fun saveMilestone(goalKey: String, milestone: Milestone) {
        viewModelScope.launch { store.saveMilestone(goalKey, milestone) }
    }

    fun deleteMilestone(id: String) {
        viewModelScope.launch { store.deleteMilestone(id) }
    }

    fun addEntry(goalKey: String, date: LocalDate, value: Double, note: String?) {
        viewModelScope.launch { store.addEntry(goalKey, date, value, note) }
    }

    fun deleteEntry(id: String) {
        viewModelScope.launch { store.deleteEntry(id) }
    }

    fun newId(): String = store.newId()

    // ------------------------------------------------------------ evaluation export

    /** The evaluation export for [o] (spec 3.5; docs/formats/evaluation-format.md). Built off the main thread. */
    suspend fun evaluation(o: EvaluationOptions): String = withContext(Dispatchers.Default) {
        // Read fresh from the database, never the flows' cached last values: those stop following Room a few seconds
        // after the screen is left, so they could still hold a distance revoked since. Weeks that ended are stored first,
        // with every export, so it shows them as they will stay. Quotas are counted once for the whole export (PlanData).
        val stored = store.closeWeeks()
        val d = if (o.planVsActual) stored else null
        val sessions = planDao.enduranceSnapshot()
        val strengthNow = strength.snapshot()
        val acts = Activity.build(sessions.endurance, sessions.corrections, strengthNow)
        val catalogue = Catalogue(strengthNow.exercises)
        val language = Locale.getDefault().language
        val list = acts.filter { it.finished && o.contains(it.localDate) }.map { a ->
            val link = d?.link(a.kind, a.id)
            val quota = d?.quotaCount(a.kind, a.id)?.let { EvalQuotaCount(it.planId, it.quotaKey, it.quota.title, it.countedBy) }
            val planned = link?.let { l ->
                EvalPlanned(
                    l.target.planId, l.target.sessionKey, l.target.planRevision, l.target.session.title, l.target.localDate,
                    comparisonOf(l.target.session, a, catalogue),
                )
            }
            val fix = if (o.location && a.kind == KIND_ENDURANCE && a.outdoor == true) planDao.firstFix(a.id) else null
            val exercises = a.workout?.effectiveEntries().orEmpty().map { e ->
                val ex = catalogue[e.exerciseRef]
                val unit = ex?.profile?.let(::loadUnit)
                EvalExercise(
                    e.exerciseRef, ex?.name(language) ?: e.exerciseRef, e.entry.note,
                    e.sets.filter { !it.withdrawn }.map { s ->
                        EvalSet(
                            s.values.reps, s.values.durationS, s.values.distanceM, s.values.loadMilli?.let { it / 1000.0 }, unit,
                            s.flags.warmup, s.flags.drop, s.flags.failure, corrected = s.corrected.isNotEmpty(),
                        )
                    },
                )
            }
            EvalActivity(
                id = a.id, kind = a.kind, localDate = a.localDate, timeZone = a.timeZone, startUtcMs = a.startUtcMs,
                sport = a.sport?.name?.lowercase(), outdoor = a.outdoor, manual = a.manual,
                activeSeconds = a.activeMs?.let { it / 1000 }, elapsedSeconds = a.elapsedMs?.let { it / 1000 },
                distanceMeters = a.distanceM, avgHeartRate = a.avgHr, maxHeartRate = a.maxHr, rpe = a.rpe, note = a.note,
                program = a.program?.encode(), movementSeconds = a.actualEndurance()?.movementSeconds.orEmpty(),
                exercises = exercises, startLatitude = fix?.latitude, startLongitude = fix?.longitude, planned = planned, quota = quota,
            )
        }
        val paused = days.pausedDates().map { it.toString() }.toSet()
        // Each plan's own weeks (core:plan Weeks.kt), the same as on the plan screens.
        val weeks = d?.plans.orEmpty().flatMap { p ->
            d!!.quotas.weeksBetween(p.planId, o.from, o.to).map { w -> d.tracker.weeklyBalance(p.planId, w, paused, d.quotas) }.filter { !it.isEmpty }.map { b ->
                EvalWeek(
                    p.planId, LocalDate.parse(b.weekStart), b.completed, b.planned,
                    b.entries.filter { it.status == BalanceStatus.OPEN }.map { Triple(it.sessionKey, it.localDate, it.target.title) },
                    b.entries.filter { it.status == BalanceStatus.PAUSED }.map { Triple(it.sessionKey, it.localDate, it.target.title) },
                    b.quotas, LocalDate.parse(b.weekEnd),
                )
            }
        }
        val volumes = Volumes.weekly(acts.mapNotNull { a -> a.time?.let { Volumes.Item(a.localDate, it) } }, o.from, o.to).map { v ->
            EvalVolume(v.weekStart, v.time.runMs / 1000, v.time.walkMs / 1000, v.time.aerobicMs / 1000, v.sessions)
        }
        Evaluation.write(o, list, weeks, volumes, now())
    }

    companion object {
        const val MAX_IMPORT_BYTES = 10_000_000
    }
}
