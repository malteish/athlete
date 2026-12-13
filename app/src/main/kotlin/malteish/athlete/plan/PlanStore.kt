package malteish.athlete.plan

import androidx.room3.withWriteTransaction
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import malteish.athlete.data.ActivityRow
import malteish.athlete.data.AppDatabase
import malteish.athlete.data.LINK_QUOTA
import malteish.athlete.data.StrengthTemplateEntity
import malteish.athlete.data.GoalEntity
import malteish.athlete.data.GoalEntryEntity
import malteish.athlete.data.GoalMilestoneEntity
import malteish.athlete.data.PlanAbilityEntity
import malteish.athlete.data.PlanDao
import malteish.athlete.data.PlanDocumentEntity
import malteish.athlete.data.PlanKeyEntity
import malteish.athlete.data.PlanLinkEntity
import malteish.athlete.data.PlanRevisionEntity
import malteish.athlete.data.PlanRows
import malteish.athlete.data.PlanWeekEntity
import malteish.athlete.data.StrengthDao
import malteish.athlete.data.StrengthExerciseEntity
import malteish.athlete.data.toExercise
import malteish.athlete.recording.Uuid7
import malteish.athlete.strength.Catalogue
import malteish.athlete.training.DayRepository

/** The ability tags suggested by the spec (3.4); built in, like the exercise catalogue. Never rename an id. */
object BuiltinAbilities {
    const val NAMESPACE = "athlete"
    private val list = listOf(
        Triple("aerobic-base", "Aerobic base", "Aerobe Basis"),
        Triple("max-strength", "Maximum strength", "Maximalkraft"),
        Triple("strength-endurance", "Strength endurance", "Kraftausdauer"),
        Triple("pulling", "Pulling strength", "Zugkraft"),
        Triple("grip", "Grip", "Griff"),
        Triple("carrying", "Carrying", "Tragen"),
        Triple("jumping", "Jumping power", "Sprungkraft"),
        Triple("mobility", "Mobility", "Beweglichkeit"),
        Triple("technique", "Technique", "Technik"),
    )

    fun abilities(language: String): List<CatalogAbility> =
        list.map { (id, en, de) -> CatalogAbility("$NAMESPACE:$id", if (language == "de") de else en) }
}

/** A link in force between an activity and a planned session. */
data class PlanLink(val row: PlanLinkEntity, val target: TargetVersion)

/** Where a dated session stands ([PlanData.sessionStatus]). */
enum class SessionStatus { OPEN, RUNNING, DONE }

/** What [PlanStore.link] did. */
enum class LinkResult {
    LINKED,

    /** The workout no longer exists (deleted while a dialog was open); nothing was written. */
    WORKOUT_GONE,

    /** Another workout holds the dated session already; nothing was written and the workout keeps its link. */
    SESSION_TAKEN,
}

/** One plan with its history. */
data class PlanInfo(val planId: String, val head: Revision, val revisions: List<Revision>) {
    val plan: Plan by lazy { head.state.toPlan() }
    val sessions: List<Session> by lazy { head.state.sessions() }
    val quotas: List<Quota> by lazy { head.state.quotas() }
}

