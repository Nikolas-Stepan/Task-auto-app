import XCTest
@testable import SpillwayCore

/// Port of AutomationsTest.kt (with MergingTest and MessageDrafterTest).
final class AutomationsTests: XCTestCase {
    let zone = ZoneId.of("Europe/Prague")
    var now: Instant { at(9, 0) }
    func at(_ h: Int, _ m: Int) -> Instant { ZonedDateTime.of(LocalDate(2025, 12, 10), LocalTime(h, m), zone).toInstant() }

    func d(_ title: String, _ source: String? = nil, category: SpillwayCore.Category? = nil, purchase: Purchase? = nil) -> DraftTask {
        DraftTask(localId: "d", title: title, sourceText: source ?? title, purchase: purchase.map { Sourced($0, .USER_STATED) })
            .with { $0.category = category.map { Sourced($0, .AI_SUGGESTED) } }
    }
    func task(_ title: String, deadlineTime: LocalTime? = nil, alert: AlertStyle? = nil, checklist: [String] = []) -> SlipTask {
        SlipTask(id: title, title: title, category: Sourced(.OTHER, .DEFAULT),
                 deadline: deadlineTime.map { Sourced(Deadline(date: LocalDate(2025, 12, 10), time: $0), .USER_STATED) },
                 reminder: ReminderPolicy(interval: ReminderPreset.HOURLY.defaultInterval, preset: .HOURLY, alert: alert), createdAt: .epoch,
                 checklist: checklist.map { CheckItem(text: $0) })
    }
    var pipeline: CapturePipeline { CapturePipeline(stt: nil, llmExtractor: nil, decision: nil, engine: ReminderEngine(settings: ReminderSettings())) }

    func testSameTaskSaidDifferentlyMatchesDifferentPeopleDoNot() {
        XCTAssertTrue(TextMatch.sameTask("Call Mum", "call mum about dinner"))
        XCTAssertTrue(TextMatch.sameTask("Pay the electricity bill", "pay electricity bill"))
        XCTAssertFalse(TextMatch.sameTask("Call Mum", "Call Dad"))
        XCTAssertFalse(TextMatch.sameTask("Buy milk", "Buy a new phone charger"))
    }

    func testSpokenCuesSetAlertStyleAndUrgency() {
        let a = SpokenCues.apply(d("Set an alarm to take the pills", "set an alarm to take the pills at 8"))
        XCTAssertEqual(a.alert, .ALARM)
        XCTAssertEqual(a.title, "Take the pills")
        let u = SpokenCues.apply(d("Pay rent", "pay rent, it's urgent"))
        XCTAssertEqual(u.urgency?.value, .HIGH)
        XCTAssertEqual(u.urgency?.provenance, .USER_STATED)
        XCTAssertEqual(SpokenCues.apply(d("Fix the shelf", "fix the shelf, it's not urgent")).urgency?.value, .LOW)
        XCTAssertNil(SpokenCues.apply(d("Call Peter")).alert)
    }

    func testTimedDeadlinesEscalateToPopUpThenAlarmUnlessTheTaskSaysOtherwise() {
        let s = ReminderSettings(), due = at(15, 0)
        let t = task("Dentist", deadlineTime: LocalTime.of(15, 0))
        XCTAssertEqual(s.alertFor(t, dueAt: due, now: due.minusSeconds(5 * 3600)), .STANDARD)
        XCTAssertEqual(s.alertFor(t, dueAt: due, now: due.minusSeconds(2 * 3600)), .POPUP)
        XCTAssertEqual(s.alertFor(t, dueAt: due, now: due.minusSeconds(30 * 60)), .ALARM)
        XCTAssertEqual(s.alertFor(t, dueAt: due, now: due.plusSeconds(600)), .POPUP)
        XCTAssertEqual(s.alertFor(task("Dentist", deadlineTime: LocalTime.of(15, 0), alert: .STANDARD), dueAt: due, now: due.minusSeconds(60)), .STANDARD)
        XCTAssertEqual(s.with { $0.escalateNearDeadline = false }.alertFor(t, dueAt: due, now: due.minusSeconds(60)), .STANDARD)
        XCTAssertEqual(s.alertFor(task("Undated"), dueAt: nil, now: now), .STANDARD)
    }

    func testPlainBuyItemsBecomeOneShoppingList() {
        let drafts = [
            d("Buy milk"), d("Call Mum"), d("Buy eggs"),
            d("Buy a gift card for Anna", purchase: Purchase(unitPrice: Money(amountMinor: 5000, currency: "EUR"), recipient: "Anna")),
            d("Get batteries", category: .PURCHASE), d("Pick up the kids", category: .SOCIAL),
        ]
        let out = ShoppingGrouper.group(drafts) { "list" }
        XCTAssertEqual(out.map(\.title), ["Shopping", "Call Mum", "Buy a gift card for Anna", "Pick up the kids"])
        XCTAssertEqual(out.first?.checklist.map(\.text), ["Milk", "Eggs", "Batteries"])
        XCTAssertEqual(out.first?.localId, "list")
        // One item alone is left as it is.
        XCTAssertEqual(ShoppingGrouper.group([d("Buy milk"), d("Call Mum")]) { "x" }.map(\.title), ["Buy milk", "Call Mum"])
    }

    func testThePipelineGroupsShoppingAndAppliesSpokenCuesWithTheBasicParser() async {
        let out = await pipeline.extract("Buy milk. Buy eggs. Buy bread. Call the bank, it's urgent.", ExtractionContext(now: now, zone: zone))
        let tasks = out.extraction.tasks
        XCTAssertEqual(tasks.count, 2, "\(tasks.map(\.title))")
        XCTAssertEqual(tasks.first { !$0.checklist.isEmpty }?.checklist.count, 3)
        XCTAssertEqual(tasks.first { $0.checklist.isEmpty }?.urgency?.value, .HIGH)
        XCTAssertNotNil(tasks.first?.reminder, "every draft gets a default reminder")
    }

