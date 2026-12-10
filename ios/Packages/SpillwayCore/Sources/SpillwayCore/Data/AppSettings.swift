// Port of app/data/Settings.kt. Storage is injected (UserDefaults in the App Group on the phone, a dictionary in tests).
import Foundation

public enum ThemeMode: String, Codable, CaseIterable, Sendable { case SYSTEM, LIGHT, DARK }

/// Automations that run by themselves. Each can be switched off in Settings → Automations.
public struct AutomationSettings: Codable, Hashable, With, Sendable {
    public var morningBriefing = true
    public var eveningCarryOver = true
    public var weeklyReview = true
    public var mergeDuplicates = true
    public var groupShopping = true
    public var spotRepeats = true
    public var followUps = true
    /// Hold reminders while a calendar event is on (needs calendar access).
    public var calendarAware = true
    /// Prepare message drafts with the on-device AI (never sent without you; never a paid service).
    public var prepareDrafts = true
    public var dailyBackup = true

    public init() {}
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        morningBriefing = try c.value(.morningBriefing, default: true)
        eveningCarryOver = try c.value(.eveningCarryOver, default: true)
        weeklyReview = try c.value(.weeklyReview, default: true)
        mergeDuplicates = try c.value(.mergeDuplicates, default: true)
        groupShopping = try c.value(.groupShopping, default: true)
        spotRepeats = try c.value(.spotRepeats, default: true)
        followUps = try c.value(.followUps, default: true)
        calendarAware = try c.value(.calendarAware, default: true)
        prepareDrafts = try c.value(.prepareDrafts, default: true)
        dailyBackup = try c.value(.dailyBackup, default: true)
    }
}

public struct AppSettings: Codable, Hashable, With, Sendable {
    public var reminders = ReminderSettings()
    public var policy = AgentPolicy()
    public var providers: [ProviderConfig] = []
    public var defaultProviderId: String?
    /// Providers whose "what leaves the device" notice the user has accepted.
    public var disclosureAccepted: Set<String> = []
    /// Anthropic server-side refusal fallback (same key, same billing).
    public var anthropicRefusalFallback = true
    public var preferences = UserPreferences()
    public var activeSpeechModelId: String?
    public var activeLlmModelId: String?
    /// Use the on-device LLM for extraction (falls back to the basic parser when unavailable).
    public var useLocalLlm = true
    public var useDecisionModel = true
    /// When no Whisper model is installed, dictate with the phone's own on-device recogniser (labelled in the UI).
    public var allowSystemRecognizer = true
    public var speechLanguage: String?
    public var vocabularyHint: String?
    public var theme = ThemeMode.SYSTEM
    public var haptics = true
    /// Relay high-contrast variant: muted text becomes full ink, separators become visible edges.
    public var highContrast = false
    /// Turn off Spillway's own motion even if the system setting allows it.
    public var reduceMotion = false
    public var onboardingDone = false
    public var automation = AutomationSettings()

    public init() {}
    /// Fields added in later versions read as their defaults, so an update never resets the user's settings.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        reminders = try c.value(.reminders, default: ReminderSettings())
        policy = try c.value(.policy, default: AgentPolicy())
        providers = try c.value(.providers, default: [])
        defaultProviderId = try c.decodeIfPresent(String.self, forKey: .defaultProviderId)
        disclosureAccepted = try c.value(.disclosureAccepted, default: [])
        anthropicRefusalFallback = try c.value(.anthropicRefusalFallback, default: true)
        preferences = try c.value(.preferences, default: UserPreferences())
        activeSpeechModelId = try c.decodeIfPresent(String.self, forKey: .activeSpeechModelId)
        activeLlmModelId = try c.decodeIfPresent(String.self, forKey: .activeLlmModelId)
        useLocalLlm = try c.value(.useLocalLlm, default: true)
        useDecisionModel = try c.value(.useDecisionModel, default: true)
        allowSystemRecognizer = try c.value(.allowSystemRecognizer, default: true)
        speechLanguage = try c.decodeIfPresent(String.self, forKey: .speechLanguage)
        vocabularyHint = try c.decodeIfPresent(String.self, forKey: .vocabularyHint)
        theme = try c.value(.theme, default: .SYSTEM)
        haptics = try c.value(.haptics, default: true)
        highContrast = try c.value(.highContrast, default: false)
        reduceMotion = try c.value(.reduceMotion, default: false)
        onboardingDone = try c.value(.onboardingDone, default: false)
        automation = try c.value(.automation, default: AutomationSettings())
    }
}

public protocol KeyValueStore: AnyObject {
    func string(_ key: String) -> String?
    func set(_ key: String, _ value: String?)
}

public final class InMemoryKeyValueStore: KeyValueStore {
    private var values = [String: String]()
    public init() {}
    public func string(_ key: String) -> String? { values[key] }
    public func set(_ key: String, _ value: String?) { values[key] = value }
}

/// Small JSON settings store; reads are synchronous and cheap.
public final class SettingsStore {
    private let kv: KeyValueStore
    private let lock = NSLock()
    private var state: AppSettings
    /// Called after every change (the app republishes it to the screens).
    public var onChange: (AppSettings) -> Void = { _ in }

    public init(_ kv: KeyValueStore) {
        self.kv = kv
        state = kv.string("settings").flatMap { try? JSONDecoder().decode(AppSettings.self, from: Data($0.utf8)) } ?? AppSettings()
    }

    public var current: AppSettings { lock.lock(); defer { lock.unlock() }; return state }

    @discardableResult
    public func update(_ change: (inout AppSettings) -> Void) -> AppSettings {
        lock.lock()
        var next = state
        change(&next)
        state = next
        if let data = try? JSONEncoder().encode(next) { kv.set("settings", String(decoding: data, as: UTF8.self)) }
        lock.unlock()
        onChange(next)
        return next
    }

    /// Reads the settings again (another process, such as a widget, may have changed them).
    public func reload() {
        guard let fresh = kv.string("settings").flatMap({ try? JSONDecoder().decode(AppSettings.self, from: Data($0.utf8)) }) else { return }
        lock.lock(); state = fresh; lock.unlock()
    }

    // Runtime state that is not a user setting.

    /// Normalised titles we already offered to make recurring (offered once).
    public var repeatOffered: Set<String> {
        get { Set(kv.string("repeatOffered").flatMap { try? JSONDecoder().decode([String].self, from: Data($0.utf8)) } ?? []) }
        set { kv.set("repeatOffered", (try? JSONEncoder().encode(newValue.sorted())).map { String(decoding: $0, as: UTF8.self) }) }
    }

    public var lastAudibleAt: Int64 {
        get { kv.string("lastAudibleAt").flatMap(Int64.init) ?? 0 }
        set { kv.set("lastAudibleAt", String(newValue)) }
    }
}