/** Everything the plan screens show, read from the database at [now]. Weeks, quotas and counts are worked out once. */
class PlanData(
    rows: PlanRows,
    activityRows: List<ActivityRow>,
    val catalog: Catalog,
    now: Long,
) {
    private fun ref(row: PlanLinkEntity) = ActivityRef(row.activityKind, row.activityId)

    /** Every workout as quota counting sees it. */
    val activities: List<PlanActivity> = activityRows.mapNotNull { PlanStore.planActivity(it) }

    /** Every workout that exists, by kind and ID: an endurance session and a strength workout may share an ID. */
    private val refs = activityRows.map { ActivityRef(it.kind, it.id) }.toSet()
    private val finished = activities.filter { it.finished }.map { it.ref }.toSet()

    /** The link row in force for each existing activity: its newest row that is not revoked. */
    private val inForce: Map<ActivityRef, PlanLinkEntity> = PlanStore.inForce(rows.links, refs)

    /** Links to dated sessions in force; links to deleted activities are left out. */
    val links: Map<ActivityRef, PlanLink> = inForce.filterValues { it.targetType != LINK_QUOTA }.mapNotNull { (activity, row) ->
        runCatching { activity to PlanLink(row, targetVersionFromJson(row.target)) }.getOrNull()
    }.toMap()

    /** Links to weekly quotas in force (started from the quota, assigned afterwards, or an automatic count pinned). */
    val quotaLinks: Map<ActivityRef, QuotaLink> = PlanStore.quotaLinks(inForce)

    /**
     * Only a finished workout completes a dated session in Soll-Ist, as for quotas: a recording or strength workout
     * started from the session that is still running is linked, but not done yet.
     */
    val repository: SnapshotPlanRepository =
        PlanStore.repository(rows, links.filterKeys { it in finished }.values, quotaLinks.values, rows.links.map(::ref).toSet())

    /** Stored weeks whose content could not be read: kept with their boundaries, never written over (PlanStore). */
    val unreadableWeeks: List<String> = rows.weeks.filter { runCatching { closedWeekFromJson(it.content) }.isFailure }.map { "${it.planId}/${it.startDate}" }

    /** [week] of [planId] is stored, but its record cannot be read: screens say so instead of showing an empty week. */
    fun unreadable(planId: String, week: PlanWeek): Boolean = "$planId/${week.start}" in unreadableWeeks

    val plans: List<PlanInfo> = repository.planIds().map { id -> PlanInfo(id, repository.head(id)!!, repository.revisions(id)) }
        .sortedBy { it.plan.name.lowercase() }

    val tracker = PlanTracker(repository, { catalog }, { now }, { activities }, snapshot = true)

    /** Weeks, quotas and counts (core:plan Quotas.kt), worked out here, off the main thread. */
    val quotas: QuotaBook = tracker.quotas()

    /**
     * Weeks that have ended and are not stored yet, worked out here, off the main thread. Only to see whether there is
     * something to store: [PlanStore.closeWeeks] stores them with the pause markers it reads itself.
     */
    val pendingWeeks: List<ClosedWeek> = quotas.pendingWeeks()

    /**
     * Soll-Ist of plan [planId] (spec 3.8): every week with planned sessions or weekly quotas, in the plan's own weeks
     * (core:plan Weeks.kt). Weekly quotas have no dates: from the plan's first day on this installation (no earlier
     * week asks for anything) up to [today] or the last stored week, whichever is later (a clock set back hides no
     * stored week), as long as the plan has or had quotas or a workout was counted for one. Stored weeks are shown
     * from their records. Heavy: call it off the main thread.
     */
    fun planVsActual(planId: String, paused: Set<String>, today: LocalDate): List<WeeklyBalance> {
        val info = plan(planId) ?: return emptyList()
        val hadQuotas = info.revisions.any { r -> r.state.entities.keys.any { it.kind == EntityKind.QUOTA } } ||
            quotaLinks.values.any { it.target.planId == planId } || quotas.closedWeeks(planId).any { it.counts.isNotEmpty() }
        val stored = quotas.closedWeeks(planId).filter {
            it.sessions.isNotEmpty() || it.counts.isNotEmpty() || it.quotas.isNotEmpty() || "${it.planId}/${it.start}" in unreadableWeeks
        }
        val lastStored = stored.lastOrNull()?.week?.end
        val dates = info.sessions.mapNotNull { runCatching { LocalDate.parse(it.localDate) }.getOrNull() } +
            repository.completions(planId).mapNotNull { runCatching { LocalDate.parse(it.target.localDate) }.getOrNull() } +
            stored.map { it.week.start } +
            (if (hadQuotas) listOfNotNull(quotas.firstDay(planId), if (lastStored != null && lastStored.isAfter(today)) lastStored else today) else emptyList())
        if (dates.isEmpty()) return emptyList()
        // A stored week whose record cannot be read is kept in the list, so the screen can say so.
        return quotas.weeksBetween(planId, dates.min(), dates.max()).map { tracker.weeklyBalance(planId, it, paused, quotas) }
            .filter { !it.isEmpty || unreadable(planId, PlanWeek(LocalDate.parse(it.weekStart), LocalDate.parse(it.weekEnd))) }
    }

    fun link(kind: String, activityId: String): PlanLink? = links[ActivityRef(kind, activityId)]

    fun quotaLink(kind: String, activityId: String): QuotaLink? = quotaLinks[ActivityRef(kind, activityId)]

    /** What the workout counts for as a quota: a stored link or an automatic match. */
    fun quotaCount(kind: String, activityId: String): QuotaCountOf? = quotas.countOf(ActivityRef(kind, activityId))

    fun templateName(id: String?): String? = id?.let { catalog.template(it)?.name }

    /**
     * The quotas of several plans a workout fits, when that is why it counts for none of them: it waits for the user
     * to assign it (core:plan Quotas.kt). Empty otherwise.
     */
    fun undecided(kind: String, activityId: String): List<Pair<PlanInfo, WeekQuota>> =
        quotas.undecided(ActivityRef(kind, activityId)).mapNotNull { (set, q) -> plan(set.planId)?.let { it to q } }

    /** The week of [date] in plan [planId] (core:plan Weeks.kt): the one definition every screen and export uses. */
    fun weekOf(planId: String, date: LocalDate): PlanWeek = quotas.weekOf(planId, date)

    /**
     * The quotas a workout on [date] can be assigned to: of each plan, the quotas of that workout's week that apply
     * on that day, with that week's progress (a stored week as it was stored). Heavy: call it off the main thread.
     */
    fun assignable(date: LocalDate, pausedDays: Set<String>): List<Pair<PlanInfo, QuotaBalance>> {
        val offered = quotas.assignable(date).map { (set, q) -> set.planId to q.internalId }.toSet()
        return plans.flatMap { p ->
            quotas.balance(p.planId, weekOf(p.planId, date), pausedDays).filter { (p.planId to it.quotaInternalId) in offered }.map { p to it }
        }
    }

    /** Every quota key [planId] ever had; a new quota never gets one of them (core:plan PlanEdits.newQuotaKey). */
    fun quotaKeysEver(planId: String): Set<String> = repository.quotaKeys(planId)

    val goals: List<Goal> = rows.goals.map { g -> g.toGoal(rows.milestones.filter { it.goalKey == g.key }) }
    val goalEntries: Map<String, List<GoalEntry>> = rows.entries.groupBy { it.goalKey }
        .mapValues { (_, list) -> list.map { GoalEntry(it.id, LocalDate.parse(it.localDate), it.value, it.note) } }
    val customAbilities: List<PlanAbilityEntity> = rows.abilities

    fun plan(planId: String): PlanInfo? = plans.firstOrNull { it.planId == planId }

    /** The activity linked to a planned session (by internal ID), if any. */
    fun activityFor(planId: String, sessionInternalId: String): ActivityRef? =
        links.entries.firstOrNull { it.value.target.planId == planId && it.value.target.sessionInternalId == sessionInternalId }?.key

    fun internalId(planId: String, sessionKey: String): String? = repository.internalId(planId, EntityId(EntityKind.SESSION, sessionKey))

    /** Whether [ref] is a finished workout: only a finished one completes a dated session or counts for a quota. */
    fun isFinished(ref: ActivityRef): Boolean = ref in finished

    /**
     * Where dated session [sessionKey] of [planId] stands: open, linked to a workout still running or interrupted, or
     * done by a finished one. Only an open session can be assigned; a running one is held as well.
     */
    fun sessionStatus(planId: String, sessionKey: String): SessionStatus {
        val linked = internalId(planId, sessionKey)?.let { activityFor(planId, it) } ?: return SessionStatus.OPEN
        return if (isFinished(linked)) SessionStatus.DONE else SessionStatus.RUNNING
    }

    fun exerciseName(ref: String): String = catalog.exercise(ref)?.name ?: ref
    fun abilityName(ref: String): String = catalog.abilities.firstOrNull { it.ref == ref }?.name ?: ref
    fun goalTitle(ref: String): String = catalog.goals.firstOrNull { it.ref == ref }?.title ?: ref
}

