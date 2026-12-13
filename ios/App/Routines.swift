import RelayDesign
import CommonCrypto
import CryptoKit
import EventKit
import Foundation
import Security
import SpillwayCore
import UserNotifications

/// Small secrets (provider keys, the backup recovery code) in the Keychain – never in settings or backups.
enum SecretStore {
    private static func query(_ ref: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "app.spillway", kSecAttrAccount as String: ref]
    }

    static func get(_ ref: String) -> String? {
        var q = query(ref); q[kSecReturnData as String] = true; q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult
    static func put(_ ref: String, _ value: String?) -> Bool {
        let base = query(ref) as CFDictionary
        guard let value else {
            let status = SecItemDelete(base)
            return status == errSecSuccess || status == errSecItemNotFound
        }
        let updates = [kSecValueData as String: Data(value.utf8)]
        // A failed update must never erase the old credential.
        let status = SecItemUpdate(base, updates as CFDictionary)
        if status != errSecItemNotFound { return status == errSecSuccess }
        return insert(ref, value)
    }

    static func insert(_ ref: String, _ value: String) -> Bool {
        var q = query(ref)
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }
}

/// "Am I in a meeting right now?" from the iPhone's calendars. Read-only; nothing leaves the phone.
final class CalendarBusy {
    private let store = EKEventStore()

    var allowed: Bool { EKEventStore.authorizationStatus(for: .event) == .fullAccess }

    func request() async -> Bool { (try? await store.requestFullAccessToEvents()) ?? false }

    /// End of the busy, timed event happening at `now`, or nil. All-day, "free" and cancelled events don't count.
    func busyUntil(_ now: Instant) -> Instant? {
        guard allowed else { return nil }
        let t = now.date
        let events = store.events(matching: store.predicateForEvents(withStart: t.addingTimeInterval(-1), end: t.addingTimeInterval(1), calendars: nil))
        return events.filter { !$0.isAllDay && $0.availability != .free && $0.status != .canceled && $0.startDate <= t && $0.endDate > t }
            .map(\.endDate).max().map { Instant(date: $0) }
    }
}

/// The scheduled summaries and the evening carry-over.
///
/// shortcut: iOS runs no code at the scheduled minute, so each summary's text is written when the app last ran
/// (open, or a background refresh) and can be a few hours old; upgrade to a notification service extension if
/// that ever matters. The carry-over needs code, so it runs when the app is opened or refreshed that evening.
@MainActor
final class Routines {
    enum Kind: String, CaseIterable { case BRIEFING, CARRY_OVER, WEEKLY }

    private let model: AppModel
    private let defaults = UserDefaults.standard
    private var planned = [String: String]()

    init(_ model: AppModel) { self.model = model }

    private func enabled(_ kind: Kind) -> Bool {
        let a = model.settings.automation
        switch kind {
        case .BRIEFING: return a.morningBriefing
        case .CARRY_OVER: return a.eveningCarryOver
        case .WEEKLY: return a.weeklyReview
        }
    }

    private func on(_ kind: Kind, _ date: LocalDate) -> Instant {
        let w = model.settings.reminders.wakingHours, zone = model.zone
        let end = ZonedDateTime.of(date, w.end, zone).instant
        switch kind {
        case .BRIEFING: return w.startOn(date, zone)
        case .CARRY_OVER: return end.minus(.ofMinutes(30))
        case .WEEKLY: return max(end.minus(.ofHours(3)), w.startOn(date, zone))
        }
    }

    /// Next time `kind` should run, in the user's waking window.
    func nextAt(_ kind: Kind, _ now: Instant) -> Instant {
        let today = now.atZone(model.zone).date
        if kind == .WEEKLY {
            let sunday = today.plusDays(7 - today.dayOfWeek)
            return on(kind, sunday) > now ? on(kind, sunday) : on(kind, sunday.plusWeeks(1))
        }
        return on(kind, today) > now ? on(kind, today) : on(kind, today.plusDays(1))
    }

    private func digestItems(_ now: Instant) -> [DigestItem] {
        model.items.filter { ($0.occurrence.status == .OPEN || $0.occurrence.status == .IN_PROGRESS) && $0.occurrence.assignee == .USER }.map {
            DigestItem($0.task.title, $0.dueAt, overdue: $0.dueAt.map { $0 < now } ?? false, today: $0.view == .TODAY,
                       pushedBack: $0.occurrence.snoozeCount + $0.occurrence.skipAheadCount)
        }
    }

