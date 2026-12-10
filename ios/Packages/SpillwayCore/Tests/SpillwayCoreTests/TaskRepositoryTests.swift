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
}
