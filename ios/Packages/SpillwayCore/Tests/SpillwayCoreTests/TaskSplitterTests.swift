import XCTest
@testable import SpillwayCore

/// Port of TaskSplitterTest.kt: long spoken lists must become one task per item, with or without punctuation.
final class TaskSplitterTests: XCTestCase {
    func assertSplit(_ transcript: String, _ expectedStarts: String..., line: UInt = #line) {
        let got = TaskSplitter.split(transcript)
        XCTAssertEqual(got.count, expectedStarts.count, "got: \(got)", line: line)
        for (e, g) in zip(expectedStarts, got) {
            XCTAssertTrue(g.lowercased().hasPrefix(e.lowercased()), "expected '\(e)…' but got '\(g)' in \(got)", line: line)
        }
    }

    func testItemsFromAPunctuatedWhisperTranscript() {
        assertSplit("Okay, so I need to call the dentist. Renew my passport. Pick up the dry cleaning and pay the electricity bill. " +
            "Then email Martin about the invoice. Groceries for the weekend. Oh and book a table for Saturday, and water the plants.",
            "call the dentist", "renew my passport", "pick up the dry cleaning", "pay the electricity bill",
            "email Martin", "groceries for the weekend", "book a table", "water the plants")
    }

    func testItemsWithNoPunctuationAtAll() {
        assertSplit("I need to call the dentist I have to renew my passport also pick up the dry cleaning and pay the electricity bill " +
            "then email Martin about the invoice don't forget to get groceries for the weekend and book a table for Saturday",
            "call the dentist", "renew my passport", "pick up the dry cleaning", "pay the electricity bill",
            "email Martin", "get groceries", "book a table")
    }

    func testNumberedLists() {
        assertSplit("first call the bank second cancel the gym membership third order new contact lenses",
                    "call the bank", "cancel the gym membership", "order new contact lenses")
    }

    func testCuesThatAreNotNewItemsStayPut() {
        assertSplit("buy milk next Friday at 5", "buy milk next Friday at 5")
        assertSplit("buy a second charger for the car", "buy a second charger")
        assertSplit("call the plumber because I need to fix the sink", "call the plumber because")
        assertSplit("buy two gift cards, one for Anna and one for Peter", "buy two gift cards")
        assertSplit("go and pick up the kids", "go and pick up the kids")
    }

    func testJoinedBackPiecesKeepTheOriginalWords() {
        XCTAssertEqual(TaskSplitter.split("buy milk next Friday at 5"), ["buy milk next Friday at 5"])
    }

    func testAmounts() {
        let a = AmountParser.find("buy two €20 gift cards for Anna")
        XCTAssertEqual(a?.quantity, 2)
        XCTAssertEqual(a?.unit, Money(amountMinor: 2000, currency: "EUR"))
        XCTAssertEqual(a?.item, "gift cards")
        XCTAssertEqual(AmountParser.find("pay 12,50 euros to Tom")?.unit.amountMinor, 1250)
        XCTAssertNil(AmountParser.find("call at 5"))
    }
}
