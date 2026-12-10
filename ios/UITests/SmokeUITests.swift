import XCTest

/// Walks the main path a person takes on day one: type a thought, sort it into slips, file, act on a slip, look
/// around. Saves a screenshot of each screen so a run can be checked by eye.
final class SmokeUITests: XCTestCase {
    private let app = XCUIApplication()

    private func shot(_ name: String) {
        guard let dir = ProcessInfo.processInfo.environment["SHOTS_DIR"] else { return }
        try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent(name + ".png"))
    }

    private func tap(_ label: String, file: StaticString = #filePath, line: UInt = #line) {
        let button = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 10), "no button “\(label)”", file: file, line: line)
        button.tap()
    }

    /// Lists are lazy, so a button further down exists only once it has been scrolled to.
    private func scrollAndTap(_ label: String, file: StaticString = #filePath, line: UInt = #line) {
        let button = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
        for _ in 0..<12 where !(button.exists && button.isHittable) { app.swipeUp() }
        XCTAssertTrue(button.exists && button.isHittable, "no button “\(label)” after scrolling", file: file, line: line)
        button.tap()
    }

    func testTypeSortFileAndActOnASlip() {
        continueAfterFailure = false
        app.launchArguments = ["-uitest"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Desk"].waitForExistence(timeout: 20))
        shot("01-desk-empty")

        tap("Capture")
        tap("Type instead")
        let field = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Transcript' AND (elementType == %d OR elementType == %d)",
                                                                           XCUIElement.ElementType.textView.rawValue, XCUIElement.ElementType.textField.rawValue)).firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText("Call the dentist today, buy milk and eggs, and pay the electricity bill by Friday")
        shot("02-capture-typed")

        tap("Make slips")
        XCTAssertTrue(app.staticTexts["Sort the slips"].waitForExistence(timeout: 20))
        shot("03-review")
        tap("Edit")
        shot("04-review-editing")
        tap("Done editing")
        tap("File ")

        XCTAssertTrue(app.staticTexts["Desk"].waitForExistence(timeout: 10))
        shot("05-desk-filed")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] 'dentist'")).firstMatch.waitForExistence(timeout: 5), "the filed slip is on the Desk")

        app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] 'dentist'")).firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Delivery record"].waitForExistence(timeout: 10) || app.staticTexts["DELIVERY RECORD"].waitForExistence(timeout: 2))
        shot("06-slip-detail")
        scrollAndTap("Hand to AI")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Connect a provider'")).firstMatch.waitForExistence(timeout: 10))
        shot("06b-hand-to-ai")
        tap("Connect a provider")
        XCTAssertTrue(app.staticTexts["AI providers"].waitForExistence(timeout: 10))
        shot("06c-providers")
        tap("Back")
        tap("Back")
        tap("Back")

        tap("Done")
        shot("07-desk-after-done")
        tap("Schedule")
        shot("08-schedule")
        tap("Dispatch")
        XCTAssertTrue(app.staticTexts["Nothing forwarded"].waitForExistence(timeout: 10))
        shot("08b-dispatch")
        tap("Archive")
        shot("09-archive")
        tap("Desk")
        tap("Settings")
        XCTAssertTrue(app.staticTexts["Settings"].waitForExistence(timeout: 10))
        shot("10-settings")
        scrollAndTap("Manage models")
        XCTAssertTrue(app.staticTexts["On-device models"].waitForExistence(timeout: 10))
        shot("11-models")
    }
}