    /// Called on every tick: runs tonight's carry-over if it is time, and keeps the two summaries scheduled.
    func run() {
        let now = Instant.now(), zone = model.zone, today = now.atZone(zone).date
        if enabled(.CARRY_OVER), now >= on(.CARRY_OVER, today), defaults.string(forKey: "routine.carry") != "\(today)" {
            defaults.set("\(today)", forKey: "routine.carry") // once per day
            if let moved = try? model.tasks.carryOverToTomorrow(), let text = Digest.carryOver(moved) { model.show(text.title) }
        }
        let center = UNUserNotificationCenter.current()
        for kind in [Kind.BRIEFING, .WEEKLY] {
            let id = "routine:" + kind.rawValue
            var text: DigestText?
            if enabled(kind) {
                if kind == .BRIEFING {
                    text = Digest.morning(digestItems(now)) { Format.time($0.atZone(zone).time) }
                } else if let (done, added) = try? model.tasks.weekCounts(since: now.minus(.ofDays(7))) {
                    text = Digest.weekly(done: done, added: added, open: digestItems(now), stuckAfter: model.settings.reminders.stuckAfter)
                }
            }
            let at = nextAt(kind, now)
            let signature = text.map { "\(at.epochMilli)|\($0.title)|\($0.body)|\($0.lines.count)" } ?? ""
            if planned[id] == signature { continue }
            planned[id] = signature
            center.removePendingNotificationRequests(withIdentifiers: [id])
            guard let text else { continue }
            let content = UNMutableNotificationContent()
            content.title = tr(text.title)
            content.body = text.lines.isEmpty ? tr(text.body) : text.lines.prefix(6).map { $0.contains(" · ") ? tr($0) : $0 }.joined(separator: "\n")
            content.threadIdentifier = "summaries"
            if kind == .BRIEFING { content.sound = .default }
            let delay = max(1, Double(at.epochMilli - now.epochMilli) / 1000)
            center.add(UNNotificationRequest(identifier: id, content: content, trigger: UNTimeIntervalNotificationTrigger(timeInterval: delay, repeats: false)))
        }
    }
}

/// Encrypted local backups. The file is AES-256-GCM with a key derived (PBKDF2, 210k rounds) from a recovery
/// code that lives only in the Keychain and on whatever paper the user writes it on. Nothing is uploaded: files go
/// to the app's Documents folder ("On My iPhone › Spillway" in Files). The newest seven are kept.
enum Backups {
    static let keep = 7
    private static let codeRef = "backup.recovery-code", magic = Data("SPWI1".utf8), rounds: UInt32 = 210_000
    private static let alphabet = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") // no 0/O/1/I

    struct Failure: Error, CustomStringConvertible { let description: String }

    static func normalise(_ code: String) -> String { String(code.uppercased().filter { alphabet.contains($0) }) }

    /// The recovery code, created on first use. Shown in Settings so the user can write it down.
    static func recoveryCode() throws -> String {
        if let code = SecretStore.get(codeRef) { return code }
        var rng = SystemRandomNumberGenerator()
        let raw = (0..<20).map { _ in alphabet.randomElement(using: &rng)! }
        let code = stride(from: 0, to: 20, by: 4).map { String(raw[$0..<$0 + 4]) }.joined(separator: "-")
        // If Keychain is locked, do not rotate the key or write a backup nobody can restore.
        if SecretStore.insert(codeRef, code) { return code }
        if let existing = SecretStore.get(codeRef) { return existing }
        throw Failure(description: "Unlock this iPhone to access the recovery code.")
    }

    static var folder: URL {
        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Spillway Backups")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    static func files() -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "spwb" }.sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    private static func key(_ code: String, _ salt: Data) throws -> SymmetricKey {
        var out = [UInt8](repeating: 0, count: 32)
        let pass = Array(normalise(code).utf8), saltBytes = [UInt8](salt)
        let status = pass.withUnsafeBufferPointer { p in
            p.withMemoryRebound(to: Int8.self) { chars in
                CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), chars.baseAddress, pass.count, saltBytes, saltBytes.count,
                                     CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), rounds, &out, out.count)
            }
        }
        guard Int(status) == kCCSuccess else { throw Failure(description: "Couldn't prepare the backup key.") }
        return SymmetricKey(data: Data(out))
    }

    static func encrypt(_ plain: Data, _ code: String) throws -> Data {
        var salt = Data(count: 16)
        let status = salt.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, 16, $0.baseAddress!) }
        guard status == errSecSuccess else { throw Failure(description: "Couldn't encrypt the backup.") }
        guard let sealed = try AES.GCM.seal(plain, using: key(code, salt)).combined else { throw Failure(description: "Couldn't encrypt the backup.") }
        return magic + salt + sealed
    }

    static func decrypt(_ file: Data, _ code: String) throws -> Data {
        guard file.count > magic.count + 16, file.prefix(magic.count) == magic else { throw Failure(description: "That isn't a Spillway backup made on an iPhone.") }
        let salt = file.dropFirst(magic.count).prefix(16), body = file.dropFirst(magic.count + 16)
        do { return try AES.GCM.open(AES.GCM.SealedBox(combined: body), using: key(code, Data(salt))) }
        catch { throw Failure(description: "The recovery code doesn't open this backup.") }
    }

    /// Writes one backup and prunes old ones. Returns the file.
    @discardableResult
    static func backupNow(_ tasks: TaskRepository, zone: ZoneId) throws -> URL {
        let bytes = try encrypt(try JSONEncoder().encode(try tasks.exportRows()), recoveryCode())
        // Same-day re-runs replace the earlier file.
        let url = folder.appendingPathComponent("spillway-backup-\(Instant.now().atZone(zone).date).spwb")
        try bytes.write(to: url, options: .atomic)
        for old in files().dropFirst(keep) { try? FileManager.default.removeItem(at: old) }
        UserDefaults.standard.set(Date(), forKey: "backup.last")
        return url
    }

    static var lastBackupAt: Date? { UserDefaults.standard.object(forKey: "backup.last") as? Date }

    /// Restores `file` on top of what is here (same ids are replaced, nothing is deleted). Returns the task count.
    static func restore(_ file: URL, code: String, into tasks: TaskRepository) throws -> Int {
        let rows = try JSONDecoder().decode(BackupRows.self, from: decrypt(try Data(contentsOf: file), code))
        return try tasks.importRows(rows)
    }
}
