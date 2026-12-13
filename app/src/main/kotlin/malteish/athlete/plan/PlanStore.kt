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

/** One plan with its history. */
data class PlanInfo(val planId: String, val head: Revision, val revisions: List<Revision>) {
    val plan: Plan by lazy { head.state.toPlan() }
    val sessions: List<Session> by lazy { head.state.sessions() }
    val quotas: List<Quota> by lazy { head.state.quotas() }
}

/** Everything the plan screens show, read from the database. */
class PlanData(
    rows: PlanRows,
    activityRows: List<ActivityRow>,
    val catalog: Catalog,
) {
    private val activityIds = activityRows.map { it.id }.toSet()

    /** The link row in force for each existing activity: its newest row that is not revoked. */
    private val inForce = rows.links.groupBy { it.activityId }
        .mapNotNull { (activity, list) -> list.lastOrNull { it.revokedUtcMs == null }?.takeIf { activity in activityIds }?.let { activity to it } }
        .toMap()

    /** Links to dated sessions in force by activity ID; links to deleted activities are left out. */
    val links: Map<String, PlanLink> = inForce.filterValues { it.targetType != LINK_QUOTA }.mapNotNull { (activity, row) ->
        runCatching { activity to PlanLink(row, targetVersionFromJson(row.target)) }.getOrNull()
    }.toMap()

    /** Links to weekly quotas in force by activity ID (started from the quota or assigned afterwards). */
    val quotaLinks: Map<String, QuotaLink> = inForce.filterValues { it.targetType == LINK_QUOTA }.mapNotNull { (activity, row) ->
        runCatching { activity to QuotaLink(activity, quotaTargetFromJson(row.target), row.createdUtcMs) }.getOrNull()
    }.toMap()

    /** Every workout as quota counting sees it; one with any link row, revoked or not, is never counted automatically. */
    val activities: List<PlanActivity> = rows.links.map { it.activityId }.toSet().let { linked ->
        activityRows.mapNotNull { r ->
            val date = runCatching { LocalDate.parse(r.localDate) }.getOrNull() ?: return@mapNotNull null
            PlanActivity(r.id, r.kind, date, r.sport?.let { PlanStore.sportCode(it) }, r.templateId, r.startUtcMs, r.id in linked)
        }
    }

    val repository: SnapshotPlanRepository = PlanStore.repository(rows, links.values, quotaLinks.values)

    val plans: List<PlanInfo> = repository.planIds().map { id -> PlanInfo(id, repository.head(id)!!, repository.revisions(id)) }
        .sortedBy { it.plan.name.lowercase() }

    val tracker = PlanTracker(repository, { catalog }, activities = { activities })

    /** The quota [activityId] counts for automatically, as (plan ID, quota), or null. */
    fun automaticQuota(activityId: String): Pair<String, Quota>? = tracker.quotaCounter.automaticFor(activityId)

    fun templateName(id: String?): String? = id?.let { catalog.template(it)?.name }

    /** The quotas of each plan for the week of [date] (the plan's week, see weekStartOf) with what counted. */
    fun quotaWeek(date: LocalDate, pausedDays: Set<String>): List<Pair<PlanInfo, QuotaBalance>> = plans.flatMap { p ->
        tracker.quotaCounter.balance(p.planId, p.plan.weekStartOf(date), pausedDays).map { p to it }
    }

    val goals: List<Goal> = rows.goals.map { g -> g.toGoal(rows.milestones.filter { it.goalKey == g.key }) }
    val goalEntries: Map<String, List<GoalEntry>> = rows.entries.groupBy { it.goalKey }
        .mapValues { (_, list) -> list.map { GoalEntry(it.id, LocalDate.parse(it.localDate), it.value, it.note) } }
    val customAbilities: List<PlanAbilityEntity> = rows.abilities

    fun plan(planId: String): PlanInfo? = plans.firstOrNull { it.planId == planId }

    /** The activity linked to a planned session (by internal ID), if any. */
    fun activityFor(planId: String, sessionInternalId: String): String? =
        links.entries.firstOrNull { it.value.target.planId == planId && it.value.target.sessionInternalId == sessionInternalId }?.key

    fun internalId(planId: String, sessionKey: String): String? = repository.internalId(planId, EntityId(EntityKind.SESSION, sessionKey))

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
 * committed in one transaction, all under one lock, so two changes cannot both build on the same head.
 */
@Singleton
class PlanStore @Inject constructor(
    private val dao: PlanDao,
    private val strengthDao: StrengthDao,
    private val days: DayRepository,
    private val database: AppDatabase,
) {
    var now: () -> Long = System::currentTimeMillis
    private val lock = Mutex()

    private fun language(): String = Locale.getDefault().language

    fun newId(): String = Uuid7.generate(now())

    @Suppress("UNCHECKED_CAST")
    val data: Flow<PlanData> = combine(
        dao.observeRevisions(), dao.observeKeys(), dao.observeDocuments(), dao.observeLinks(), dao.observeAbilities(),
        dao.observeGoals(), dao.observeMilestones(), dao.observeEntries(), dao.observeActivities(), strengthDao.observeExercises(),
        strengthDao.observeTemplates(),
    ) { a ->
        val rows = PlanRows(
            revisions = a[0] as List<PlanRevisionEntity>, keys = a[1] as List<PlanKeyEntity>, documents = a[2] as List<PlanDocumentEntity>,
            links = a[3] as List<PlanLinkEntity>, abilities = a[4] as List<PlanAbilityEntity>, goals = a[5] as List<GoalEntity>,
            milestones = a[6] as List<GoalMilestoneEntity>, entries = a[7] as List<GoalEntryEntity>,
        )
        PlanData(rows, a[8] as List<ActivityRow>, catalog(rows, a[9] as List<StrengthExerciseEntity>, a[10] as List<StrengthTemplateEntity>))
    }

    private fun catalog(rows: PlanRows, exercises: List<StrengthExerciseEntity>, templates: List<StrengthTemplateEntity>): Catalog {
        val language = language()
        return Catalog(
            exercises = Catalogue(exercises.mapNotNull { it.toExercise() }).planCatalog(language),
            abilities = BuiltinAbilities.abilities(language) + rows.abilities.map { CatalogAbility(it.ref, it.name) },
            goals = rows.goals.map { CatalogGoal("local:${it.key}", it.title) },
            // Archived templates can still be started and stay valid references; deleted ones are gone.
            strengthTemplates = templates.map { CatalogTemplate(it.id, it.name) },
        )
    }

    private suspend fun <T> transact(block: (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T = lock.withLock {
        commitPlanChange { exchange, tracker, repo -> withContext(Dispatchers.Default) { block(exchange, tracker, repo) } }
    }

    /** Runs [block] on freshly loaded plan data and stores what it committed. Callers hold [lock]. */
    private suspend fun <T> commitPlanChange(block: suspend (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T {
        val rows = dao.all()
        val activities = dao.activities()
        val catalog = catalog(rows, strengthDao.exercises(), strengthDao.templates())
        val data = PlanData(rows, activities, catalog)
        val repo = data.repository
        val result = block(PlanExchange(repo, { catalog }, now, ::newId), PlanTracker(repo, { catalog }, now), repo)
        if (repo.commits.isNotEmpty()) {
            dao.writeCommits(
                revisions = repo.commits.map { c ->
                    val r = c.revision
                    PlanRevisionEntity(r.planId, r.id, r.number, r.parentId, r.state.toStoredJson(), r.source.name, r.documentIdentity, r.createdAtUtcMs)
                },
                keys = repo.commits.flatMap { c -> c.newKeys.map { (e, internal) -> PlanKeyEntity(c.revision.planId, e.kind.id, e.key, internal) } },
                forget = repo.commits.mapNotNull { c -> c.forgetDocument?.let { PlanDocumentEntity(c.revision.planId, it) } },
                remember = repo.commits.mapNotNull { c -> c.revision.documentIdentity?.let { PlanDocumentEntity(c.revision.planId, it) } },
            )
        }
        return result
    }

    suspend fun create(planId: String, name: String, timeZone: String): ApplyResult = transact { ex, _, _ -> ex.create(planId, name, timeZone) }
    suspend fun copy(source: String, planId: String, name: String): ApplyResult = transact { ex, _, _ -> ex.copy(source, planId, name) }
    suspend fun edit(planId: String, operations: EditOperations): ApplyResult = transact { ex, _, _ -> ex.editLocally(planId, operations.toString()) }

    /** Recheck the confirmed preview against the current plan, links, pause days and local time. */
    suspend fun applyPauseShift(planId: String, revisionId: String, preview: List<ShiftLine>): ApplyResult = lock.withLock {
        database.withWriteTransaction {
            commitPlanChange { exchange, tracker, repo ->
                val head = repo.head(planId) ?: return@commitPlanChange ApplyResult.Stale
                if (head.id != revisionId) return@commitPlanChange ApplyResult.Stale
                val current = tracker.pauseShiftAt(planId, days.pausedDates(), Instant.ofEpochMilli(now()))
                if (current != preview) return@commitPlanChange ApplyResult.Stale
                val operations = PauseShift.operations(head.state, current) ?: return@commitPlanChange ApplyResult.NoChange
                exchange.editLocally(planId, operations.toString())
            }
        }
    }
    suspend fun revert(planId: String): ApplyResult = transact { ex, _, _ -> ex.revertHead(planId) }
    suspend fun preview(text: String): PreviewResult = transact { ex, _, _ -> ex.preview(text) }
    suspend fun apply(preview: ImportPreview, choices: Map<String, Choice>): ApplyResult = transact { ex, _, _ -> ex.apply(preview, choices) }
    suspend fun export(planId: String): String? = transact { ex, _, _ -> ex.export(planId) }
    suspend fun errorReport(errors: List<PlanError>): String = transact { ex, _, _ -> ex.errorReport(errors) }

    /** Final deletion of a plan; done workouts keep their pinned targets. */
    suspend fun deletePlan(planId: String) = lock.withLock { dao.deletePlan(planId) }

    /** The target to pin for starting [sessionKey] now (spec 3.4: "Start aus dem Plan"). */
    suspend fun pin(planId: String, sessionKey: String): TargetVersion? = transact { _, tracker, _ -> tracker.pin(planId, sessionKey) }

    /** Links [activityId] to the planned session of [target]; replaces the link in force. Revertible with [unlink]. */
    suspend fun link(activityId: String, kind: String, target: TargetVersion) = lock.withLock {
        val t = now()
        dao.relink(PlanLinkEntity(newId(), activityId, kind, target.planId, target.sessionKey, target.sessionInternalId, target.toJson(), t, null))
    }

    /** A new link row for an activity being created now, written together with the activity. */
    fun linkRow(activityId: String, kind: String, target: TargetVersion): PlanLinkEntity =
        PlanLinkEntity(newId(), activityId, kind, target.planId, target.sessionKey, target.sessionInternalId, target.toJson(), now(), null)

    suspend fun unlink(activityId: String) = lock.withLock { dao.revokeLinks(activityId, now()) }

    /** The quota to pin for a workout on [date] started from it or assigned to it. */
    suspend fun pinQuota(planId: String, quotaKey: String, date: LocalDate, countedBy: CountedBy): QuotaTarget? =
        transact { _, tracker, _ -> tracker.pinQuota(planId, quotaKey, date, countedBy) }

    /** Counts [activityId] for the quota of [target]; replaces the link in force. Revertible with [unlink]. */
    suspend fun linkQuota(activityId: String, kind: String, target: QuotaTarget) = lock.withLock { dao.relink(quotaLinkRow(activityId, kind, target)) }

    /** A new quota link row for an activity being created now, written together with the activity. */
    fun quotaLinkRow(activityId: String, kind: String, target: QuotaTarget, revoked: Boolean = false): PlanLinkEntity {
        val t = now()
        return PlanLinkEntity(newId(), activityId, kind, target.planId, target.quotaKey, target.quotaInternalId, target.toJson(), t, if (revoked) t else null, LINK_QUOTA)
    }

    /**
     * Stops counting [activityId] automatically for [quota] of [planId]: writes a revoked quota link, so the workout has
     * a link row and is never matched automatically again (Quotas.kt). It can still be assigned by hand.
     */
    suspend fun detachAutomatic(activityId: String, kind: String, planId: String, quota: Quota, date: LocalDate) {
        val target = pinQuota(planId, quota.key, date, CountedBy.AUTOMATIC) ?: QuotaTarget(
            planId, quota.key, "", "", "", quota, localDate = date.toString(), countedBy = CountedBy.AUTOMATIC.id, pinnedAtUtcMs = now(),
        )
        lock.withLock { dao.insertLink(quotaLinkRow(activityId, kind, target, revoked = true)) }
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

        fun repository(rows: PlanRows, links: Collection<PlanLink>, quotaLinks: Collection<QuotaLink> = emptyList()): SnapshotPlanRepository {
            val revisions = rows.revisions.mapNotNull { r ->
                runCatching {
                    Revision(r.id, r.number, r.planId, r.parentId, planStateFromStoredJson(r.state), RevisionSource.valueOf(r.source), r.documentIdentity, r.createdUtcMs)
                }.getOrNull()
            }
            val keys = rows.keys.mapNotNull { k -> EntityKind.byId(k.kind)?.let { (k.planId to EntityId(it, k.key)) to k.internalId } }.toMap()
            val applied = rows.documents.map { it.planId to it.documentIdentity }.toSet()
            val completions = links.map { Completion(it.target.planId, it.target.sessionInternalId, it.target, it.row.createdUtcMs) }
            return SnapshotPlanRepository(revisions, keys, applied, completions, quotaLinks.toList())
        }
    }
}
