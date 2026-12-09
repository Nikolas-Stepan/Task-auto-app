package app.spillway.data

import androidx.room.withTransaction
import app.spillway.core.extract.DraftTask
import app.spillway.core.model.Category
import app.spillway.core.model.EventType
import app.spillway.core.model.Occurrence
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.Provenance
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.Sourced
import app.spillway.core.model.Task
import app.spillway.core.model.TaskEvent
import app.spillway.core.model.isTerminal
import app.spillway.core.reminder.DueItem
import app.spillway.core.reminder.IllegalTransition
import app.spillway.core.reminder.NotificationPlan
import app.spillway.core.reminder.NotificationPlanner
import app.spillway.core.reminder.ReminderEngine
import app.spillway.core.reminder.SkipTarget
import app.spillway.core.reminder.TaskView
import app.spillway.core.reminder.TaskViews
import app.spillway.core.reminder.Transition
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class TaskItem(val task: Task, val occurrence: Occurrence, val view: TaskView?, val dueAt: Instant?)

sealed interface TaskAction {
    data object Start : TaskAction
    data object Later : TaskAction
    data class SkipAhead(val target: SkipTarget? = null) : TaskAction
    data object Done : TaskAction
    data object Cancel : TaskAction
    data class OverrideNext(val at: Instant) : TaskAction
    data class ChangeInterval(val policy: ReminderPolicy) : TaskAction
    /** Restores [previousJson] (the snapshot before an action) and removes an occurrence the action created. */
    data class Undo(val previousJson: String, val createdOccurrenceId: String?, val label: String) : TaskAction
}

data class ActResult(val message: String, val undo: TaskAction.Undo?, val occurrence: Occurrence)

/**
 * All task state changes go through here: core [ReminderEngine] decides, this class persists atomically and
 * notifies listeners (alarm rescheduling, widgets). A mutex plus optimistic versions stop races between a
 * notification button, a widget and the open app from applying the same action twice.
 */
