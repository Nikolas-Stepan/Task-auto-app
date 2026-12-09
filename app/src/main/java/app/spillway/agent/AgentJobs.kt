package app.spillway.agent

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.spillway.SpillwayApp
import app.spillway.core.agent.AgentJob
import app.spillway.core.agent.AgentRunner
import app.spillway.core.agent.AgentTool
import app.spillway.core.agent.BriefBuilder
import app.spillway.core.agent.ConcurrentModification
import app.spillway.core.agent.JobState
import app.spillway.core.agent.isTerminal
import app.spillway.core.agent.OutcomeKind
import app.spillway.core.agent.ProviderException
import app.spillway.core.agent.tools.BraveSearchTool
import app.spillway.core.agent.tools.CheckoutOrderTool
import app.spillway.core.agent.tools.FetchUrlTool
import app.spillway.core.agent.tools.PrepareOrderTool
import app.spillway.core.agent.tools.ReadPreferencesTool
import app.spillway.data.SecretStore
import app.spillway.data.SettingsStore
import app.spillway.data.SpillwayDatabase
import app.spillway.data.TaskItem
import app.spillway.data.TaskRepository
import app.spillway.notifications.Notifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

const val BRAVE_KEY_REF = "search.brave"

/**
 * Durable AI jobs: Queued → Working → Needs input / Completed / Failed / Cancelled.
 * Jobs run in WorkManager (survive process death and reboots), persist every step, and keep the task's
 * reminders paused while the AI works. Spillway has no server: the phone talks to the provider directly.
 */
class AgentJobs(
    private val context: Context,
    private val db: SpillwayDatabase,
    private val settings: SettingsStore,
    private val secrets: SecretStore,
    private val registry: ProviderRegistry,
    private val tasks: TaskRepository,
    private val notifier: Notifier,
    private val http: OkHttpClient,
) {
    val store = RoomJobStore(db)

    private fun tools(): List<AgentTool> = buildList {
        add(FetchUrlTool(http))
        if (secrets.has(BRAVE_KEY_REF)) add(BraveSearchTool(http, { secrets.get(BRAVE_KEY_REF) }))
        add(ReadPreferencesTool { settings.current.preferences })
        add(ReadCalendarTool(context))
        add(CreateCalendarEventTool(context))
        add(FindContactTool(context))
        add(DraftMessageTool())
        add(HandOffMessageTool())
        if (settings.current.smsSendingEnabled) add(SendSmsTool(context))
        add(PrepareOrderTool())
        add(CheckoutOrderTool())
    }

    fun runner() = AgentRunner(store, { registry.provider(it) }, tools(), { settings.current.policy })

    fun observeAll(): Flow<List<AgentJob>> = db.jobs().observeAll().map { l -> l.map(store::decode) }
    fun observe(id: String): Flow<AgentJob?> = db.jobs().observe(id).map { it?.let(store::decode) }
    suspend fun ledger(jobId: String) = store.ledgerForJob(jobId)

    /** Creates the job, pauses the task's reminders and starts work. The caller has shown the privacy notice. */
    suspend fun delegate(item: TaskItem, providerId: String, outcome: OutcomeKind, extraInstructions: String?): AgentJob {
        val brief = BriefBuilder.build(item.task, sourceTextFor(item), extraInstructions)
        val r = runner()
        val job = r.newJob(item.task.id, item.occurrence.id, item.task.title, brief, outcome, providerId)
        r.enqueue(job)
        tasks.delegated(item.occurrence.id, job.id)
        schedule(job.id)
        return job
    }

    private suspend fun sourceTextFor(item: TaskItem): String? {
        val cap = item.task.captureId?.let { tasks.capture(it) } ?: return null
        val transcript = cap.editedTranscript ?: cap.transcript
        // Only the sentence(s) this task came from, not the whole brain dump.
        val words = item.task.title.lowercase().split(Regex("\\W+")).filter { it.length > 3 }
        return transcript.split(Regex("(?<=[.!?])\\s+")).filter { s -> words.any { it in s.lowercase() } }.joinToString(" ").ifBlank { null }
    }

    fun schedule(jobId: String) {
        val req = OneTimeWorkRequestBuilder<AgentWorker>()
            .setInputData(workDataOf("jobId" to jobId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag("agent-job")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("job:$jobId", ExistingWorkPolicy.REPLACE, req)
    }

    suspend fun answer(jobId: String, text: String) = after(runner().answer(jobId, text)).also { schedule(jobId) }
    suspend fun decide(jobId: String, approve: Boolean) = after(runner().decide(jobId, approve)).also { schedule(jobId) }
    suspend fun confirmOutcome(jobId: String, happened: Boolean, reference: String?) = after(runner().confirmOutcome(jobId, happened, reference)).also { schedule(jobId) }
    suspend fun cancel(jobId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("job:$jobId")
        after(runner().cancel(jobId))
    }

    suspend fun resumeRunnable() = db.jobs().runnable().forEach { schedule(it.id) }

    /** Keeps the task in step with the job and tells the user when they are needed. */
    suspend fun after(job: AgentJob): AgentJob {
        notifier.job(job)
        when (job.state) {
            JobState.NEEDS_INPUT -> tasks.aiNeedsInput(job.occurrenceId, "AI needs you: ${job.taskTitle}")
            JobState.QUEUED, JobState.WORKING -> tasks.aiResumed(job.occurrenceId, job.id)
            JobState.COMPLETED -> {
                val r = job.result
                if (r != null && r.verified) tasks.aiCompletedVerified(job.occurrenceId, r.statusNote ?: "Completed by AI")
                else tasks.aiNeedsInput(job.occurrenceId, "AI finished – check the result and mark done")
            }
            JobState.FAILED -> tasks.aiStopped(job.occurrenceId, failed = true, reason = job.failure ?: "AI job failed")
            JobState.CANCELLED -> tasks.aiStopped(job.occurrenceId, failed = false, reason = "You cancelled the AI job")
        }
        return job
    }
}

class AgentWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = info("Working on an AI job")

    private fun info(text: String) = ForegroundInfo(
        7_000, SpillwayApp.graph(applicationContext).notifier.downloadNotification(text, 0, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    override suspend fun doWork(): Result {
        val g = SpillwayApp.graph(applicationContext)
        val jobId = inputData.getString("jobId") ?: return Result.failure()
        val job = g.agentJobs.store.load(jobId) ?: return Result.failure()
        if (job.state.isTerminal || job.pending != null) return Result.success()
        runCatching { setForeground(info("Working on ${job.taskTitle}")) }
        return try {
            g.agentJobs.after(g.agentJobs.runner().run(jobId))
            Result.success()
        } catch (e: ProviderException) {
            // Temporary provider problem (rate limit, overload, network). Same provider, later – never another one.
            g.agentJobs.store.load(jobId)?.let { g.notifier.job(it) }
            if (runAttemptCount < 6) Result.retry() else {
                g.agentJobs.store.load(jobId)?.let { j ->
                    g.agentJobs.store.save(j.copy(state = JobState.FAILED, failure = "Provider unavailable after several tries: ${e.message}", version = j.version + 1, updatedAtEpochMs = System.currentTimeMillis()))
                    g.agentJobs.after(g.agentJobs.store.load(jobId)!!)
                }
                Result.failure()
            }
        } catch (e: ConcurrentModification) {
            // The user acted on the job meanwhile (cancel/answer); the latest state wins.
            g.agentJobs.store.load(jobId)?.let { g.agentJobs.after(it) }
            Result.success()
        }
    }
}
