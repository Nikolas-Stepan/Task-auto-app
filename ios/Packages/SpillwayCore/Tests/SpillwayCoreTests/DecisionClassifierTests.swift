import XCTest
@testable import SpillwayCore

/// Port of DecisionClassifierTest.kt: held-out phrasings that do not appear in the templated training data.
final class DecisionClassifierTests: XCTestCase {
    func input(_ title: String, _ days: Int? = nil, time: Bool = false, recurring: Bool = false, people: Bool = false, amount: Bool = false, q: Int = 0) -> DecisionInput {
        DecisionInput(title: title, sourceText: title, deadlineDaysAway: days, hasTime: time, isRecurring: recurring, hasAmount: amount, hasPeople: people, openQuestions: q)
    }

    func testHashMatchesTheJvm() {
        // "bias".hashCode-independent: FNV-1a("bias") = 0x7e6f6d25 on any platform.
        var h: UInt32 = 0x811c9dc5
        for b in "bias".utf8 { h = (h ^ UInt32(b)) &* 0x01000193 }
        XCTAssertEqual(DecisionFeatures.hash("bias"), Int(h & 0x7fffffff) % 4096)
        XCTAssertEqual(DecisionFeatures.tokens(input("Call Mum", 0)).prefix(4).map { $0 }, ["w:call", "w:mum", "w:call", "w:mum"])
    }

    func testHeldOutCategoryAccuracy() throws {
        let model = try LinearDecisionClassifier.bundled()
        let heldOut: [(DecisionInput, SpillwayCore.Category)] = [
            (input("Ring Aunt Maria", 0, people: true), .CALL), (input("Phone the council about parking"), .CALL), (input("Call the electrician", 1), .CALL),
            (input("Text Lukas the address", people: true), .MESSAGE), (input("Email the teacher", 2, people: true), .MESSAGE),
            (input("Reply to the WhatsApp from Zuzana", people: true), .MESSAGE), (input("Pick up the dry cleaning", 1), .ERRAND),
            (input("Return the parcel to the post office"), .ERRAND), (input("Buy coffee beans", amount: true), .PURCHASE), (input("Order a birthday cake"), .PURCHASE),
            (input("Buy train tickets to Prague", 3), .PURCHASE), (input("Take the recycling out", 0), .HOME), (input("Clean the fridge"), .HOME),
            (input("Water the balcony plants", recurring: true), .HOME), (input("Plan the anniversary dinner", 5), .PLANNING),
            (input("Organise a trip to Budapest"), .PLANNING), (input("Meet Petra for lunch", 2, people: true), .SOCIAL),
            (input("Prepare slides for the client meeting", 1), .WORK), (input("Review the contract draft"), .WORK), (input("Book a physio appointment"), .HEALTH),
            (input("Go swimming", recurring: true), .HEALTH), (input("Pay the water bill", 3), .FINANCE), (input("Transfer rent to the landlord", 2), .FINANCE),
            (input("Lock the front door", 0), .HOME),
        ]
        let misses = heldOut.filter { model.decide($0.0).category.value != $0.1 }.map { "\($0.0.title): got \(model.decide($0.0).category.value)" }
        XCTAssertGreaterThanOrEqual(Double(heldOut.count - misses.count) / Double(heldOut.count), 0.75, "misses: \(misses)")
    }

    func testReminderPresetFollowsProductRules() throws {
        let model = try LinearDecisionClassifier.bundled()
        XCTAssertEqual(model.decide(input("Call Mum", 0, people: true)).reminderPreset.value, .EVERY_30_MIN)
        let far = model.decide(input("Renew the car insurance", 20)).reminderPreset.value
        XCTAssertTrue(far == .EVERY_3_DAYS || far == .DAILY, "got \(far)")
    }

    func testOpenQuestionsForceClarificationAndRecurrenceIsOnlyAHint() throws {
        let model = try LinearDecisionClassifier.bundled()
        XCTAssertTrue(model.decide(input("Buy a gift card", amount: true, q: 1)).needsClarification.value)
        XCTAssertEqual(model.decide(input("Water the plants")).recurrenceHint.value, .OFTEN_RECURRING)
    }

    func testClassifierIsNotAnLlm() throws {
        let model = try LinearDecisionClassifier.bundled()
        XCTAssertEqual(model.info.kind, .DECISION_CLASSIFIER)
        XCTAssertTrue(model.disclosure.contains("Fallback for the Laya"))
    }
}
