package app.spillway.models

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.StatFs
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.spillway.BuildConfig
import app.spillway.SpillwayApp
import app.spillway.core.capture.Acquired
import app.spillway.core.capture.ModelSlot
import app.spillway.core.decision.DecisionModel
import app.spillway.core.decision.LinearDecisionClassifier
import app.spillway.core.extract.LlmExtractor
import app.spillway.core.automation.MessageDrafter
import app.spillway.core.extract.TaskExtractor
import app.spillway.core.inference.SpeechToText
import app.spillway.core.inference.jni.LlamaCppLlm
import app.spillway.core.inference.jni.WhisperCppStt
import app.spillway.core.models.DownloadEvent
import app.spillway.core.models.DownloadFailure
import app.spillway.core.models.InstalledModel
import app.spillway.core.models.ModelCatalog
import app.spillway.core.models.ModelDownloader
import app.spillway.core.models.ModelRole
import app.spillway.core.models.ModelSpec
import app.spillway.data.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Honest model states shown in the Models screen. */
sealed interface ModelState {
    data class NotInstalled(val partialBytes: Long) : ModelState
    data class Downloading(val done: Long, val total: Long?) : ModelState
    data object Verifying : ModelState
    data class Installed(val info: InstalledModel, val active: Boolean, val loadError: String?) : ModelState
    data class Failed(val message: String, val partialBytes: Long) : ModelState
    data class Unsupported(val reason: String) : ModelState
}

class ModelManager(private val context: Context, private val settings: SettingsStore, http: OkHttpClient) {
    val dir = File(context.filesDir, "models")
    val downloader = ModelDownloader(http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build(), dir, freeBytes = { StatFs(it.apply { mkdirs() }.path).availableBytes })
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("spillway_models", Context.MODE_PRIVATE)
    private val failures = MutableStateFlow<Map<String, String>>(emptyMap())
    private val loadErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    private val refresh = MutableStateFlow(0)

    // ------------------------------------------------------------------ catalog

    fun customSpecs(): List<ModelSpec> = prefs.getString("custom", null)
        ?.let { runCatching { json.decodeFromString(ListSerializer(ModelSpec.serializer()), it) }.getOrNull() } ?: emptyList()

    fun addCustom(role: ModelRole, url: String, sha256: String?): ModelSpec {
        require(url.startsWith("https://")) { "Use an https URL" }
        val spec = ModelCatalog.custom(role, url.trim(), sha256?.trim())
        prefs.edit().putString("custom", json.encodeToString(ListSerializer(ModelSpec.serializer()), customSpecs().filter { it.id != spec.id } + spec)).apply()
        refresh.value++
        return spec
    }

    fun specs(): List<ModelSpec> = ModelCatalog.all + customSpecs()
    fun spec(id: String?): ModelSpec? = id?.let { i -> specs().firstOrNull { it.id == i } }

    fun freeBytes(): Long = StatFs(dir.apply { mkdirs() }.path).availableBytes
    fun totalRamMb(): Long = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem / (1024 * 1024)

    fun unsupportedReason(spec: ModelSpec): String? {
        if (spec.role == ModelRole.DECISION) return null
        if (!BuildConfig.NATIVE_BUILT) return "This build was made without the native inference libraries."
        val abis = Build.SUPPORTED_ABIS.toSet()
        if ("arm64-v8a" !in abis && "x86_64" !in abis) return "Needs a 64-bit ARM or x86-64 device."
        if (spec.estimatedRamMb > 0 && spec.estimatedRamMb * 2 > totalRamMb()) return "Needs about ${spec.estimatedRamMb} MB free RAM; this phone has ${totalRamMb()} MB in total."
        return null
    }

    // ------------------------------------------------------------------ states

