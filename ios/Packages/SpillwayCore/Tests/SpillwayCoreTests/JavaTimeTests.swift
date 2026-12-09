import XCTest
@testable import SpillwayCore

final class JavaTimeTests: XCTestCase {
    let prague = ZoneId.of("Europe/Prague")

    func testDatesRoundTripAndWeekdays() throws {
        let d = LocalDate(2026, 12, 9)
        XCTAssertEqual(d.description, "2026-12-09")
        XCTAssertEqual(d.dayOfWeek, 3) // Wednesday
        XCTAssertEqual(try LocalDate.parse("2024-02-29").plusYears(1).description, "2025-02-28")
        XCTAssertEqual(LocalDate(2026, 1, 31).plusMonths(1).description, "2026-02-28")
        XCTAssertEqual(LocalDate(2026, 1, 15).plusMonths(-2).description, "2025-11-15")
        XCTAssertEqual(d.nextOrSame(5).description, "2026-12-11")
        XCTAssertEqual(d.next(3).description, "2026-12-16")
        XCTAssertEqual(LocalDate(1970, 1, 1).epochDay, 0)
    }

    func testInstantAndDurationUseJavaText() throws {
        let i = try Instant.parse("2026-01-05T08:00:00Z")
        XCTAssertEqual(i.description, "2026-01-05T08:00:00Z")
        XCTAssertEqual(try Instant.parse("2026-01-05T08:00:00.250Z").description, "2026-01-05T08:00:00.250Z")
        XCTAssertEqual(try Instant.parse("2026-01-05T08:00:00.123456Z").epochMilli - i.epochMilli, 123)
        XCTAssertEqual(Duration.ofDays(3).description, "PT72H")
        XCTAssertEqual(Duration.ofMinutes(90).description, "PT1H30M")
        XCTAssertEqual(try Duration.parse("PT72H"), .ofDays(3))
        XCTAssertEqual(try Duration.parse("P1DT2H"), .ofHours(26))
        XCTAssertEqual(LocalTime(22, 0).plusHours(3), LocalTime(1, 0))
        XCTAssertEqual(try LocalTime.parse("18:05").description, "18:05")
    }

    func testSpringForwardMovesAMissingTimeForward() throws {
        // 29 March 2026: 02:00 → 03:00 in Prague, so 02:30 does not exist.
        let z = ZonedDateTime.of(LocalDate(2026, 3, 29), LocalTime(2, 30), prague)
        XCTAssertEqual(z.time, LocalTime(3, 30))
        XCTAssertEqual(z.instant.description, "2026-03-29T01:30:00Z")
    }

    func testFallBackTakesTheEarlierInstant() throws {
        // 25 October 2026: 03:00 → 02:00, so 02:30 happens twice; the first one is in summer time (+02:00).
        let z = ZonedDateTime.of(LocalDate(2026, 10, 25), LocalTime(2, 30), prague)
        XCTAssertEqual(z.instant.description, "2026-10-25T00:30:00Z")
        XCTAssertEqual(try Instant.parse("2026-07-01T10:00:00Z").atZone(prague).time, LocalTime(12, 0))
    }

    func testWakingHoursAcrossMidnight() throws {
        let w = WakingHours(start: LocalTime(10, 0), end: LocalTime(1, 0))
        XCTAssertTrue(w.contains(LocalTime(0, 30)))
        XCTAssertFalse(w.contains(LocalTime(9, 0)))
        let night = ZonedDateTime.of(LocalDate(2026, 1, 5), LocalTime(23, 0), prague).instant
        XCTAssertEqual(WakingHours().nextAwake(night, prague).atZone(prague).description, "2026-01-06T08:00[Europe/Prague]")
        XCTAssertEqual(WakingHours().nextAwake(night.minus(.ofHours(3)), prague), night.minus(.ofHours(3)))
    }
}
