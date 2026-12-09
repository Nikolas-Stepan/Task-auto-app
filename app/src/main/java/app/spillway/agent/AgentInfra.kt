package app.spillway.agent

import app.spillway.core.agent.ActionRecord
import app.spillway.core.agent.ActionStatus
import app.spillway.core.agent.AgentJob
import app.spillway.core.agent.ConcurrentModification
import app.spillway.core.agent.JobStore
import app.spillway.core.agent.LlmProvider
import app.spillway.core.agent.ProviderConfig
import app.spillway.core.agent.ProviderException
import app.spillway.core.agent.ProviderKind
import app.spillway.core.agent.providers.AnthropicProvider
import app.spillway.core.agent.providers.OpenAiCompatibleChatProvider
import app.spillway.core.agent.providers.OpenAiResponsesProvider
import app.spillway.data.ActionEntity
import app.spillway.data.JobEntity
import app.spillway.data.SecretStore
import app.spillway.data.SettingsStore
import app.spillway.data.SpillwayDatabase
import androidx.room.withTransaction
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Builds providers strictly from the user's saved connections. A job is bound to one provider id: if that
 * connection is removed the job fails – it is never silently moved to another (possibly paid) provider.
 */
class ProviderRegistry(private val settings: SettingsStore, private val secrets: SecretStore, http: OkHttpClient) {
    private val http = http.newBuilder().readTimeout(180, TimeUnit.SECONDS).callTimeout(240, TimeUnit.SECONDS).build()

    fun config(id: String): ProviderConfig? = settings.current.providers.firstOrNull { it.id == id }

    fun provider(id: String): LlmProvider? {
        val cfg = config(id) ?: return null
        val key = { secrets.get(cfg.credentialRef) ?: throw ProviderException("No API key saved for ${cfg.displayName}.", retryable = false) }
        return when (cfg.kind) {
            ProviderKind.ANTHROPIC -> AnthropicProvider(cfg, key, refusalFallback = settings.current.anthropicRefusalFallback)
            ProviderKind.OPENAI -> OpenAiResponsesProvider(cfg, key, http)
            ProviderKind.XAI -> OpenAiCompatibleChatProvider(cfg, key, http)
            ProviderKind.OPENAI_COMPATIBLE -> {
                if (cfg.baseUrl.isNullOrBlank()) null else OpenAiCompatibleChatProvider(cfg, key, http)
            }
        }
    }
}

/** Durable job store backed by Room with the same optimistic-version rule as the core in-memory store. */
class RoomJobStore(private val db: SpillwayDatabase) : JobStore {
    private val dao = db.jobs()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun decode(e: JobEntity): AgentJob = json.decodeFromString(AgentJob.serializer(), e.json)
    fun decode(e: ActionEntity): ActionRecord = json.decodeFromString(ActionRecord.serializer(), e.json)

    override suspend fun load(id: String): AgentJob? = dao.job(id)?.let(::decode)

    override suspend fun save(job: AgentJob) = db.withTransaction {
        val cur = dao.job(job.id)
        if (cur != null && cur.version != job.version - 1) throw ConcurrentModification("job ${job.id}: stored v${cur.version}, writing v${job.version}")
        dao.upsert(JobEntity(job.id, job.taskId, job.occurrenceId, job.state.name, job.updatedAtEpochMs, job.version, json.encodeToString(AgentJob.serializer(), job)))
    }

    override suspend fun ledger(key: String): ActionRecord? = dao.action(key)?.let(::decode)
    override suspend fun putLedger(record: ActionRecord) =
        dao.upsertAction(ActionEntity(record.key, record.jobId, record.tool, record.status.name, record.updatedAtEpochMs, json.encodeToString(ActionRecord.serializer(), record)))
    override suspend fun ledgerForJob(jobId: String): List<ActionRecord> = dao.actionsFor(jobId).map(::decode)
    override suspend fun successfulPurchases(): List<ActionRecord> = dao.successfulPurchases().map(::decode).filter { it.status == ActionStatus.SUCCEEDED }
}
