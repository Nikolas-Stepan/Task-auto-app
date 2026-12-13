import XCTest
@testable import SpillwayCore

final class TaskRepositoryTests: XCTestCase {
    let zone = ZoneId.of("Europe/Bratislava")
    lazy var now = ZonedDateTime.of(LocalDate(2025, 12, 10), LocalTime(9, 0), zone).instant
    var n = 0
    let settings = SettingsStore(InMemoryKeyValueStore())
    lazy var repo = TaskRepository(InMemoryTaskStore(), settings, clock: { [unowned self] in self.now }, zone: { [unowned self] in self.zone },
                                   newId: { [unowned self] in self.n += 1; return "id\(self.n)" })

    func capture(_ id: String = "c1") -> CaptureRecord { CaptureRecord(id: id, transcript: "x", extractor: "RULES", createdAt: now) }
    func draft(_ id: String, _ title: String) -> DraftTask { DraftTask(localId: id, title: title, sourceText: title) }

    func testCompletedSlipsStaySearchableBeyondTheDeskWindow() throws {
        try repo.saveCapture(capture(), [draft("d1", "Water the plants")])
        let first = try XCTUnwrap(try repo.items().first)
        _ = try repo.act(first.occurrence.id, .done)
        now = now.plusSeconds(21 * 86400)
        XCTAssertTrue(try repo.items().isEmpty)
        XCTAssertEqual(try repo.items(includeHistory: true).first?.task.title, "Water the plants")
    }

    func testSavingTwiceDoesNotDuplicateAndSayingItAgainMerges() throws {
        let first = try repo.saveCapture(capture(), [draft("d1", "Call the dentist")])
        XCTAssertEqual(first.created.count, 1)
        XCTAssertEqual(try repo.saveCapture(capture(), [draft("d1", "Call the dentist")]).all.count, 0)
        let again = try repo.saveCapture(capture("c2"), [draft("d2", "Call the dentist")])
        XCTAssertEqual(again.merged.count, 1)
        XCTAssertEqual(try repo.items().count, 1)
    }

    func testDoneThenUndoRestoresAndStaleActionsAreIgnored() throws {
        try repo.saveCapture(capture(), [draft("d1", "Water the plants")])
        let item = try XCTUnwrap(try repo.items().first)
        let done = try XCTUnwrap(try repo.act(item.occurrence.id, .done))
        XCTAssertEqual(done.occurrence.status, .DONE)
        XCTAssertNil(try repo.act(item.occurrence.id, .later, expectedVersion: item.occurrence.version))
        let undo = try XCTUnwrap(done.undo)
        XCTAssertEqual(try XCTUnwrap(try repo.act(item.occurrence.id, .undo(undo))).occurrence.status, .OPEN)
    }

    func testDueReminderIsPlannedOnceAndSettingsSurviveMissingFields() throws {
        try repo.saveCapture(capture(), [draft("d1", "Water the plants")])
        now = try XCTUnwrap(try repo.nextReminderAt()).plusSeconds(60)
        XCTAssertEqual(try repo.processDue().individual.count, 1)
        XCTAssertTrue(try repo.processDue().isEmpty)
        XCTAssertEqual(try JSONDecoder().decode(AppSettings.self, from: Data("{}".utf8)), AppSettings())
        settings.update { $0.haptics = false }
        XCTAssertFalse(settings.current.haptics)
    }

    func testPendingNoticesCoverEverySlipFirstThenFollowUpsInsideWakingHours() throws {
        try repo.saveCapture(capture(), [draft("d1", "Water the plants"), draft("d2", "Call the bank")])
        let items = try repo.upcomingReminders()
        XCTAssertEqual(items.count, 2)
        let shots = PendingPlanner.plan(items, now: now, zone: zone, settings: ReminderSettings(), cap: 5)
        XCTAssertEqual(shots.count, 5)
        XCTAssertEqual(Set(shots.filter { $0.index == 0 }.map(\.item.occurrence.id)).count, 2)
        XCTAssertTrue(shots.allSatisfy { $0.at > now })
        XCTAssertEqual(shots.map(\.at), shots.map(\.at).sorted())
        let night = ZonedDateTime.of(LocalDate(2025, 12, 10), LocalTime(21, 50), zone).instant
        let late = PendingPlanner.plan(items.map { var i = $0; i.occurrence.nextReminderAt = night; i.task.reminder = ReminderPolicy(interval: .ofMinutes(30), preset: .EVERY_30_MIN); return i },
                                       now: now, zone: zone, settings: ReminderSettings())
        XCTAssertEqual(late.count, 2, "follow-ups after 22:00 are not scheduled")
    }
}
