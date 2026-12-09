import XCTest

final class EnvironmentTests: XCTestCase {
    /// The widget and share extension reach the database through this container; nil means signing dropped the entitlement.
    func testAppGroupContainerResolves() {
        XCTAssertNotNil(FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.app.spillway"))
    }
}