    fun states(): Flow<Map<String, ModelState>> {
        val wm = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG)
        return combine(wm, failures, loadErrors, refresh, settings.flow) { infos, fail, loadErr, _, s ->
            val running = infos.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
                .associateBy { it.tags.firstOrNull { t -> t.startsWith("model:") }?.removePrefix("model:") }
            specs().associate { spec ->
                val w = running[spec.id]
                spec.id to when {
                    unsupportedReason(spec) != null -> ModelState.Unsupported(unsupportedReason(spec)!!)
                    w != null -> {
                        val p = w.progress
                        if (p.getBoolean("verifying", false)) ModelState.Verifying
                        else ModelState.Downloading(p.getLong("done", downloader.partialBytes(spec)), p.getLong("total", -1).takeIf { it > 0 })
                    }
                    downloader.installed(spec) != null -> ModelState.Installed(
                        downloader.installed(spec)!!, spec.id == s.activeSpeechModelId || spec.id == s.activeLlmModelId, loadErr[spec.id],
                    )
                    fail[spec.id] != null -> ModelState.Failed(fail[spec.id]!!, downloader.partialBytes(spec))
                    else -> ModelState.NotInstalled(downloader.partialBytes(spec))
                }
            }
        }
    }

    fun download(spec: ModelSpec, allowUnverified: Boolean = false) {
        failures.value = failures.value - spec.id
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .addTag(TAG).addTag("model:${spec.id}")
            .setInputData(workDataOf("id" to spec.id, "unverified" to allowUnverified))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("model:${spec.id}", ExistingWorkPolicy.KEEP, req)
    }

    /** Stops the download; the partial file is kept so a later download resumes. */
    fun cancel(spec: ModelSpec) = WorkManager.getInstance(context).cancelUniqueWork("model:${spec.id}")

    fun delete(spec: ModelSpec) {
        cancel(spec)
        downloader.delete(spec)
        settings.update { s ->
            s.copy(
                activeSpeechModelId = s.activeSpeechModelId.takeIf { it != spec.id },
                activeLlmModelId = s.activeLlmModelId.takeIf { it != spec.id },
            )
        }
        failures.value = failures.value - spec.id
        loadErrors.value = loadErrors.value - spec.id
        refresh.value++
    }

    fun activate(spec: ModelSpec) {
        settings.update { if (spec.role == ModelRole.SPEECH_TO_TEXT) it.copy(activeSpeechModelId = spec.id) else it.copy(activeLlmModelId = spec.id) }
        loadErrors.value = loadErrors.value - spec.id
    }

    internal fun reportFailure(id: String, message: String) { failures.value = failures.value + (id to message) }

    // ------------------------------------------------------------------ on-demand slots

    private fun installedFile(id: String?): Pair<ModelSpec, File>? {
        val spec = spec(id) ?: return null
        downloader.installed(spec) ?: return null
        return spec to downloader.finalFile(spec)
    }

    val speechSlot = object : ModelSlot<SpeechToText> {
        private var loaded: WhisperCppStt? = null
        override suspend fun acquire(): Acquired<SpeechToText> {
            val (spec, file) = installedFile(settings.current.activeSpeechModelId)
                ?: return Acquired.Unavailable("not installed", "Download a speech model in Models")
            unsupportedReason(spec)?.let { return Acquired.Unavailable("unsupported", it) }
            return try {
                WhisperCppStt.load(file, spec.id, spec.displayName).also {
                    it.vocabularyHint = settings.current.vocabularyHint
                    loaded = it
                }.let { Acquired.Ready(it) }
            } catch (e: UnsupportedOperationException) {
                Acquired.Unavailable("unsupported", e.message ?: "native library missing")
            } catch (e: IOException) {
                loadErrors.value = loadErrors.value + (spec.id to (e.message ?: "load failed"))
                Acquired.Unavailable("failed to load", e.message ?: "")
            }
        }
        override suspend fun release() { loaded?.close(); loaded = null }
    }

    /** One copy of the LLM in memory at a time: task splitting and message drafting take turns. */
    private val llmGate = kotlinx.coroutines.sync.Mutex()

    val llmSlot = object : ModelSlot<TaskExtractor> {
        private var loaded: LlamaCppLlm? = null
        override suspend fun acquire(): Acquired<TaskExtractor> {
            llmGate.lock()
            if (!settings.current.useLocalLlm) return Acquired.Unavailable("off", "turned off in Settings")
            val (spec, file) = installedFile(settings.current.activeLlmModelId)
                ?: return Acquired.Unavailable("not installed", "Download Qwen3 in Models for better splitting")
            unsupportedReason(spec)?.let { return Acquired.Unavailable("unsupported", it) }
            return try {
                val llm = LlamaCppLlm.load(file, spec.id, spec.displayName, contextTokens = 4096)
                loaded = llm
                Acquired.Ready(LlmExtractor(llm))
            } catch (e: UnsupportedOperationException) {
                Acquired.Unavailable("unsupported", e.message ?: "native library missing")
            } catch (e: IOException) {
                loadErrors.value = loadErrors.value + (spec.id to (e.message ?: "load failed"))
                Acquired.Unavailable("failed to load", e.message ?: "")
            }
        }
        override suspend fun release() { loaded?.close(); loaded = null; if (llmGate.isLocked) llmGate.unlock() }
    }

    /** The same on-device LLM, used only to prepare message drafts. Never a cloud or paid model. */
    val draftSlot = object : ModelSlot<MessageDrafter> {
        private var loaded: LlamaCppLlm? = null
        override suspend fun acquire(): Acquired<MessageDrafter> {
            llmGate.lock()
            if (!settings.current.useLocalLlm) return Acquired.Unavailable("off", "turned off in Settings")
            val (spec, file) = installedFile(settings.current.activeLlmModelId)
                ?: return Acquired.Unavailable("not installed", "Download Qwen3 in Models")
            unsupportedReason(spec)?.let { return Acquired.Unavailable("unsupported", it) }
            return try {
                val llm = LlamaCppLlm.load(file, spec.id, spec.displayName, contextTokens = 2048)
                loaded = llm
                Acquired.Ready(MessageDrafter(llm))
            } catch (e: UnsupportedOperationException) {
                Acquired.Unavailable("unsupported", e.message ?: "native library missing")
            } catch (e: IOException) {
                Acquired.Unavailable("failed to load", e.message ?: "")
            }
        }
        override suspend fun release() { loaded?.close(); loaded = null; if (llmGate.isLocked) llmGate.unlock() }
    }

    val decisionSlot = object : ModelSlot<DecisionModel> {
        private val model by lazy { LinearDecisionClassifier.bundled() }
        override suspend fun acquire(): Acquired<DecisionModel> =
            if (settings.current.useDecisionModel) Acquired.Ready(model) else Acquired.Unavailable("off", "turned off in Settings")
        override suspend fun release() = Unit // ~0.5 MB, kept
    }

    companion object { const val TAG = "model-download" }
}