class TaskRepository(
    private val db: SpillwayDatabase,
    private val settings: SettingsStore,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val dao = db.tasks()
    private val mutex = Mutex()
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** Called after every committed change (set by the app graph: reschedule alarm, refresh widgets). */
    var onChanged: suspend () -> Unit = {}

    fun engine() = ReminderEngine(settings.current.reminders)
    private fun views() = TaskViews(engine())

    // ------------------------------------------------------------------ mapping

    fun task(e: TaskEntity): Task = json.decodeFromString(Task.serializer(), e.json)
    fun occ(e: OccurrenceEntity): Occurrence = json.decodeFromString(Occurrence.serializer(), e.json)
    fun encode(o: Occurrence) = json.encodeToString(Occurrence.serializer(), o)
    fun event(e: EventEntity): TaskEvent = json.decodeFromString(TaskEvent.serializer(), e.json)

    private fun entity(t: Task) = TaskEntity(t.id, t.title, t.archived, t.createdAt.toEpochMilli(), t.captureId, json.encodeToString(Task.serializer(), t))
    private fun entity(o: Occurrence) = OccurrenceEntity(
        o.id, o.taskId, o.status.name, o.nextReminderAt?.toEpochMilli(), o.completedAt?.toEpochMilli(), o.version, encode(o),
    )
    private fun entities(events: List<TaskEvent>) = events.map {
        EventEntity(it.id, it.taskId, it.occurrenceId, it.type.name, it.at.toEpochMilli(), json.encodeToString(TaskEvent.serializer(), it))
    }

    private suspend fun persist(t: Transition) {
        dao.upsertOccurrence(entity(t.occurrence))
        t.created?.let { dao.upsertOccurrence(entity(it)) }
        if (t.events.isNotEmpty()) dao.insertEvents(entities(t.events))
    }

    // ------------------------------------------------------------------ observe

    private val minuteTicker: Flow<Unit> = flow { while (true) { emit(Unit); delay(60_000) } }

    fun observeItems(): Flow<List<TaskItem>> {
        val since = clock().minus(Duration.ofDays(14)).toEpochMilli()
        return combine(dao.observeTasks(), dao.observeOccurrences(since), minuteTicker) { tasks, occs, _ ->
            val byId = tasks.associate { it.id to task(it) }
            val now = clock(); val z = zone(); val engine = engine(); val views = views()
            occs.mapNotNull { oe ->
                val t = byId[oe.taskId] ?: return@mapNotNull null
                val o = occ(oe)
                TaskItem(t, o, views.viewOf(t, o, now, z), engine.dueInstant(t, o, z))
            }
        }
    }

    suspend fun snapshot(): List<TaskItem> = observeItems().first()

    fun observeTask(taskId: String): Flow<Pair<Task, List<Occurrence>>?> =
        combine(dao.observeTask(taskId), dao.observeOccurrencesFor(taskId)) { t, os ->
            t?.let { task(it) to os.map(::occ).sortedBy { o -> o.sequence } }
        }

    fun observeHistory(taskId: String): Flow<List<TaskEvent>> = dao.eventsFor(taskId).map { it.map(::event) }

    suspend fun capture(id: String) = dao.capture(id)
    /** Original transcripts, newest first (Archive). */
    fun observeCaptures(): Flow<List<CaptureEntity>> = dao.observeCaptures()
    suspend fun taskCountFor(captureId: String) = dao.taskCountFor(captureId)

    suspend fun item(occurrenceId: String): TaskItem? {
        val o = dao.occurrence(occurrenceId)?.let(::occ) ?: return null
        val t = dao.task(o.taskId)?.let(::task) ?: return null
        return TaskItem(t, o, views().viewOf(t, o, clock(), zone()), engine().dueInstant(t, o, zone()))
    }

    // ------------------------------------------------------------------ capture → tasks

    /**
     * Saves reviewed drafts. Task ids are the drafts' ids, so pressing Save twice (or a retry after process
     * death) upserts the same rows instead of creating duplicates.
     */
    suspend fun saveCapture(capture: CaptureEntity, drafts: List<DraftTask>): List<Task> = mutex.withLock {
        val now = clock(); val z = zone(); val engine = engine()
        val saved = db.withTransaction {
            dao.upsertCapture(capture)
            drafts.mapNotNull { d ->
                if (dao.task(d.localId) != null) return@mapNotNull null // already saved
                val task = Task(
                    id = d.localId, title = d.title.trim(), notes = d.notes,
                    category = d.category ?: Sourced(Category.OTHER, Provenance.DEFAULT),
                    urgency = d.urgency ?: Sourced(app.spillway.core.model.Urgency.NORMAL, Provenance.DEFAULT),
                    deadline = d.deadline, recurrence = d.recurrence, recurrenceUnspecified = d.recurrenceUnspecified,
                    reminder = d.reminder ?: engine.defaultPolicy(d.deadline?.value, now, z),
                    people = d.people, purchase = d.purchase, clarifications = d.clarifications,
                    createdAt = now, captureId = capture.id,
                )
                dao.upsertTask(entity(task))
                persist(engine.createFirstOccurrence(task, now, z))
                task
            }
        }
        onChanged()
        saved
    }

    /** Manual task (no capture). */
    suspend fun addTask(task: Task) = mutex.withLock {
        db.withTransaction {
            dao.upsertTask(entity(task))
            persist(engine().createFirstOccurrence(task, clock(), zone()))
        }
        onChanged()
    }

    /** Edits a task definition. Deadlines/intervals re-time the next reminder only if the user hasn't been reminded yet or set an override. */
    suspend fun updateTask(task: Task) = mutex.withLock {
        val now = clock(); val z = zone(); val engine = engine()
        db.withTransaction {
            dao.upsertTask(entity(task))
            for (oe in dao.occurrencesFor(task.id)) {
                val o = occ(oe)
                if (o.status.isTerminal) continue
                val retimed = if (o.reminderCount == 0 && !o.nextReminderIsOverride && o.status == OccurrenceStatus.OPEN) {
                    o.copy(nextReminderAt = engine.firstReminderFor(task, o, now, z), version = o.version + 1)
                } else o
                persist(Transition(retimed, listOf(TaskEvent(UUID.randomUUID().toString(), task.id, o.id, EventType.EDITED, now, newReminderAt = retimed.nextReminderAt))))
            }
        }
        onChanged()
    }

    suspend fun archiveTask(taskId: String) = mutex.withLock {
        val now = clock()
        db.withTransaction {
            val t = dao.task(taskId)?.let(::task) ?: return@withTransaction
            dao.upsertTask(entity(t.copy(archived = true)))
            dao.occurrencesFor(taskId).map(::occ).filter { !it.status.isTerminal }.forEach { persist(engine().cancel(it, now)) }
        }
        onChanged()
    }

    /** Takes back everything one dictation filed (the widget's Undo). Returns how many slips were withdrawn. */
    suspend fun withdrawCapture(captureId: String): Int = mutex.withLock {
        val now = clock()
        val n = db.withTransaction {
            val tasks = dao.allTasks().filter { it.captureId == captureId && !it.archived }.map(::task)
            for (t in tasks) {
                dao.upsertTask(entity(t.copy(archived = true)))
                dao.occurrencesFor(t.id).map(::occ).filter { !it.status.isTerminal }.forEach { persist(engine().cancel(it, now)) }
            }
            tasks.size
        }
        onChanged()
        n
    }

    // ------------------------------------------------------------------ actions

    /**
     * Applies [action]. With [expectedVersion] (from a notification/widget), a stale action is ignored and null
     * is returned – e.g. "Done" tapped on a notification after the task was already completed in the app.
     */
    suspend fun act(occurrenceId: String, action: TaskAction, expectedVersion: Long? = null): ActResult? = mutex.withLock {
        val now = clock(); val z = zone(); val engine = engine()
        val result = db.withTransaction {
            val o = dao.occurrence(occurrenceId)?.let(::occ) ?: return@withTransaction null
            if (expectedVersion != null && o.version != expectedVersion) return@withTransaction null
            var t = dao.task(o.taskId)?.let(::task) ?: return@withTransaction null
            val before = encode(o)
            val tr: Transition = try {
                when (action) {
                    TaskAction.Start -> engine.start(t, o, now, z)
                    TaskAction.Later -> engine.snooze(t, o, now, z)
                    is TaskAction.SkipAhead -> engine.skipAhead(t, o, now, z, action.target)
                    TaskAction.Done -> engine.complete(t, o, now, z)
                    TaskAction.Cancel -> engine.cancel(o, now)
                    is TaskAction.OverrideNext -> engine.overrideNextReminder(o, action.at, now)
                    is TaskAction.ChangeInterval -> engine.changeInterval(t, o, action.policy, now, z).let { (nt, tr) -> t = nt; dao.upsertTask(entity(nt)); tr }
                    is TaskAction.Undo -> {
                        action.createdOccurrenceId?.let { dao.deleteOccurrence(it) }
                        engine.undo(json.decodeFromString(Occurrence.serializer(), action.previousJson), o, now, action.label)
                    }
                }
            } catch (e: IllegalTransition) {
                return@withTransaction null
            }
            persist(tr)
            val label = describe(action, tr, z)
            val undo = if (action is TaskAction.Undo || action is TaskAction.ChangeInterval) null
            else TaskAction.Undo(before, tr.created?.id, label)
            ActResult(label, undo, tr.occurrence)
        }
        if (result != null) onChanged()
        result
    }

    private fun describe(a: TaskAction, tr: Transition, z: ZoneId): String {
        val next = tr.occurrence.nextReminderAt?.let { Format.whenShort(it, clock(), z) }
        return when (a) {
            TaskAction.Start -> "In progress – we'll check in later"
            TaskAction.Later -> "Later" + (next?.let { " · $it" } ?: "")
            is TaskAction.SkipAhead -> "Skipped ahead" + (next?.let { " to $it" } ?: "")
            TaskAction.Done -> if (tr.created != null) "Done – next one is scheduled" else "Done"
            TaskAction.Cancel -> "Removed"
            is TaskAction.OverrideNext -> "Next reminder " + (next ?: "cleared")
            is TaskAction.ChangeInterval -> "Reminder frequency updated"
            is TaskAction.Undo -> "Undone"
        }
    }

    // ------------------------------------------------------------------ alarms

    /**
     * Runs on every alarm, boot, time change and app start. Idempotent:
     *  1. rolls missed recurring occurrences forward (no backlog),
     *  2. records each due reminder once (a late alarm fires one reminder, not one per missed interval),
     *  3. returns what to post.
     */
    suspend fun processDue(): NotificationPlan = mutex.withLock {
        val now = clock(); val z = zone(); val engine = engine()
        val plan = db.withTransaction {
            val tasks = dao.allTasks().associate { it.id to task(it) }
            for (oe in dao.active()) {
                val t = tasks[oe.taskId] ?: continue
                engine.rollForwardIfMissed(t, occ(oe), now, z)?.let { persist(it) }
            }
            val due = dao.due(now.toEpochMilli()).mapNotNull { oe ->
                val t = tasks[oe.taskId] ?: return@mapNotNull null
                val tr = engine.onReminderShown(t, occ(oe), now, z)
                persist(tr)
                DueItem(t, tr.occurrence, engine.dueInstant(t, tr.occurrence, z))
            }
            val last = settings.lastAudibleAt.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
            NotificationPlanner.plan(due, now, last, settings.current.reminders)
        }
        if (plan.alerted) settings.lastAudibleAt = now.toEpochMilli()
        if (!plan.isEmpty) onChanged()
        plan
    }

    /** After a time-zone change: keep absolute times but move reminders out of the new quiet hours. */
    suspend fun realignForZone() = mutex.withLock {
        val z = zone(); val engine = engine()
        db.withTransaction {
            val tasks = dao.allTasks().associate { it.id to task(it) }
            for (oe in dao.active()) {
                val t = tasks[oe.taskId] ?: continue
                val o = occ(oe)
                val aligned = engine.realignForZone(t, o, z)
                if (aligned != o) dao.upsertOccurrence(entity(aligned))
            }
        }
        onChanged()
    }

    suspend fun nextReminderAt(): Instant? = dao.nextReminderAt()?.let(Instant::ofEpochMilli)

    /** Open items whose reminder has fired (the due queue), most pressing first. */
    suspend fun dueQueue(): List<TaskItem> {
        val now = clock(); val z = zone(); val engine = engine()
        val tasks = dao.allTasks().associate { it.id to task(it) }
        return dao.active().mapNotNull { oe ->
            val t = tasks[oe.taskId] ?: return@mapNotNull null
            val o = occ(oe)
            if (!engine.isDue(o, now) && o.lastRemindedAt == null) return@mapNotNull null
            if (o.status != OccurrenceStatus.OPEN) return@mapNotNull null
            TaskItem(t, o, views().viewOf(t, o, now, z), engine.dueInstant(t, o, z))
        }.sortedBy { it.occurrence.nextReminderAt ?: Instant.MAX }
    }

    // ------------------------------------------------------------------ AI hand-off

    suspend fun delegated(occurrenceId: String, jobId: String) = applySimple(occurrenceId) { _, o -> engine().delegateToAi(o, jobId, clock()) }
    suspend fun aiNeedsInput(occurrenceId: String, question: String) = applySimple(occurrenceId) { _, o ->
        if (o.status == OccurrenceStatus.AI_WORKING) engine().aiNeedsInput(o, clock(), question) else null
    }
    suspend fun aiResumed(occurrenceId: String, jobId: String) = applySimple(occurrenceId) { _, o ->
        if (o.status == OccurrenceStatus.OPEN && o.activeJobId == jobId) engine().delegateToAi(o, jobId, clock()) else null
    }
    suspend fun aiCompletedVerified(occurrenceId: String, detail: String) = applySimple(occurrenceId) { t, o ->
        if (!o.status.isTerminal) engine().complete(t, o, clock(), zone(), detail) else null
    }
    suspend fun aiStopped(occurrenceId: String, failed: Boolean, reason: String) = applySimple(occurrenceId) { t, o ->
        if (!o.status.isTerminal) engine().aiStopped(t, o, clock(), zone(), failed, reason) else null
    }

    private suspend fun applySimple(occurrenceId: String, f: (Task, Occurrence) -> Transition?) = mutex.withLock {
        val changed = db.withTransaction {
            val o = dao.occurrence(occurrenceId)?.let(::occ) ?: return@withTransaction false
            val t = dao.task(o.taskId)?.let(::task) ?: return@withTransaction false
            val tr = try { f(t, o) } catch (e: IllegalTransition) { null } ?: return@withTransaction false
            persist(tr)
            true
        }
        if (changed) onChanged()
    }
}
