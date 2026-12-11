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
import malteish.athlete.data.AppDatabase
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
}

/** Everything the plan screens show, read from the database. */
class PlanData(
    rows: PlanRows,
    activityIds: Set<String>,
    val catalog: Catalog,
) {
    /** Links in force by activity ID; links to deleted activities are left out. */
    val links: Map<String, PlanLink> = rows.links.groupBy { it.activityId }
        .mapNotNull { (activity, list) -> list.lastOrNull { it.revokedUtcMs == null }?.takeIf { activity in activityIds }?.let { row ->
            runCatching { activity to PlanLink(row, targetVersionFromJson(row.target)) }.getOrNull()
        } }.toMap()

    val repository: SnapshotPlanRepository = PlanStore.repository(rows, links.values)

    val plans: List<PlanInfo> = repository.planIds().map { id -> PlanInfo(id, repository.head(id)!!, repository.revisions(id)) }
        .sortedBy { it.plan.name.lowercase() }

    val tracker = PlanTracker(repository, { catalog })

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
        dao.observeGoals(), dao.observeMilestones(), dao.observeEntries(), dao.observeActivityIds(), strengthDao.observeExercises(),
    ) { a ->
        val rows = PlanRows(
            revisions = a[0] as List<PlanRevisionEntity>, keys = a[1] as List<PlanKeyEntity>, documents = a[2] as List<PlanDocumentEntity>,
            links = a[3] as List<PlanLinkEntity>, abilities = a[4] as List<PlanAbilityEntity>, goals = a[5] as List<GoalEntity>,
            milestones = a[6] as List<GoalMilestoneEntity>, entries = a[7] as List<GoalEntryEntity>,
        )
        PlanData(rows, (a[8] as List<String>).toSet(), catalog(rows, a[9] as List<StrengthExerciseEntity>))
    }

    private fun catalog(rows: PlanRows, exercises: List<StrengthExerciseEntity>): Catalog {
        val language = language()
        return Catalog(
            exercises = Catalogue(exercises.mapNotNull { it.toExercise() }).planCatalog(language),
            abilities = BuiltinAbilities.abilities(language) + rows.abilities.map { CatalogAbility(it.ref, it.name) },
            goals = rows.goals.map { CatalogGoal("local:${it.key}", it.title) },
        )
    }

    private suspend fun <T> transact(block: (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T = lock.withLock {
        commitPlanChange { exchange, tracker, repo -> withContext(Dispatchers.Default) { block(exchange, tracker, repo) } }
    }

    /** Runs [block] on freshly loaded plan data and stores what it committed. Callers hold [lock]. */
    private suspend fun <T> commitPlanChange(block: suspend (PlanExchange, PlanTracker, SnapshotPlanRepository) -> T): T {
        val rows = dao.all()
        val activities = dao.activityIds().toSet()
        val catalog = catalog(rows, strengthDao.exercises())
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
        fun repository(rows: PlanRows, links: Collection<PlanLink>): SnapshotPlanRepository {
            val revisions = rows.revisions.mapNotNull { r ->
                runCatching {
                    Revision(r.id, r.number, r.planId, r.parentId, planStateFromStoredJson(r.state), RevisionSource.valueOf(r.source), r.documentIdentity, r.createdUtcMs)
                }.getOrNull()
            }
            val keys = rows.keys.mapNotNull { k -> EntityKind.byId(k.kind)?.let { (k.planId to EntityId(it, k.key)) to k.internalId } }.toMap()
            val applied = rows.documents.map { it.planId to it.documentIdentity }.toSet()
            val completions = links.map { Completion(it.target.planId, it.target.sessionInternalId, it.target, it.row.createdUtcMs) }
            return SnapshotPlanRepository(revisions, keys, applied, completions)
        }
    }
}
