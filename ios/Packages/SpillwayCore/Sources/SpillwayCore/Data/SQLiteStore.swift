// On-device storage. Core objects are stored as JSON (this module owns their shape) next to the few columns we
// query on – the same idea as the Android Room schema, in one generic table.
#if canImport(SQLite3)
import Foundation
import SQLite3

public struct StoreError: Error, CustomStringConvertible {
    public let description: String
}

/// One SQLite file of JSON rows: (kind, id) → json, with k1/k2/n as queryable columns.
/// Safe to share between threads and with the widget process (WAL + busy timeout).
public final class RowStore {
    private var db: OpaquePointer?
    private let lock = NSRecursiveLock()
    private var depth = 0
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    public init(path: String) throws {
        guard sqlite3_open_v2(path, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK else { throw failure() }
        sqlite3_busy_timeout(db, 3000)
        try exec("PRAGMA journal_mode=WAL")
        try exec("CREATE TABLE IF NOT EXISTS rows(kind TEXT NOT NULL, id TEXT NOT NULL, k1 TEXT, k2 TEXT, n INTEGER, json TEXT NOT NULL, PRIMARY KEY(kind, id)) WITHOUT ROWID")
        try exec("CREATE INDEX IF NOT EXISTS rows_k1 ON rows(kind, k1)")
        try exec("CREATE INDEX IF NOT EXISTS rows_k2 ON rows(kind, k2)")
    }

    deinit { sqlite3_close(db) }

    private func failure() -> StoreError { StoreError(description: db.map { String(cString: sqlite3_errmsg($0)) } ?? "could not open the database") }

    private func exec(_ sql: String) throws {
        guard sqlite3_exec(db, sql, nil, nil, nil) == SQLITE_OK else { throw failure() }
    }

    /// All writes in `body` land together or not at all. Nested calls join the outer transaction.
    public func transaction<T>(_ body: () throws -> T) throws -> T {
        lock.lock(); defer { lock.unlock() }
        if depth > 0 { return try body() }
        try exec("BEGIN IMMEDIATE")
        depth = 1; defer { depth = 0 }
        do {
            let result = try body()
            try exec("COMMIT")
            return result
        } catch {
            try? exec("ROLLBACK")
            throw error
        }
    }

    private func run<T>(_ sql: String, _ args: [Any?], _ row: (OpaquePointer) throws -> T) throws -> [T] {
        lock.lock(); defer { lock.unlock() }
        var st: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &st, nil) == SQLITE_OK, let st else { throw failure() }
        defer { sqlite3_finalize(st) }
        for (i, arg) in args.enumerated() {
            let at = Int32(i + 1)
            switch arg {
            case let s as String: sqlite3_bind_text(st, at, s, -1, Self.transient)
            case let n as Int64: sqlite3_bind_int64(st, at, n)
            default: sqlite3_bind_null(st, at)
            }
        }
        var out = [T]()
        while true {
            let code = sqlite3_step(st)
            if code == SQLITE_ROW { out.append(try row(st)) } else if code == SQLITE_DONE { return out } else { throw failure() }
        }
    }

    public func put<T: Encodable>(_ kind: String, _ id: String, k1: String? = nil, k2: String? = nil, n: Int64? = nil, _ value: T) throws {
        let json = String(decoding: try JSONEncoder().encode(value), as: UTF8.self)
        _ = try run("INSERT OR REPLACE INTO rows(kind, id, k1, k2, n, json) VALUES(?,?,?,?,?,?)", [kind, id, k1, k2, n, json]) { _ in () }
    }

    public func delete(_ kind: String, _ id: String) throws {
        _ = try run("DELETE FROM rows WHERE kind = ? AND id = ?", [kind, id]) { _ in () }
    }

    /// `filter` is SQL over k1/k2/n/id with `?` placeholders, e.g. "k1 = ? ORDER BY n DESC".
    public func query<T: Decodable>(_ type: T.Type = T.self, _ kind: String, _ filter: String = "1", _ args: [Any?] = []) throws -> [T] {
        try run("SELECT json FROM rows WHERE kind = ? AND \(filter)", [kind] + args) { st in
            try JSONDecoder().decode(T.self, from: Data(String(cString: sqlite3_column_text(st, 0)).utf8))
        }
    }

    public func get<T: Decodable>(_ type: T.Type = T.self, _ kind: String, _ id: String) throws -> T? {
        try query(type, kind, "id = ?", [id]).first
    }
}

public final class SQLiteTaskStore: TaskStore {
    public let rows: RowStore
    public init(_ rows: RowStore) { self.rows = rows }

    private static let active = "k2 IN ('OPEN','IN_PROGRESS','AI_WORKING')"

    public func transaction<T>(_ body: () throws -> T) throws -> T { try rows.transaction(body) }
    public func upsertTask(_ t: SlipTask) throws { try rows.put("task", t.id, k1: t.captureId, n: t.createdAt.epochMilli, t) }
    public func upsertOccurrence(_ o: Occurrence) throws {
        try rows.put("occ", o.id, k1: o.taskId, k2: o.status.rawValue, n: o.completedAt?.epochMilli, o)
    }
    public func deleteOccurrence(_ id: String) throws { try rows.delete("occ", id) }
    public func insertEvents(_ e: [TaskEvent]) throws {
        try rows.transaction { for x in e { try rows.put("event", x.id, k1: x.taskId, k2: x.type.rawValue, n: x.at.epochMilli, x) } }
    }
    public func upsertCapture(_ c: CaptureRecord) throws { try rows.put("capture", c.id, n: c.createdAt.epochMilli, c) }
    public func task(_ id: String) throws -> SlipTask? { try rows.get(SlipTask.self, "task", id) }
    public func allTasks() throws -> [SlipTask] { try rows.query(SlipTask.self, "task") }
    public func occurrence(_ id: String) throws -> Occurrence? { try rows.get(Occurrence.self, "occ", id) }
    public func occurrencesFor(_ taskId: String) throws -> [Occurrence] { try rows.query(Occurrence.self, "occ", "k1 = ?", [taskId]) }
    public func activeOccurrences() throws -> [Occurrence] { try rows.query(Occurrence.self, "occ", Self.active) }
    public func occurrences(completedSince: Instant?) throws -> [Occurrence] {
        guard let since = completedSince else { return try rows.query(Occurrence.self, "occ") }
        return try rows.query(Occurrence.self, "occ", "(\(Self.active) OR n >= ?)", [since.epochMilli])
    }
    public func events(taskId: String?) throws -> [TaskEvent] {
        guard let taskId else { return try rows.query(TaskEvent.self, "event", "1 ORDER BY n DESC") }
        return try rows.query(TaskEvent.self, "event", "k1 = ? ORDER BY n DESC", [taskId])
    }
    public func capture(_ id: String) throws -> CaptureRecord? { try rows.get(CaptureRecord.self, "capture", id) }
    public func captures() throws -> [CaptureRecord] { try rows.query(CaptureRecord.self, "capture", "1 ORDER BY n DESC") }
}

/// Settings in the App Group's defaults, so the widget and share extension read the same values.
public final class UserDefaultsStore: KeyValueStore {
    private let defaults: UserDefaults
    public init(suite: String?) { defaults = suite.flatMap { UserDefaults(suiteName: $0) } ?? .standard }
    public func string(_ key: String) -> String? { defaults.string(forKey: key) }
    public func set(_ key: String, _ value: String?) { defaults.set(value, forKey: key) }
}
#endif
