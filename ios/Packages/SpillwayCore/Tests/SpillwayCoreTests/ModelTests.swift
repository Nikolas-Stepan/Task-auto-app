import XCTest
@testable import SpillwayCore

final class ModelTests: XCTestCase {
    func testAndroidJsonWithOmittedDefaultsDecodes() throws {
        // What kotlinx.serialization writes when defaults are left out.
        let json = """
        {"id":"t1","title":"Call Mum","category":{"value":"CALL","provenance":"AI_SUGGESTED"},
         "deadline":{"value":{"date":"2026-12-11","time":"18:30"},"provenance":"USER_STATED","evidence":"Friday at 6:30"},
         "reminder":{"interval":"PT30M","preset":"EVERY_30_MIN"},"createdAt":"2026-12-09T10:00:00Z"}
        """
        let task = try JSONDecoder().decode(SlipTask.self, from: Data(json.utf8))
        XCTAssertEqual(task.urgency.value, .NORMAL)
        XCTAssertTrue(task.reminder.respectQuietHours)
        XCTAssertEqual(task.deadline?.value.time, LocalTime(18, 30))
        XCTAssertEqual(task.reminder.interval, .ofMinutes(30))
        let again = try JSONDecoder().decode(SlipTask.self, from: JSONEncoder().encode(task))
        XCTAssertEqual(again, task)
    }

    func testRedeliveredState() throws {
        var o = Occurrence(id: "o", taskId: "t", sequence: 0)
        XCTAssertFalse(o.isRedelivered)
        o.lastRemindedAt = try Instant.parse("2026-12-09T10:00:00Z")
        XCTAssertTrue(o.isRedelivered)
        o.lastDeferredAt = try Instant.parse("2026-12-09T10:05:00Z")
        XCTAssertFalse(o.isRedelivered)
        XCTAssertEqual(Money(amountMinor: 2505, currency: "EUR").description, "EUR 25.05")
        XCTAssertTrue(AlertStyle.ALARM > .POPUP)
    }
}
