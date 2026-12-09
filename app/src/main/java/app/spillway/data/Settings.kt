package app.spillway.data

import android.content.Context
import app.spillway.core.agent.AgentPolicy
import app.spillway.core.agent.ProviderConfig
import app.spillway.core.agent.tools.UserPreferences
import app.spillway.core.reminder.ReminderSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Automations that run by themselves. Each can be switched off in Settings → Automations. */
@Serializable
data class AutomationSettings(
    val morningBriefing: Boolean = true,
    val eveningCarryOver: Boolean = true,
    val weeklyReview: Boolean = true,
    val mergeDuplicates: Boolean = true,
    val groupShopping: Boolean = true,
    val spotRepeats: Boolean = true,
    val followUps: Boolean = true,
    /** Hold reminders while a calendar event is on (needs calendar access). */
    val calendarAware: Boolean = true,
    /** Prepare message drafts with the on-device AI (never sent without you; never a paid service). */
    val prepareDrafts: Boolean = true,
    val dailyBackup: Boolean = true,
)

@Serializable
data class AppSettings(
    val reminders: ReminderSettings = ReminderSettings(),
    val policy: AgentPolicy = AgentPolicy(),
    val providers: List<ProviderConfig> = emptyList(),
    val defaultProviderId: String? = null,
    /** Providers whose "what leaves the device" notice the user has accepted. */
    val disclosureAccepted: Set<String> = emptySet(),
    /** Anthropic server-side refusal fallback (same key, same billing). */
    val anthropicRefusalFallback: Boolean = true,
    val preferences: UserPreferences = UserPreferences(),
    val activeSpeechModelId: String? = null,
    val activeLlmModelId: String? = null,
    /** Use the on-device LLM for extraction (falls back to the basic parser when unavailable). */
    val useLocalLlm: Boolean = true,
    val useDecisionModel: Boolean = true,
    /** When no Whisper model is installed, dictate with Android's on-device recogniser (labelled in the UI). */
    val allowSystemRecognizer: Boolean = true,
    val speechLanguage: String? = null,
    val vocabularyHint: String? = null,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val haptics: Boolean = true,
    /** Relay high-contrast variant: muted text becomes full ink, separators become visible edges. */
    val highContrast: Boolean = false,
    /** Turn off Spillway's own motion even if the system animator scale is on. */
    val reduceMotion: Boolean = false,
    val smsSendingEnabled: Boolean = false,
    val onboardingDone: Boolean = false,
    val automation: AutomationSettings = AutomationSettings(),
)

/** Small JSON settings store; reads are synchronous and cheap, writes are atomic (commit). */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("spillway_settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val state = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = state.asStateFlow()
    val current: AppSettings get() = state.value

    private fun load(): AppSettings = prefs.getString("settings", null)
        ?.let { runCatching { json.decodeFromString(AppSettings.serializer(), it) }.getOrNull() } ?: AppSettings()

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings): AppSettings {
        val next = transform(state.value)
        prefs.edit().putString("settings", json.encodeToString(AppSettings.serializer(), next)).commit()
        state.value = next
        return next
    }

    // Runtime state that is not a user setting.
    /** Normalised titles we already offered to make recurring (offered once). */
    var repeatOffered: Set<String>
        get() = prefs.getStringSet("repeatOffered", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("repeatOffered", v).apply() }

    var lastAudibleAt: Long
        get() = prefs.getLong("lastAudibleAt", 0)
        set(v) { prefs.edit().putLong("lastAudibleAt", v).apply() }
}
