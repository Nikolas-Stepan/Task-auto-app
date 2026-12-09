import XCTest
@testable import SpillwayCore

/// Port of RuleBasedExtractorTest.kt.
final class RuleBasedExtractorTests: XCTestCase {
    let zone = ZoneId.of("Europe/Bratislava")
    // Wednesday 10 Dec 2025, 09:30
    var ctx: ExtractionContext { ExtractionContext(now: ZonedDateTime.of(LocalDate(2025, 12, 10), LocalTime(9, 30), zone).toInstant(), zone: zone) }
    let today = LocalDate(2025, 12, 10)
    let example = "Order coffee, call Mum today, lock the door tonight, plan a date this weekend, and buy two €20 " +
        "Christmas gift cards—one for a Spanish retailer and one for a large bookstore in Slovakia."

    func tasks(_ text: String) async -> [DraftTask] { await RuleBasedExtractor().extract(text, ctx).tasks }

    func testSplitsTheBrainDumpIntoFiveTasks() async {
        let t = await tasks(example)
        XCTAssertEqual(t.map(\.title), ["Order coffee", "Call Mum", "Lock the door", "Plan a date", "Buy two €20 Christmas gift cards"])
    }

    func testDoesNotInventDeadlines() async throws {
        let t = await tasks(example)
        guard t.count == 5 else { return XCTFail("got \(t.map(\.title))") }
        XCTAssertNil(t[0].deadline, "Order coffee has no stated deadline")
        XCTAssertTrue(t[0].recurrenceUnspecified)
        XCTAssertEqual(t[1].deadline?.value.date, today)
        XCTAssertEqual(t[1].deadline?.provenance, .USER_STATED)
        XCTAssertEqual(t[1].deadline?.evidence, "today")
        XCTAssertEqual(t[2].deadline?.value.notBefore, LocalTime.of(18, 0))
        XCTAssertNil(t[2].deadline?.value.time, "tonight is a part of day, not an invented time")
        XCTAssertEqual(t[3].deadline?.value.date, LocalDate(2025, 12, 13))
        XCTAssertEqual(t[3].deadline?.value.endDate, LocalDate(2025, 12, 14))
        XCTAssertTrue(t[3].recurrenceUnspecified, "plan a date: recurrence unspecified")
        XCTAssertNil(t[4].deadline, "'Christmas gift cards' is not a deadline")
    }

    func testGiftCardsKeepAmountAndAskForTheMerchant() async throws {
        let all = await tasks(example)
        let gift = try XCTUnwrap(all.last)
        let p = try XCTUnwrap(gift.purchase).value
        XCTAssertEqual(p.quantity, 2)
        XCTAssertEqual(p.unitPrice, Money(amountMinor: 2000, currency: "EUR"))
        XCTAssertNil(p.merchant)
        XCTAssertTrue(gift.clarifications.contains { $0.field == "merchant" && $0.question.contains("Spanish retailer") })
        XCTAssertTrue(gift.clarifications.contains { $0.field == "recipient" })
        XCTAssertTrue(gift.notes?.contains("Spanish retailer") ?? false)
    }

    func testPeopleAreExtractedFromTheTranscriptOnly() async {
        let t = await tasks(example)
        guard t.count == 5 else { return XCTFail("got \(t.map(\.title))") }
        XCTAssertEqual(t[1].people.map(\.value), ["Mum"])
        XCTAssertTrue(t[0].people.isEmpty)
    }

    func testEveryFridayIsWeeklyRecurrence() async throws {
        let all = await tasks("Plan a date every Friday")
        XCTAssertEqual(all.count, 1)
        let t = try XCTUnwrap(all.first), r = try XCTUnwrap(t.recurrence).value
        XCTAssertEqual(r.frequency, .WEEKLY)
        XCTAssertEqual(r.byDays, [5])
        XCTAssertEqual(t.title, "Plan a date")
        XCTAssertFalse(t.recurrenceUnspecified)
    }

    func testNextFridayAsksForClarification() async {
        let t = await tasks("Email the landlord next Friday")
        XCTAssertEqual(t.count, 1)
        XCTAssertTrue(t.first?.clarifications.contains { $0.field == "deadline" } ?? false)
    }

    func testTimesAndRelativeDates() async {
        let r = await tasks("Call the dentist tomorrow at 3pm. Water the plants every Monday and Thursday at 7:30")
        guard r.count == 2 else { return XCTFail("got \(r.map(\.title))") }
        XCTAssertEqual(r[0].deadline?.value.date, LocalDate(2025, 12, 11))
        XCTAssertEqual(r[0].deadline?.value.time, LocalTime.of(15, 0))
        XCTAssertEqual(r[0].title, "Call the dentist")
        XCTAssertEqual(r[1].recurrence?.value.byDays, [1, 4])
        XCTAssertEqual(r[1].recurrence?.value.time, LocalTime.of(7, 30))
        XCTAssertNil(r[1].deadline)
    }

    func testFillerWordsAreRemoved() async {
        let r = await tasks("I need to pay rent by Friday and also remember to text Anna Novak")
        XCTAssertEqual(r.map(\.title), ["Pay rent", "Text Anna Novak"])
        XCTAssertEqual(r.last?.people.map(\.value), ["Anna Novak"])
        XCTAssertEqual(r.first?.deadline?.value.date, LocalDate(2025, 12, 12))
    }
}