    func testOneBuyWithACommaListBecomesAShoppingListAtThatShop() async {
        let text = "buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on Friday at 9am, " +
            "ask Peter for the invoice, text Anna that I will be late"
        let tasks = await pipeline.extract(text, ExtractionContext(now: now, zone: zone)).extraction.tasks
        XCTAssertEqual(tasks.count, 5, "\(tasks.map(\.title))")
        let list = tasks.first { !$0.checklist.isEmpty }
        XCTAssertEqual(list?.title, "Shopping at Lidl")
        XCTAssertEqual(list?.checklist.map(\.text), ["Milk", "Eggs", "Bread"])
        XCTAssertEqual(tasks.first { $0.title.lowercased().contains("rent") }?.alert, .ALARM)
    }

    func testItemsWithoutACommaAndTimesThatLookLikeShopsAreLeftAlone() {
        XCTAssertEqual(ShoppingGrouper.itemsOf(d("Buy salt and vinegar crisps")), ["Salt and vinegar crisps"])
        XCTAssertNil(ShoppingGrouper.merchantOf(d("Buy a present for mum at the weekend")))
        XCTAssertEqual(ShoppingGrouper.merchantOf(d("Buy apples from the market")), "Market")
    }

    func testAWeeklyRhythmIsSpottedAfterThreeTimes() {
        let today = LocalDate(2025, 12, 10)
        let h = [("Water the plants", today.minusDays(14)), ("water plants", today.minusDays(7)), ("Call Mum", today.minusDays(3))]
        let s = RepeatDetector.suggest("Water plants", h, today)
        XCTAssertEqual(s?.frequency, .WEEKLY)
        XCTAssertEqual(s?.label, "every week")
        XCTAssertNil(RepeatDetector.suggest("Water plants", Array(h.prefix(1)), today))
        XCTAssertNil(RepeatDetector.suggest("Water plants", [("water plants", today.minusDays(3)), ("water plants", today.minusDays(11))], today))
    }

    func testAskingSomeoneForSomethingGetsACheckBack() {
        XCTAssertEqual(FollowUps.forCompleted(task("Ask Peter for the invoice"))?.title, "Check if Peter sent the invoice")
        XCTAssertEqual(FollowUps.forCompleted(task("Ask Tom to return my drill"))?.title, "Check if Tom returned my drill")
        XCTAssertEqual(FollowUps.forCompleted(task("Email the landlord about the boiler"))?.title, "Check for the landlord's reply about the boiler")
        XCTAssertNil(FollowUps.forCompleted(task("Call Mum")))
        XCTAssertNil(FollowUps.forCompleted(task("Ask Peter for the invoice").with { $0.followUpOf = "x" }))
    }

    func testDigestsSummariseWithoutNoise() {
        let items = [
            DigestItem("Dentist", at(15, 0), overdue: false, today: true, pushedBack: 0),
            DigestItem("Tax return", nil, overdue: true, today: false, pushedBack: 7),
            DigestItem("Gym", nil, overdue: false, today: false, pushedBack: 1),
        ]
        let m = Digest.morning(items) { _ in "15:00" }
        XCTAssertEqual(m?.title, "Good morning – 1 today · 1 overdue")
        XCTAssertEqual(m?.body, "First: Dentist at 15:00")
        XCTAssertNil(Digest.morning(Array(items.dropFirst(2))) { _ in "" })
        let w = Digest.weekly(done: 9, added: 12, open: items, stuckAfter: 5)
        XCTAssertEqual(w.title, "This week: 9 done, 12 added")
        XCTAssertTrue(w.body.contains("Tax return"))
        XCTAssertNil(Digest.carryOver([]))
    }

    func testARepeatedTaskUpdatesTheSlipAndANewBuyItemJoinsTheShoppingList() throws {
        let open = [task("Call Mum"), task("Shopping", checklist: ["Milk"])]
        let again = d("Call mum about Christmas", "call mum about Christmas, it's urgent").with { $0.urgency = Sourced(.HIGH, .USER_STATED) }
        let t = try XCTUnwrap(Merging.targetFor(again, open))
        XCTAssertEqual(t.title, "Call Mum")
        let merged = Merging.merge(t, again)
        XCTAssertEqual(merged.urgency.value, .HIGH)
        XCTAssertEqual(merged.notes, "Also said: call mum about Christmas, it's urgent")
        let eggs = d("Buy eggs", "buy eggs")
        let list = try XCTUnwrap(Merging.targetFor(eggs, open))
        XCTAssertEqual(list.title, "Shopping")
        XCTAssertEqual(Merging.merge(list, eggs).checklist.map(\.text), ["Milk", "Eggs"])
        XCTAssertNil(Merging.targetFor(d("Call Dad", "call dad"), open))
    }

    func testOnlyMessagesToSomeoneGetADraftAndOnlyFromTheLocalModel() async throws {
        XCTAssertEqual(MessageDrafter.targetOf(task("Email the landlord about the boiler"))?.channel, .EMAIL)
        XCTAssertEqual(MessageDrafter.targetOf(task("Text Anna about Saturday"))?.recipient, "Anna")
        XCTAssertNil(MessageDrafter.targetOf(task("Pay rent")))
        let draft = try await MessageDrafter(FakeLlm("\"Hi Anna, are we still on for Saturday?\"<|im_end|>")).draft(task("Text Anna about Saturday"))
        XCTAssertEqual(draft?.body, "Hi Anna, are we still on for Saturday?")
        XCTAssertEqual(draft?.engine, "Fake LLM")
    }
}