private fun GoalEntity.toGoal(milestones: List<GoalMilestoneEntity>) = Goal(
    key = key, title = title, type = GoalType.byId(type) ?: GoalType.PERFORMANCE, metric = metric, unit = unit,
    direction = Direction.byId(direction) ?: Direction.AT_LEAST, targetValue = targetValue,
    windowStart = windowStart?.let(LocalDate::parse), windowEnd = windowEnd?.let(LocalDate::parse),
    requiredWeeks = requiredWeeks, minCoverage = minCoverage, eventDate = eventDate?.let(LocalDate::parse),
    eventDetails = eventDetails, notes = notes, closed = closed,
    fallbackKey = fallbackKey, fallbackActivatedUtcMs = fallbackActivatedUtcMs,
    milestones = milestones.map { Milestone(it.id, it.title, LocalDate.parse(it.date), it.targetValue, it.doneUtcMs != null) },
)

/**
 * Plans in the database (spec 3.4, 3.5). Every change loads the plan rows, lets core:plan decide, and writes what it
 * committed in one write transaction, all under one lock, so two changes cannot both build on the same head. Each
 * operation samples the clock once: closing the weeks that have ended, the plan revision and every row it writes use
 * that one instant.
 */
@Singleton
class PlanStore @Inject constructor(
    private val dao: PlanDao,
    private val strengthDao: StrengthDao,
    private val days: DayRepository,
    private val database: AppDatabase,
    private val updater: StoredWeekUpdater,
) {
    var now: () -> Long = System::currentTimeMillis
    private val lock = Mutex()

    fun newId(): String = Uuid7.generate(now())

    /** Plan data as it changes; built (with all quota counting) on a background thread, never on the main thread. */
    @Suppress("UNCHECKED_CAST")
    val data: Flow<PlanData> = combine(
        dao.observeRevisions(), dao.observeKeys(), dao.observeDocuments(), dao.observeLinks(), dao.observeAbilities(),
        dao.observeGoals(), dao.observeMilestones(), dao.observeEntries(), dao.observeActivities(), strengthDao.observeExercises(),
        strengthDao.observeTemplates(), dao.observeWeeks(),
    ) { a ->
        val rows = PlanRows(
            revisions = a[0] as List<PlanRevisionEntity>, keys = a[1] as List<PlanKeyEntity>, documents = a[2] as List<PlanDocumentEntity>,
            links = a[3] as List<PlanLinkEntity>, abilities = a[4] as List<PlanAbilityEntity>, goals = a[5] as List<GoalEntity>,
            milestones = a[6] as List<GoalMilestoneEntity>, entries = a[7] as List<GoalEntryEntity>, weeks = a[11] as List<PlanWeekEntity>,
        )
        PlanData(rows, a[8] as List<ActivityRow>, catalog(rows, a[9] as List<StrengthExerciseEntity>, a[10] as List<StrengthTemplateEntity>), now())
    }.flowOn(Dispatchers.Default)

    private fun catalog(rows: PlanRows, exercises: List<StrengthExerciseEntity>, templates: List<StrengthTemplateEntity>): Catalog =
        planCatalog(rows, exercises, templates)

    /** A plan change at one instant, in one write transaction with closing the weeks that ended before it. */
    private suspend fun <T> transact(block: (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T = lock.withLock {
        val t = now()
        database.withWriteTransaction {
            commitPlanChange(t) { exchange, tracker, repo -> withContext(Dispatchers.Default) { block(exchange, tracker, repo) } }
        }
    }

    /** Reads the plans at one instant after storing the weeks that ended before it; writes nothing else. */
    private suspend fun <T> read(block: (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T = lock.withLock {
        val t = now()
        val data = database.withWriteTransaction { closeLocked(t) }
        val repo = data.repository
        withContext(Dispatchers.Default) {
            block(PlanExchange(repo, { data.catalog }, { t }, ::newId), PlanTracker(repo, { data.catalog }, { t }, { data.activities }), repo)
        }
    }

    /**
     * Stores every week that has ended by [t] and is not stored yet, as the running week showed it (core:plan
     * QuotaBook.pendingWeeks) with the pause markers as they are. The caller holds [lock] and is inside a write
     * transaction, so what is read and what is written belong together.
     */
    private suspend fun closeLocked(t: Long): PlanData {
        val data = loadPlanData(database, t)
        if (data.pendingWeeks.isEmpty()) return data
        val paused = days.pausedDates()
        val weeks = withContext(Dispatchers.Default) { data.quotas.pendingWeeks(paused) }
        dao.upsertWeeks(weeks.map { it.toRow() })
        return loadPlanData(database, t)
    }

    /**
     * Stores every week that has ended (core:plan Quotas.kt). Done on app start, at the first evaluation after a week
     * ended, before every plan change, template or exercise change, export and backup, so no later change rewrites a
     * finished week.
     */
    suspend fun closeWeeks(): PlanData = lock.withLock {
        val t = now()
        database.withWriteTransaction { closeLocked(t) }
    }

    /**
     * Runs [block] (a change to strength templates or exercise names, whose wording stored weeks keep) in one write
     * transaction after storing the weeks that have ended, so a rename never reaches a week that ended before it.
     */
    suspend fun <T> afterClosingWeeks(block: suspend () -> T): T = lock.withLock {
        val t = now()
        database.withWriteTransaction {
            closeLocked(t)
            block()
        }
    }

    /**
     * Runs [block] on freshly loaded plan data at [t] and stores what it committed. Callers hold [lock] and are inside
     * a write transaction. Finished weeks are stored first; every automatic count of the running week is pinned as a
     * link together with the commit, so the change moves none.
     */
    private suspend fun <T> commitPlanChange(t: Long, block: suspend (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T {
        val data = closeLocked(t)
        val repo = data.repository
        val catalog = data.catalog
        val pins = data.quotas.liveAutomatic()
        val result = block(PlanExchange(repo, { catalog }, { t }, ::newId), PlanTracker(repo, { catalog }, { t }, { data.activities }), repo)
        if (repo.commits.isNotEmpty()) {
            dao.writeCommits(
                revisions = repo.commits.map { c ->
                    val r = c.revision
                    PlanRevisionEntity(r.planId, r.id, r.number, r.parentId, r.state.toStoredJson(), r.source.name, r.documentIdentity, r.createdAtUtcMs)
                },
                keys = repo.commits.flatMap { c -> c.newKeys.map { (e, internal) -> PlanKeyEntity(c.revision.planId, e.kind.id, e.key, internal) } },
                forget = repo.commits.mapNotNull { c -> c.forgetDocument?.let { PlanDocumentEntity(c.revision.planId, it) } },
                remember = repo.commits.mapNotNull { c -> c.revision.documentIdentity?.let { PlanDocumentEntity(c.revision.planId, it) } },
                links = pins.map { quotaLinkRow(it.activity.id, it.activity.kind, it.target, at = t) },
            )
        }
        return result
    }

    suspend fun create(planId: String, name: String, timeZone: String): ApplyResult = transact { ex, _, _ -> ex.create(planId, name, timeZone) }
    suspend fun copy(source: String, planId: String, name: String): ApplyResult = transact { ex, _, _ -> ex.copy(source, planId, name) }

    /**
     * A local edit. A quota it creates always gets a fresh identity, checked against the plan as it is now: a key
     * chosen before another change created or retired it is replaced (core:plan PlanEdits.freshQuotaKeys). Returns the
     * result and the keys that were replaced.
     */
    suspend fun editWithKeys(planId: String, operations: EditOperations): Pair<ApplyResult, Map<String, String>> = transact { ex, _, repo ->
        val head = repo.head(planId) ?: return@transact ex.editLocally(planId, operations.toString()) to emptyMap()
        val (fresh, renamed) = PlanEdits.freshQuotaKeys(head.state, operations, repo.quotaKeys(planId))
        ex.editLocally(planId, fresh.toString()) to renamed
    }

    suspend fun edit(planId: String, operations: EditOperations): ApplyResult = editWithKeys(planId, operations).first

    /** Recheck the confirmed preview against the current plan, links, pause days and local time. */
    suspend fun applyPauseShift(planId: String, revisionId: String, preview: List<ShiftLine>): ApplyResult = lock.withLock {
        val t = now()
        database.withWriteTransaction {
            commitPlanChange(t) { exchange, tracker, repo ->
                val head = repo.head(planId) ?: return@commitPlanChange ApplyResult.Stale
                if (head.id != revisionId) return@commitPlanChange ApplyResult.Stale
                val current = tracker.pauseShiftAt(planId, days.pausedDates(), Instant.ofEpochMilli(t))
                if (current != preview) return@commitPlanChange ApplyResult.Stale
                val operations = PauseShift.operations(head.state, current) ?: return@commitPlanChange ApplyResult.NoChange
                exchange.editLocally(planId, operations.toString())
            }
        }
    }
    suspend fun revert(planId: String): ApplyResult = transact { ex, _, _ -> ex.revertHead(planId) }
    suspend fun preview(text: String): PreviewResult = read { ex, _, _ -> ex.preview(text) }
    suspend fun apply(preview: ImportPreview, choices: Map<String, Choice>): ApplyResult = transact { ex, _, _ -> ex.apply(preview, choices) }
    suspend fun export(planId: String): String? = read { ex, _, _ -> ex.export(planId) }
    suspend fun errorReport(errors: List<PlanError>): String = read { ex, _, _ -> ex.errorReport(errors) }

    /**
     * Final deletion of a plan (spec 3.4): its revisions, its stored weeks and every link to it (to its quotas and its
     * dated sessions, in force or taken back) are deleted. Other plans' finished weeks are stored first. The workouts
     * stay and are free again: from then on they can count automatically for another plan, or for the same plan
     * imported again, by the usual rules (core:plan Quotas.kt). Other plans' stored weeks do not change.
     */
    suspend fun deletePlan(planId: String) = lock.withLock {
        val t = now()
        database.withWriteTransaction {
            closeLocked(t)
            dao.deleteLinksOfPlan(planId)
            dao.deletePlan(planId)
        }
    }

    /** The target to pin for starting [sessionKey] now (spec 3.4: "Start aus dem Plan"). */
    suspend fun pin(planId: String, sessionKey: String): TargetVersion? = read { _, tracker, _ -> tracker.pin(planId, sessionKey) }

    /**
     * A user action on one workout at one instant: finished weeks are stored first, then [block] writes, and the stored
     * weeks are updated for this workout only, all in one write transaction (StoredWeekUpdater). A workout that no
     * longer exists (deleted while a dialog was open) is left alone: nothing is written and the result is false.
     */
    private suspend fun action(kind: String, activityId: String, block: suspend (Long, PlanData) -> Unit): Boolean =
        guardedAction(kind, activityId) { t, data -> block(t, data); true } == LinkResult.LINKED

    /** As [action]; [block] returns false when it wrote nothing (refused), and then nothing is settled either. */
    private suspend fun guardedAction(kind: String, activityId: String, block: suspend (Long, PlanData) -> Boolean): LinkResult = lock.withLock {
        val t = now()
        database.withWriteTransaction {
            val data = closeLocked(t)
            if (dao.activityDate(kind, activityId) == null) return@withWriteTransaction LinkResult.WORKOUT_GONE
            if (!block(t, data)) return@withWriteTransaction LinkResult.SESSION_TAKEN
            updater.settleLocked(t, listOf(ActivityRef(kind, activityId)))
            LinkResult.LINKED
        }
    }

    /**
     * Links [activityId] to the planned session of [target]; replaces the link in force. Revertible with [unlink].
     * A dated session is done by one workout only: if another workout, finished or not, holds it already (checked in
     * the write transaction, so two assignments prepared while it was free cannot both win), nothing is written and
     * the workout keeps the link it had.
     */
    suspend fun link(activityId: String, kind: String, target: TargetVersion): LinkResult = guardedAction(kind, activityId) { t, _ ->
        dao.relinkToSession(PlanLinkEntity(newId(), activityId, kind, target.planId, target.sessionKey, target.sessionInternalId, target.toJson(), t, null))
    }

    /** A new link row for an activity being created now, written together with the activity. */
    fun linkRow(activityId: String, kind: String, target: TargetVersion): PlanLinkEntity =
        PlanLinkEntity(newId(), activityId, kind, target.planId, target.sessionKey, target.sessionInternalId, target.toJson(), now(), null)

    /** Takes back the link in force of a workout. False if the workout no longer exists. */
    suspend fun unlink(kind: String, activityId: String): Boolean = action(kind, activityId) { t, _ -> dao.revokeLinks(kind, activityId, t) }

    /** The quota to pin for a workout on [date] started from it or assigned to it. */
    suspend fun pinQuota(planId: String, quotaKey: String, date: LocalDate, countedBy: CountedBy): QuotaTarget? =
        read { _, tracker, _ -> tracker.pinQuota(planId, quotaKey, date, countedBy) }

    /** Counts [activityId] for the quota of [target]; replaces the link in force. Revertible with [unlink]. False if the workout no longer exists. */
    suspend fun linkQuota(activityId: String, kind: String, target: QuotaTarget): Boolean = action(kind, activityId) { t, _ ->
        dao.relink(quotaLinkRow(activityId, kind, target, at = t))
    }

    /** A new quota link row for an activity being created now (or at [at]), written together with the activity. */
    fun quotaLinkRow(activityId: String, kind: String, target: QuotaTarget, revoked: Boolean = false, at: Long = now()): PlanLinkEntity =
        PlanLinkEntity(newId(), activityId, kind, target.planId, target.quotaKey, target.quotaInternalId, target.toJson(), at, if (revoked) at else null, LINK_QUOTA)

    /**
     * Stops counting [activityId] automatically ("do not count"): writes a revoked quota link, so the workout has a link
     * row and is never matched automatically again (Quotas.kt). It can still be assigned by hand. False if the workout
     * no longer exists.
     */
    suspend fun detachAutomatic(activityId: String, kind: String, date: LocalDate): Boolean = action(kind, activityId) { t, data ->
        val count = data.quotaCount(kind, activityId)
        val target = count?.let { data.quotas.pin(it.planId, it.quotaKey, date, CountedBy.AUTOMATIC) } ?: QuotaTarget(
            count?.planId.orEmpty(), count?.quotaKey.orEmpty(), "", "", "", count?.quota ?: Quota("", "", QuotaKind.OTHER, 1),
            localDate = date.toString(), countedBy = CountedBy.AUTOMATIC.id, pinnedAtUtcMs = t,
        )
        dao.relink(quotaLinkRow(activityId, kind, target, revoked = true, at = t))
    }

    // ------------------------------------------------------------ abilities and goals

    suspend fun addAbility(name: String): String {
        val taken = dao.abilities().map { it.ref }.toSet() + BuiltinAbilities.abilities("en").map { it.ref }
        val ref = "local:" + PlanEdits.uniqueKey(name, taken.map { it.substringAfter(':') }.toSet())
        dao.upsertAbility(PlanAbilityEntity(ref, name.trim(), now()))
        return ref
    }

    suspend fun renameAbility(ref: String, name: String, created: Long) = dao.upsertAbility(PlanAbilityEntity(ref, name.trim(), created))

    suspend fun saveGoal(goal: Goal, isNew: Boolean): String = lock.withLock {
        val rows = dao.goals()
        val key = if (isNew) PlanEdits.uniqueKey(goal.title, rows.map { it.key }.toSet()) else goal.key
        val current = rows.firstOrNull { it.key == key }
        if (!isNew && current == null) return@withLock key
        dao.upsertGoal(
            GoalEntity(
                key, goal.title, goal.type.id, goal.metric, goal.unit, goal.direction.id, goal.targetValue,
                goal.windowStart?.toString(), goal.windowEnd?.toString(), goal.requiredWeeks, goal.minCoverage,
                goal.eventDate?.toString(), goal.eventDetails, goal.notes, goal.closed, current?.createdUtcMs ?: now(),
                current?.fallbackKey, current?.fallbackActivatedUtcMs,
            ),
        )
        key
    }

    /**
     * Sets the fallback of [key] to [fallbackKey] (null removes it), refusing a cycle; returns false when refused. A
     * changed fallback starts inactive.
     */
    suspend fun setFallback(key: String, fallbackKey: String?): Boolean = lock.withLock {
        val rows = dao.goals()
        val row = rows.firstOrNull { it.key == key } ?: return@withLock false
        if (fallbackKey != null && rows.none { it.key == fallbackKey }) return@withLock false
        if (GoalFallbacks.wouldCycle(rows.associate { it.key to it.fallbackKey }, key, fallbackKey)) return@withLock false
        if (row.fallbackKey == fallbackKey) return@withLock true
        dao.upsertGoal(row.copy(fallbackKey = fallbackKey, fallbackActivatedUtcMs = null))
        true
    }

    /** Activates or deactivates the fallback of [key]; only ever on the user's explicit action. */
    suspend fun activateFallback(key: String, active: Boolean) = lock.withLock {
        val row = dao.goals().firstOrNull { it.key == key } ?: return@withLock
        if (row.fallbackKey == null) return@withLock
        dao.upsertGoal(row.copy(fallbackActivatedUtcMs = if (active) row.fallbackActivatedUtcMs ?: now() else null))
    }

    suspend fun deleteGoal(key: String) = lock.withLock { dao.deleteGoal(key) }

    suspend fun saveMilestone(goalKey: String, milestone: Milestone) = dao.saveMilestone(
        GoalMilestoneEntity(milestone.id, goalKey, milestone.title, milestone.date.toString(), milestone.targetValue, null),
        done = milestone.done,
        nowUtcMs = now(),
    )

    suspend fun deleteMilestone(id: String) = dao.deleteMilestone(id)

    suspend fun addEntry(goalKey: String, date: LocalDate, value: Double, note: String?) =
        dao.insertEntry(GoalEntryEntity(newId(), goalKey, date.toString(), value, note?.trim()?.ifEmpty { null }, now()))

    suspend fun deleteEntry(id: String) = dao.deleteEntry(id)


    companion object {
        /** Plan sport code of a stored recording sport ([malteish.athlete.recording.Sport] name). */
        fun sportCode(sport: String): String = when (sport) {
            "RUNNING" -> "run"
            "WALKING" -> "walk"
            "CYCLING" -> "bike"
            else -> "other"
        }

        /**
         * The link row for [activityId] from a pinned target in JSON: a [TargetVersion] of a dated session or a
         * [QuotaTarget] of a weekly quota (it has `quotaKey`). Throws if the text is neither.
         */
        fun linkRowFromJson(id: String, activityId: String, kind: String, json: String, nowUtcMs: Long): PlanLinkEntity =
            if ("quotaKey" in Json.parseToJsonElement(json).jsonObject) {
                val t = quotaTargetFromJson(json)
                PlanLinkEntity(id, activityId, kind, t.planId, t.quotaKey, t.quotaInternalId, json, nowUtcMs, null, LINK_QUOTA)
            } else {
                val t = targetVersionFromJson(json)
                PlanLinkEntity(id, activityId, kind, t.planId, t.sessionKey, t.sessionInternalId, json, nowUtcMs, null)
            }

        /** A workout row as quota counting sees it; null if its date cannot be read. */
        fun planActivity(r: ActivityRow): PlanActivity? {
            val date = runCatching { LocalDate.parse(r.localDate) }.getOrNull() ?: return null
            return PlanActivity(ActivityRef(r.kind, r.id), date, r.sport?.let { sportCode(it) }, r.templateId, r.startUtcMs, r.finished)
        }

        /** The link row in force for each workout of [refs]: its newest row (storage order) that is not revoked. */
        fun inForce(links: List<PlanLinkEntity>, refs: Set<ActivityRef>): Map<ActivityRef, PlanLinkEntity> =
            links.groupBy { ActivityRef(it.activityKind, it.activityId) }
                .mapNotNull { (activity, list) -> list.lastOrNull { it.revokedUtcMs == null }?.takeIf { activity in refs }?.let { activity to it } }
                .toMap()

        /** The quota links among [inForce]. */
        fun quotaLinks(inForce: Map<ActivityRef, PlanLinkEntity>): Map<ActivityRef, QuotaLink> =
            inForce.filterValues { it.targetType == LINK_QUOTA }.mapNotNull { (activity, row) ->
                runCatching { activity to QuotaLink(activity, quotaTargetFromJson(row.target), row.createdUtcMs) }.getOrNull()
            }.toMap()

        fun repository(
            rows: PlanRows,
            links: Collection<PlanLink>,
            quotaLinks: Collection<QuotaLink> = emptyList(),
            linked: Set<ActivityRef> = emptySet(),
        ): SnapshotPlanRepository {
            val revisions = rows.revisions.mapNotNull { r ->
                runCatching {
                    Revision(r.id, r.number, r.planId, r.parentId, planStateFromStoredJson(r.state), RevisionSource.valueOf(r.source), r.documentIdentity, r.createdUtcMs)
                }.getOrNull()
            }
            val keys = rows.keys.mapNotNull { k -> EntityKind.byId(k.kind)?.let { (k.planId to EntityId(it, k.key)) to k.internalId } }.toMap()
            val applied = rows.documents.map { it.planId to it.documentIdentity }.toSet()
            val completions = links.map {
                Completion(it.target.planId, it.target.sessionInternalId, it.target, it.row.createdUtcMs, ActivityRef(it.row.activityKind, it.row.activityId))
            }
            // A stored week is never dropped: one whose content cannot be read keeps its days (so no other week is
            // stored over them) and shows nothing; a restore refuses such rows (DatabaseDump.referenceProblem).
            val closed = rows.weeks.map { w ->
                runCatching { closedWeekFromJson(w.content) }.getOrElse { ClosedWeek(w.planId, w.startDate, w.endDate, null, "UTC", emptyList(), w.closedUtcMs) }
            }
            return SnapshotPlanRepository(revisions, keys, applied, completions, quotaLinks.toList(), linked, closed)
        }
    }
}

/** The catalog plans refer to, in the device language. */
internal fun planCatalog(rows: PlanRows, exercises: List<StrengthExerciseEntity>, templates: List<StrengthTemplateEntity>): Catalog {
    val language = Locale.getDefault().language
    return Catalog(
        exercises = Catalogue(exercises.mapNotNull { it.toExercise() }).planCatalog(language),
        abilities = BuiltinAbilities.abilities(language) + rows.abilities.map { CatalogAbility(it.ref, it.name) },
        goals = rows.goals.map { CatalogGoal("local:${it.key}", it.title) },
        // Archived templates can still be started and stay valid references; deleted ones are gone.
        strengthTemplates = templates.map { CatalogTemplate(it.id, it.name) },
    )
}

/** Plan data at [t], read from the database (inside the caller's transaction, if any) and built off the main thread. */
internal suspend fun loadPlanData(database: AppDatabase, t: Long): PlanData {
    val dao = database.planDao()
    val strength = database.strengthDao()
    val rows = dao.all()
    val activities = dao.activities()
    val catalog = planCatalog(rows, strength.exercises(), strength.templates())
    return withContext(Dispatchers.Default) { PlanData(rows, activities, catalog, t) }
}

/**
 * What a full backup does before its database snapshot (BackupManager): store the plan weeks that have ended, as before
 * an export, so a backup never carries a finished week that is still to be stored (spec 3.4).
 */
suspend fun closePlanWeeksForBackup(plans: PlanStore) {
    plans.closeWeeks()
}
