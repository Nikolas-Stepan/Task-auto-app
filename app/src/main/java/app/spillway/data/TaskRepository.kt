package app.spillway.data

import androidx.room.withTransaction
import app.spillway.core.automation.FollowUps
import app.spillway.core.automation.Merging
import app.spillway.core.automation.RepeatDetector
import app.spillway.core.automation.TextMatch
import app.spillway.core.extract.DraftTask
import app.spillway.core.model.CheckItem
import app.spillway.core.model.Deadline
import app.spillway.core.model.Frequency
import app.spillway.core.model.PreparedDraft
import app.spillway.core.model.RecurrenceRule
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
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
    data class Undo(val previousJson: String, val createdOccurrenceId: String?, val label: String,
                    val createdTaskId: String? = null, val previousChecklist: List<CheckItem>? = null) : TaskAction
}

data class ActResult(val message: String, val undo: TaskAction.Undo?, val occurrence: Occurrence)

/** What filing a dictation did: new slips, slips it updated instead of duplicating, and repeat offers. */
data class SaveSummary(
    val created: List<Task>,
    val merged: List<Task>,
    val repeats: List<Pair<Task, RepeatDetector.Suggestion>>,
) {
    val all get() = created + merged
}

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
    /** When a calendar event is on right now: when it ends (set by the app graph; null = free or unknown). */
    var busyUntil: suspend (Instant) -> Instant? = { null }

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

    fun observeItems(includeHistory: Boolean = false): Flow<List<TaskItem>> {
        val since = if (includeHistory) Long.MIN_VALUE else clock().minus(Duration.ofDays(14)).toEpochMilli()
        return combine(dao.observeTasks(), dao.observeOccurrences(since), minuteTicker) { tasks, occs, _ ->
            val byId = tasks.associate { it.id to task(it) }
            val now = clock(); val z = zone(); val engine = engine(); val views = views()
            occs.mapNotNull { oe ->
                val t = byId[oe.taskId] ?: return@mapNotNull null
                val o = occ(oe)
                TaskItem(t, o, views.viewOf(t, o, now, z), engine.dueInstant(t, o, z))
            }
        }.flowOn(Dispatchers.Default)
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
    suspend fun saveCapture(capture: CaptureEntity, drafts: List<DraftTask>): List<Task> = saveCaptureDetailed(capture, drafts).all

    suspend fun saveCaptureDetailed(capture: CaptureEntity, drafts: List<DraftTask>): SaveSummary = mutex.withLock {
        val now = clock(); val z = zone(); val engine = engine()
        val auto = settings.current.automation
        val summary: SaveSummary = db.withTransaction {
            dao.upsertCapture(capture)
            val all = dao.allTasks().map(::task)
            // Open slips a new item could belong to (only ones with an active occurrence).
            val activeIds = if (auto.mergeDuplicates) dao.active().mapTo(hashSetOf()) { it.taskId } else emptySet()
            val open = all.filterTo(mutableListOf()) { !it.archived && it.id in activeIds }
            val created = mutableListOf<Task>(); val merged = mutableListOf<Task>()
            for (d in drafts) {
                if (dao.task(d.localId) != null) continue // already saved
                val target = if (auto.mergeDuplicates) Merging.targetFor(d, open) else null
                if (target != null) {
                    val m = Merging.merge(target, d)
                    dao.upsertTask(entity(m))
                    retime(m, now, z, "Said again – added to this slip")
                    open[open.indexOfFirst { it.id == m.id }] = m
                    merged.removeAll { it.id == m.id }; merged += m
                    continue
                }
                val task = Task(
                    id = d.localId, title = d.title.trim(), notes = d.notes,
                    category = d.category ?: Sourced(Category.OTHER, Provenance.DEFAULT),
                    urgency = d.urgency ?: Sourced(app.spillway.core.model.Urgency.NORMAL, Provenance.DEFAULT),
                    deadline = d.deadline, recurrence = d.recurrence, recurrenceUnspecified = d.recurrenceUnspecified,
                    reminder = (d.reminder ?: engine.defaultPolicy(d.deadline?.value, now, z)).let { r -> d.alert?.let { r.copy(alert = it) } ?: r },
                    people = d.people, purchase = d.purchase, clarifications = d.clarifications,
                    createdAt = now, captureId = capture.id, checklist = d.checklist,
                )
                dao.upsertTask(entity(task))
                persist(engine.createFirstOccurrence(task, now, z))
                created += task
                if (auto.mergeDuplicates) open += task
            }
            val repeats = if (!auto.spotRepeats) emptyList() else {
                val today = now.atZone(z).toLocalDate()
                val history = all.map { it.title to it.createdAt.atZone(z).toLocalDate() }
                val offered = settings.repeatOffered
                created.filter { it.recurrence == null && it.checklist.isEmpty() && key(it.title) !in offered }
                    .mapNotNull { t -> RepeatDetector.suggest(t.title, history, today)?.let { t to it } }
            }
            SaveSummary(created, merged, repeats)
        }
        if (summary.repeats.isNotEmpty()) settings.repeatOffered = settings.repeatOffered + summary.repeats.map { key(it.first.title) }
        onChanged()
        summary
    }

    private fun key(title: String) = TextMatch.tokens(title).sorted().joinToString(" ")

    /** Re-times reminders after an edit, like [updateTask] does, with a history line. */
    private suspend fun retime(task: Task, now: Instant, z: ZoneId, detail: String) {
        val engine = engine()
        for (oe in dao.occurrencesFor(task.id)) {
            val o = occ(oe)
            if (o.status.isTerminal) continue
            val retimed = if (o.reminderCount == 0 && !o.nextReminderIsOverride && o.status == OccurrenceStatus.OPEN) {
                o.copy(nextReminderAt = engine.firstReminderFor(task, o, now, z), version = o.version + 1)
            } else o
            persist(Transition(retimed, listOf(TaskEvent(UUID.randomUUID().toString(), task.id, o.id, EventType.EDITED, now, detail, retimed.nextReminderAt))))
        }
    }

    /** The message to show, and the completing action (with its Undo) when the last tick finished the slip. */
    suspend fun toggleCheck(taskId: String, index: Int): Pair<String, ActResult?>? {
        val (msg, completeOcc, before) = mutex.withLock {
            val t = dao.task(taskId)?.let(::task) ?: return null
            if (index !in t.checklist.indices) return null
            if (t.checklist.all { it.done } && dao.occurrencesFor(taskId).none { !occ(it).status.isTerminal }) return "This list is finished" to null
            val list = t.checklist.mapIndexed { i, c -> if (i == index) c.copy(done = !c.done) else c }
            dao.upsertTask(entity(t.copy(checklist = list)))
            val last = if (list.all { it.done }) dao.occurrencesFor(taskId).map(::occ).firstOrNull { !it.status.isTerminal } else null
            Triple("${list.count { it.done }} of ${list.size} ticked", last, t.checklist)
        }
        if (completeOcc != null) act(completeOcc.id, TaskAction.Done)?.let {
            return "All ticked – done" to it.copy(undo = it.undo?.copy(previousChecklist = before))
        }
        onChanged()
        return msg to null
    }

    /** Turns a one-off slip into a repeating one (from the "you add this every week" offer). */
    suspend fun makeRecurring(taskId: String, frequency: Frequency, interval: Int) = mutex.withLock {
        val now = clock(); val z = zone()
        db.withTransaction {
            val t = dao.task(taskId)?.let(::task) ?: return@withTransaction
            val today = now.atZone(z).toLocalDate()
            val rule = RecurrenceRule(frequency, interval, startDate = today, time = t.deadline?.value?.time)
            val nt = t.copy(recurrence = Sourced(rule, Provenance.USER_EDITED), recurrenceUnspecified = false)
            dao.upsertTask(entity(nt))
            dao.occurrencesFor(taskId).map(::occ).filter { !it.status.isTerminal && it.occurrenceDate == null }.forEach { o ->
                persist(Transition(o.copy(occurrenceDate = today, version = o.version + 1),
                    listOf(TaskEvent(UUID.randomUUID().toString(), taskId, o.id, EventType.EDITED, now, "Now repeats ${ruleLabel(rule)}"))))
            }
        }
        onChanged()
    }

    private fun ruleLabel(rule: RecurrenceRule) = app.spillway.core.reminder.RecurrenceCalculator.describe(rule).lowercase()

    /** Stores a message the on-device AI prepared for this slip. */
    suspend fun setPreparedDraft(taskId: String, draft: PreparedDraft?) = mutex.withLock {
        val t = dao.task(taskId)?.let(::task) ?: return@withLock
        dao.upsertTask(entity(t.copy(preparedDraft = draft)))
        onChanged()
    }

    /** End of day: everything still waiting for today moves its next reminder to tomorrow morning. */
    suspend fun carryOverToTomorrow(): List<String> = mutex.withLock {
        val now = clock(); val z = zone(); val engine = engine()
        val waking = settings.current.reminders.wakingHours
        val tomorrow = waking.startOn(now.atZone(z).toLocalDate().plusDays(1), z)
        val moved: List<String> = db.withTransaction {
            val tasks = dao.allTasks().associate { it.id to task(it) }
            dao.active().map(::occ).filter { o ->
                val t = tasks[o.taskId] ?: return@filter false
                o.status == OccurrenceStatus.OPEN && o.assignee == app.spillway.core.model.Assignee.USER &&
                    !t.archived && t.reminder.respectQuietHours && t.reminder.alert != app.spillway.core.model.AlertStyle.ALARM &&
                    o.nextReminderAt?.isBefore(tomorrow) == true
            }.map { o ->
                persist(engine.carryToTomorrow(o, now, z))
                tasks.getValue(o.taskId).title
            }
        }
        if (moved.isNotEmpty()) onChanged()
        moved
    }

    /** Everything needed to rebuild the desk: task/occurrence/event JSON as stored, plus the transcripts. */
    data class BackupRows(val tasks: List<String>, val occurrences: List<String>, val events: List<String>, val captures: List<CaptureEntity>)

    suspend fun exportRows(): BackupRows = mutex.withLock {
        BackupRows(dao.allTasks().map { it.json }, dao.allOccurrences().map { it.json }, dao.allEvents().map { it.json }, dao.allCaptures())
    }

    /** Restores a backup on top of what is here (same ids are replaced, nothing is deleted). Returns the task count. */
    suspend fun importRows(rows: BackupRows): Int = mutex.withLock {
        val n: Int = db.withTransaction {
            rows.captures.forEach { dao.upsertCapture(it) }
            val tasks = rows.tasks.map { json.decodeFromString(Task.serializer(), it) }
            tasks.forEach { dao.upsertTask(entity(it)) }
            rows.occurrences.map { json.decodeFromString(Occurrence.serializer(), it) }.forEach { dao.upsertOccurrence(entity(it)) }
            dao.insertEvents(entities(rows.events.map { json.decodeFromString(TaskEvent.serializer(), it) }))
            tasks.size
        }
        onChanged()
        n
    }

    /** Counts for the Sunday review. */
    suspend fun weekCounts(since: Instant): Pair<Int, Int> {
        val done = dao.eventsSince(since.toEpochMilli()).count { it.type == EventType.COMPLETED.name }
        val added = dao.allTasks().count { it.createdAt >= since.toEpochMilli() && !it.archived }
        return done to added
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
                        val previous = json.decodeFromString(Occurrence.serializer(), action.previousJson)
                        if (previous.id != o.id || o.version != previous.version + 1) return@withTransaction null
                        action.createdOccurrenceId?.let { id ->
                            val created = dao.occurrence(id)?.let(::occ) ?: return@withTransaction null
                            if (created.version != 0L || created.status != OccurrenceStatus.OPEN) return@withTransaction null
                            dao.deleteOccurrence(id)
                        }
                        action.previousChecklist?.let { dao.upsertTask(entity(t.copy(checklist = it))) }
                        engine.undo(previous, o, now, action.label)
                    }
                }
            } catch (e: IllegalTransition) {
                return@withTransaction null
            }
            persist(tr)
            if (tr.created != null && t.checklist.isNotEmpty()) {
                dao.upsertTask(entity(t.copy(checklist = t.checklist.map { it.copy(done = false) })))
            }
            if (action is TaskAction.Undo) action.createdTaskId?.let { withdraw(it, now) }
            var label = describe(action, tr, z)
            // "Ask Peter for the invoice" done → check back in a few days.
            val follow = if (action == TaskAction.Done && settings.current.automation.followUps) FollowUps.forCompleted(t) else null
            val followTask = follow?.let { f ->
                val date = now.atZone(z).toLocalDate().plusDays(f.after.toDays())
                val deadline = Sourced(Deadline(date, phrase = "in ${f.after.toDays()} days"), Provenance.AI_SUGGESTED)
                Task(
                    id = UUID.randomUUID().toString(), title = f.title, category = Sourced(Category.MESSAGE, Provenance.AI_SUGGESTED),
                    deadline = deadline, reminder = engine.defaultPolicy(deadline.value, now, z),
                    people = listOf(Sourced(f.person, Provenance.AI_SUGGESTED)), createdAt = now, followUpOf = t.id,
                ).also { ft ->
                    dao.upsertTask(entity(ft))
                    persist(engine.createFirstOccurrence(ft, now, z))
                    label += " · I'll check back with ${f.person} on ${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Format.locale)}"
                }
            }
            val undo = if (action is TaskAction.Undo || action is TaskAction.ChangeInterval) null
            else TaskAction.Undo(before, tr.created?.id, label, followTask?.id, t.checklist.takeIf { tr.created != null })
            ActResult(label, undo, tr.occurrence)
        }
        if (result != null) onChanged()
        result
    }

    /** Archives a task created as a side effect (e.g. a follow-up) when the action that made it is undone. */
    private suspend fun withdraw(taskId: String, now: Instant) {
        val t = dao.task(taskId)?.let(::task) ?: return
        dao.upsertTask(entity(t.copy(archived = true)))
        dao.occurrencesFor(taskId).map(::occ).filter { !it.status.isTerminal }.forEach { persist(engine().cancel(it, now)) }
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
        val reminders = settings.current.reminders
        // In a meeting? Hold ordinary reminders until it ends (alarms still ring).
        val busy = if (settings.current.automation.calendarAware) runCatching { busyUntil(now) }.getOrNull()
            ?.takeIf { it.isAfter(now) && it.isBefore(now.plus(Duration.ofHours(4))) } else null
        val plan = db.withTransaction {
            val tasks = dao.allTasks().associate { it.id to task(it) }
            for (oe in dao.active()) {
                val t = tasks[oe.taskId] ?: continue
                engine.rollForwardIfMissed(t, occ(oe), now, z)?.let { persist(it) }
            }
            val due = dao.due(now.toEpochMilli()).mapNotNull { oe ->
                val t = tasks[oe.taskId] ?: return@mapNotNull null
                val o = occ(oe)
                if (busy != null && reminders.alertFor(t, engine.dueInstant(t, o, z), now) != app.spillway.core.model.AlertStyle.ALARM) {
                    persist(engine.holdUntil(o, busy, now, "Held during a calendar event"))
                    return@mapNotNull null
                }
                val tr = engine.onReminderShown(t, o, now, z)
                persist(tr)
                DueItem(t, tr.occurrence, engine.dueInstant(t, tr.occurrence, z))
            }
            val last = settings.lastAudibleAt.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
            val p = NotificationPlanner.plan(due, now, last, reminders)
            // The "you keep pushing this back" question is asked once per occurrence. Not a version bump:
            // the notification being posted carries the current version for its buttons.
            for (id in p.stuck) dao.occurrence(id)?.let(::occ)?.let { dao.upsertOccurrence(entity(it.copy(stuckPromptedAt = now))) }
            p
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