class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = SpillwayApp.graph(applicationContext)
        val spec = g.models.spec(inputData.getString("id")) ?: return Result.failure()
        setForeground(foreground(spec.displayName, 0, null))
        var lastPost = 0L
        return try {
            g.models.downloader.download(spec, inputData.getBoolean("unverified", false)) { ev ->
                when (ev) {
                    is DownloadEvent.Progress -> {
                        val now = System.currentTimeMillis()
                        if (now - lastPost > 500) {
                            lastPost = now
                            setProgressAsync(workDataOf("done" to ev.downloaded, "total" to (ev.total ?: -1L)))
                            setForegroundAsync(foreground(spec.displayName, ev.downloaded, ev.total))
                        }
                    }
                    DownloadEvent.Verifying -> setProgressAsync(workDataOf("verifying" to true))
                }
            }
            // First installed model of a role becomes active automatically.
            g.settings.update { s ->
                when {
                    spec.role == ModelRole.SPEECH_TO_TEXT && s.activeSpeechModelId == null -> s.copy(activeSpeechModelId = spec.id)
                    spec.role == ModelRole.TASK_LLM && s.activeLlmModelId == null -> s.copy(activeLlmModelId = spec.id)
                    else -> s
                }
            }
            Result.success()
        } catch (e: DownloadFailure.Network) {
            g.models.reportFailure(spec.id, e.message ?: "Network error")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (e: DownloadFailure) {
            g.models.reportFailure(spec.id, e.message ?: "Download failed")
            Result.failure()
        }
    }

    private fun foreground(title: String, done: Long, total: Long?) = ForegroundInfo(
        title.hashCode(), SpillwayApp.graph(applicationContext).notifier.downloadNotification("Downloading $title", done, total),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )
}
