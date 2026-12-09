package app.spillway.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Core objects are stored as JSON (the core module owns their shape) next to the columns we query on.
 * One source of truth for semantics, and Room only needs to know about ids, states and times.
 */

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val archived: Boolean,
    val createdAt: Long,
    val captureId: String?,
    val json: String,
)

@Entity(tableName = "occurrences", indices = [Index("taskId"), Index("status"), Index("nextReminderAt")])
data class OccurrenceEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val status: String,
    val nextReminderAt: Long?,
    val completedAt: Long?,
    val version: Long,
    val json: String,
)

@Entity(tableName = "events", indices = [Index("taskId"), Index("occurrenceId")])
data class EventEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val occurrenceId: String?,
    val type: String,
    val at: Long,
    val json: String,
)

/** The original words, kept even after tasks are edited or deleted. */
@Entity(tableName = "captures")
data class CaptureEntity(
    @PrimaryKey val id: String,
    val transcript: String,
    val editedTranscript: String?,
    val extractor: String,
    val sttEngine: String?,
    val createdAt: Long,
    val notes: String?,
)

@Entity(tableName = "jobs", indices = [Index("taskId"), Index("state")])
data class JobEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val occurrenceId: String,
    val state: String,
    val updatedAt: Long,
    val version: Long,
    val json: String,
)

@Entity(tableName = "actions", indices = [Index("jobId"), Index("tool"), Index("status")])
data class ActionEntity(
    @PrimaryKey val key: String,
    val jobId: String,
    val tool: String,
    val status: String,
    val updatedAt: Long,
    val json: String,
)

@Dao
interface TaskDao {
    @Upsert suspend fun upsertTask(t: TaskEntity)
    @Upsert suspend fun upsertOccurrence(o: OccurrenceEntity)
    @Upsert suspend fun insertEvents(e: List<EventEntity>)
    @Upsert suspend fun upsertCapture(c: CaptureEntity)

    @Query("SELECT * FROM tasks WHERE id = :id") suspend fun task(id: String): TaskEntity?
    @Query("SELECT * FROM tasks") suspend fun allTasks(): List<TaskEntity>
    @Query("SELECT * FROM occurrences WHERE id = :id") suspend fun occurrence(id: String): OccurrenceEntity?
    @Query("DELETE FROM occurrences WHERE id = :id") suspend fun deleteOccurrence(id: String)
    @Query("SELECT * FROM occurrences WHERE taskId = :taskId") suspend fun occurrencesFor(taskId: String): List<OccurrenceEntity>
    @Query("SELECT * FROM occurrences WHERE status IN ('OPEN','IN_PROGRESS','AI_WORKING')") suspend fun active(): List<OccurrenceEntity>
    @Query("SELECT * FROM occurrences WHERE status IN ('OPEN','IN_PROGRESS') AND nextReminderAt IS NOT NULL AND nextReminderAt <= :now")
    suspend fun due(now: Long): List<OccurrenceEntity>
    @Query("SELECT MIN(nextReminderAt) FROM occurrences WHERE status IN ('OPEN','IN_PROGRESS') AND nextReminderAt IS NOT NULL")
    suspend fun nextReminderAt(): Long?
    @Query("SELECT * FROM events WHERE taskId = :taskId ORDER BY at DESC") fun eventsFor(taskId: String): Flow<List<EventEntity>>
    @Query("SELECT * FROM events WHERE at >= :since") suspend fun eventsSince(since: Long): List<EventEntity>
    @Query("SELECT * FROM occurrences") suspend fun allOccurrences(): List<OccurrenceEntity>
    @Query("SELECT * FROM events") suspend fun allEvents(): List<EventEntity>
    @Query("SELECT * FROM captures") suspend fun allCaptures(): List<CaptureEntity>
    @Query("SELECT * FROM captures WHERE id = :id") suspend fun capture(id: String): CaptureEntity?
    @Query("SELECT * FROM captures ORDER BY createdAt DESC LIMIT 100") fun observeCaptures(): Flow<List<CaptureEntity>>
    @Query("SELECT COUNT(*) FROM tasks WHERE captureId = :captureId") suspend fun taskCountFor(captureId: String): Int

    @Query("SELECT * FROM tasks WHERE archived = 0") fun observeTasks(): Flow<List<TaskEntity>>
    /** Active occurrences plus completed ones from the last 14 days (the Completed view). */
    @Query("SELECT * FROM occurrences WHERE status IN ('OPEN','IN_PROGRESS','AI_WORKING') OR (completedAt IS NOT NULL AND completedAt >= :since)")
    fun observeOccurrences(since: Long): Flow<List<OccurrenceEntity>>
    @Query("SELECT * FROM tasks WHERE id = :id") fun observeTask(id: String): Flow<TaskEntity?>
    @Query("SELECT * FROM occurrences WHERE taskId = :taskId") fun observeOccurrencesFor(taskId: String): Flow<List<OccurrenceEntity>>
}

@Dao
interface JobDao {
    @Upsert suspend fun upsert(j: JobEntity)
    @Query("SELECT * FROM jobs WHERE id = :id") suspend fun job(id: String): JobEntity?
    @Query("SELECT * FROM jobs WHERE id = :id") fun observe(id: String): Flow<JobEntity?>
    @Query("SELECT * FROM jobs ORDER BY updatedAt DESC LIMIT 200") fun observeAll(): Flow<List<JobEntity>>
    @Query("SELECT * FROM jobs WHERE state IN ('QUEUED','WORKING')") suspend fun runnable(): List<JobEntity>

    @Upsert suspend fun upsertAction(a: ActionEntity)
    @Query("SELECT * FROM actions WHERE `key` = :key") suspend fun action(key: String): ActionEntity?
    @Query("SELECT * FROM actions WHERE jobId = :jobId") suspend fun actionsFor(jobId: String): List<ActionEntity>
    @Query("SELECT * FROM actions WHERE tool = 'checkout_order' AND status = 'SUCCEEDED'") suspend fun successfulPurchases(): List<ActionEntity>
}

@Database(
    entities = [TaskEntity::class, OccurrenceEntity::class, EventEntity::class, CaptureEntity::class, JobEntity::class, ActionEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class SpillwayDatabase : RoomDatabase() {
    abstract fun tasks(): TaskDao
    abstract fun jobs(): JobDao

    companion object {
        fun open(context: Context): SpillwayDatabase =
            Room.databaseBuilder(context, SpillwayDatabase::class.java, "spillway.db").build()
    }
}
