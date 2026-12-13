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

    /// The app as a person gets it: real storage, notices, widgets and backups (the walk-through below runs with
    /// those switched off). Files the testers' five-slip brain dump, which crashed the app in test round 1.
    func testRealRunFilesFiveSlips() {
        continueAfterFailure = false
        app.launchArguments = ["-AppleLanguages", "(en)"] // the labels below are English
        app.launch()
        XCTAssertTrue(app.staticTexts["Desk"].waitForExistence(timeout: 20))
        tap("Capture")
        tap("Type instead")
        let field = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Transcript' AND (elementType == %d OR elementType == %d)",
                                                                           XCUIElement.ElementType.textView.rawValue, XCUIElement.ElementType.textField.rawValue)).firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText("buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on Friday at 9am, ask Peter for the invoice, text Anna that I will be late")
        tap("Make slips")
        XCTAssertTrue(app.staticTexts["Sort the slips"].waitForExistence(timeout: 20))
        shot("20-real-review")

        // An empty slip added and removed again must not take the app down (iPad tester, round 1).
        tap("Add slip")
        for _ in 0..<10 { app.swipeUp() }
        let removes = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Remove'"))
        XCTAssertTrue(removes.firstMatch.waitForExistence(timeout: 5))
        removes.element(boundBy: removes.count - 1).tap()
        XCTAssertEqual(app.state, .runningForeground, "the app survived adding an empty slip")

        tap("File ")
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if allow.waitForExistence(timeout: 8) { allow.tap() }
        sleep(3)
        shot("21-real-filed")
        XCTAssertEqual(app.state, .runningForeground, "the app is still running after filing")
        XCTAssertTrue(app.staticTexts["Desk"].waitForExistence(timeout: 10))
    }

    /// The app follows the device language: in Slovak the Desk is "Stôl" and Settings are "Nastavenia".
    func testShowsSlovakWhenTheDeviceIsSlovak() {
        app.launchArguments = ["-uitest", "-AppleLanguages", "(sk)"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Stôl"].waitForExistence(timeout: 20))
        shot("30-slovak-desk")
        XCTAssertFalse(app.staticTexts["Desk"].exists)
        app.terminate()
    }

    func testTypeSortFileAndActOnASlip() {
        continueAfterFailure = false
        app.launchArguments = ["-uitest", "-AppleLanguages", "(en)"]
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

        // Done, then Undo, puts the slip back (five testers in round 2 could not undo).
        let done = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Done'"))
        XCTAssertTrue(done.firstMatch.waitForExistence(timeout: 5))
        let before = done.count
        done.firstMatch.tap()
        sleep(2) // a person reads the toast first
        tap("Undo")
        sleep(5)
        shot("05b-undone")
        XCTAssertEqual(done.count, before, "Undo brought the slip back")

        tap("Search")
        let search = app.textFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 8))
        search.tap()
        search.typeText("dentist")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] 'dentist'")).firstMatch.waitForExistence(timeout: 8))
        shot("05c-search")
        tap("Back")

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
        // A switch must flip when tapped (three testers in round 1 saw no change).
        let toggle = app.switches.firstMatch
        for _ in 0..<8 where !(toggle.exists && toggle.isHittable) { app.swipeUp() }
        if toggle.exists {
            let before = toggle.value as? String
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
            sleep(1)
            XCTAssertNotEqual(toggle.value as? String, before, "the first Settings switch changes when tapped")
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        }
        shot("10-settings")
        scrollAndTap("Manage models")
        XCTAssertTrue(app.staticTexts["On-device models"].waitForExistence(timeout: 10))
        shot("11-models")
    }
}
