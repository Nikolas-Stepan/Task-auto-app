import SpillwayCore
import XCTest

final class SQLiteStoreTests: XCTestCase {
    private func tempPath() -> String { NSTemporaryDirectory() + UUID().uuidString + ".db" }

    func testSlipsSurviveReopeningAndFailedWritesRollBack() throws {
        let path = tempPath()
        let settings = SettingsStore(InMemoryKeyValueStore())
        do {
            let repo = TaskRepository(SQLiteTaskStore(try RowStore(path: path)), settings)
            let capture = CaptureRecord(id: "c1", transcript: "call the dentist", extractor: "RULES", createdAt: Instant(date: Date()))
            try repo.saveCapture(capture, [DraftTask(localId: "d1", title: "Call the dentist", sourceText: "call the dentist")])
            let item = try XCTUnwrap(try repo.items().first)
            XCTAssertNotNil(try repo.act(item.occurrence.id, .start))
        }
        let rows = try RowStore(path: path)
        let repo = TaskRepository(SQLiteTaskStore(rows), settings)
        XCTAssertEqual(try repo.items().map(\.occurrence.status), [.IN_PROGRESS])
        XCTAssertEqual(try repo.captures().map(\.id), ["c1"])
        XCTAssertFalse(try repo.history("d1").isEmpty)

        struct Boom: Error {}
        XCTAssertThrowsError(try rows.transaction { try rows.put("task", "x", ["a": 1]); throw Boom() })
        XCTAssertNil(try rows.get([String: Int].self, "task", "x"))
    }
}
