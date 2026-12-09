import XCTest
@testable import SpillwayCore

final class SmokeTests: XCTestCase {
    func testPackageBuildsAndRuns() {
        XCTAssertEqual(SpillwayCore.name, "Spillway")
    }
}
