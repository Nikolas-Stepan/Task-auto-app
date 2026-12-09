import Foundation

// A small java.time look-alike, so the Kotlin logic ports line by line and behaves the same on
// iOS and Linux. Calendar maths is done here by hand (proleptic Gregorian); Foundation is only
// asked for time-zone offsets.

public protocol With {}
extension With {
    /// Kotlin's `copy(...)`: `x.with { $0.field = value }`.
    public func with(_ change: (inout Self) -> Void) -> Self { var c = self; change(&c); return c }
}

private func pad(_ n: Int, _ width: Int = 2) -> String {
    let s = String(n)
    return s.count >= width ? s : String(repeating: "0", count: width - s.count) + s
}

public struct TimeParseError: Error, CustomStringConvertible {
    public let description: String
    init(_ text: String) { description = "Cannot parse time value: \(text)" }
}

// MARK: Duration

public struct Duration: Hashable, Comparable, Codable, CustomStringConvertible, Sendable {
    public let seconds: Int64
    public init(seconds: Int64) { self.seconds = seconds }
    public static let zero = Duration(seconds: 0)
    public static func ofSeconds(_ n: Int64) -> Duration { Duration(seconds: n) }
    public static func ofMinutes(_ n: Int64) -> Duration { Duration(seconds: n * 60) }
    public static func ofHours(_ n: Int64) -> Duration { Duration(seconds: n * 3600) }
    public static func ofDays(_ n: Int64) -> Duration { Duration(seconds: n * 86400) }
    public static func between(_ a: Instant, _ b: Instant) -> Duration { Duration(seconds: (b.epochMilli - a.epochMilli) / 1000) }
    public var toMinutes: Int64 { seconds / 60 }
    public var toHours: Int64 { seconds / 3600 }
    public var toDays: Int64 { seconds / 86400 }
    public var isNegative: Bool { seconds < 0 }
    public static func < (a: Duration, b: Duration) -> Bool { a.seconds < b.seconds }
    public static func + (a: Duration, b: Duration) -> Duration { Duration(seconds: a.seconds + b.seconds) }
    public static func - (a: Duration, b: Duration) -> Duration { Duration(seconds: a.seconds - b.seconds) }
    public func multipliedBy(_ n: Int64) -> Duration { Duration(seconds: seconds * n) }

    /// Same text as java.time.Duration.toString(), e.g. PT30M, PT72H.
    public var description: String {
        if seconds == 0 { return "PT0S" }
        let a = abs(seconds), sign = seconds < 0 ? "-" : ""
        var out = "PT"
        if a / 3600 != 0 { out += "\(sign)\(a / 3600)H" }
        if a % 3600 / 60 != 0 { out += "\(sign)\(a % 3600 / 60)M" }
        if a % 60 != 0 { out += "\(sign)\(a % 60)S" }
        return out
    }

    public static func parse(_ text: String) throws -> Duration {
        var total: Int64 = 0, number = "", inTime = false, seen = false
        guard text.hasPrefix("P") else { throw TimeParseError(text) }
        for ch in text.dropFirst() {
            if ch == "T" { inTime = true; continue }
            if ch.isNumber || ch == "-" || ch == "." { number.append(ch); continue }
            guard let v = Double(number) else { throw TimeParseError(text) }
            number = ""; seen = true
            switch (ch, inTime) {
            case ("D", false): total += Int64(v * 86400)
            case ("H", true): total += Int64(v * 3600)
            case ("M", true): total += Int64(v * 60)
            case ("S", true): total += Int64(v)
            default: throw TimeParseError(text)
            }
        }
        guard seen, number.isEmpty else { throw TimeParseError(text) }
        return Duration(seconds: total)
    }

    public init(from decoder: Decoder) throws { self = try Duration.parse(try decoder.singleValueContainer().decode(String.self)) }
    public func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(description) }
}

// MARK: LocalDate

public struct LocalDate: Hashable, Comparable, Codable, CustomStringConvertible, Sendable {
    public let epochDay: Int
    public init(epochDay: Int) { self.epochDay = epochDay }

    public init(_ year: Int, _ month: Int, _ day: Int) {
        let y = month <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yoe = y - era * 400
        let doy = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + day - 1
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        epochDay = era * 146097 + doe - 719468
    }

    private var civil: (y: Int, m: Int, d: Int) {
        let z = epochDay + 719468
        let era = (z >= 0 ? z : z - 146096) / 146097
        let doe = z - era * 146097
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let m = mp < 10 ? mp + 3 : mp - 9
        return (yoe + era * 400 + (m <= 2 ? 1 : 0), m, doy - (153 * mp + 2) / 5 + 1)
    }
    public var year: Int { civil.y }
    public var month: Int { civil.m }
    public var day: Int { civil.d }
    /// ISO weekday: 1 = Monday … 7 = Sunday.
    public var dayOfWeek: Int { ((epochDay + 3) % 7 + 7) % 7 + 1 }

    public static func lengthOfMonth(_ year: Int, _ month: Int) -> Int {
        switch month {
        case 2: return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 ? 29 : 28
        case 4, 6, 9, 11: return 30
        default: return 31
        }
    }
    public var lengthOfMonth: Int { LocalDate.lengthOfMonth(year, month) }

    public func plusDays(_ n: Int) -> LocalDate { LocalDate(epochDay: epochDay + n) }
    public func minusDays(_ n: Int) -> LocalDate { plusDays(-n) }
    public func plusWeeks(_ n: Int) -> LocalDate { plusDays(7 * n) }
    /// Like java.time: the day is clamped to the length of the target month.
    public func plusMonths(_ n: Int) -> LocalDate {
        let c = civil, total = c.y * 12 + (c.m - 1) + n
        let y = Int((Double(total) / 12).rounded(.down)), m = total - y * 12 + 1
        return LocalDate(y, m, min(c.d, LocalDate.lengthOfMonth(y, m)))
    }
    public func plusYears(_ n: Int) -> LocalDate { plusMonths(12 * n) }
    public func withDayOfMonth(_ d: Int) -> LocalDate { LocalDate(year, month, d) }
    /// The next date (or this one) falling on ISO weekday `dow`.
    public func nextOrSame(_ dow: Int) -> LocalDate { plusDays(((dow - dayOfWeek) % 7 + 7) % 7) }
    public func next(_ dow: Int) -> LocalDate { plusDays(1).nextOrSame(dow) }
    public func previousOrSame(_ dow: Int) -> LocalDate { minusDays(((dayOfWeek - dow) % 7 + 7) % 7) }
    public func isAfter(_ o: LocalDate) -> Bool { self > o }
    public func isBefore(_ o: LocalDate) -> Bool { self < o }
    public func daysUntil(_ o: LocalDate) -> Int { o.epochDay - epochDay }
    public static func < (a: LocalDate, b: LocalDate) -> Bool { a.epochDay < b.epochDay }

    public var description: String { let c = civil; return "\(pad(c.y, 4))-\(pad(c.m))-\(pad(c.d))" }
    public static func parse(_ text: String) throws -> LocalDate {
        let p = text.split(separator: "-").compactMap { Int($0) }
        guard p.count == 3, (1...12).contains(p[1]), (1...31).contains(p[2]) else { throw TimeParseError(text) }
        return LocalDate(p[0], p[1], p[2])
    }
    public init(from decoder: Decoder) throws { self = try LocalDate.parse(try decoder.singleValueContainer().decode(String.self)) }
    public func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(description) }
}

// MARK: LocalTime

public struct LocalTime: Hashable, Comparable, Codable, CustomStringConvertible, Sendable {
    public let secondOfDay: Int
    public init(secondOfDay: Int) { self.secondOfDay = ((secondOfDay % 86400) + 86400) % 86400 }
    public init(_ hour: Int, _ minute: Int, _ second: Int = 0) { self.init(secondOfDay: hour * 3600 + minute * 60 + second) }
    public static func of(_ hour: Int, _ minute: Int) -> LocalTime { LocalTime(hour, minute) }
    public static let midnight = LocalTime(0, 0)
    public static let noon = LocalTime(12, 0)
    public var hour: Int { secondOfDay / 3600 }
    public var minute: Int { secondOfDay % 3600 / 60 }
    public var second: Int { secondOfDay % 60 }
    /// Wraps around midnight, like java.time.
    public func plus(_ d: Duration) -> LocalTime { LocalTime(secondOfDay: secondOfDay + Int(d.seconds % 86400)) }
    public func minus(_ d: Duration) -> LocalTime { LocalTime(secondOfDay: secondOfDay - Int(d.seconds % 86400)) }
    public func plusHours(_ n: Int) -> LocalTime { LocalTime(secondOfDay: secondOfDay + (n % 24) * 3600) }
    public func minusHours(_ n: Int) -> LocalTime { plusHours(-n) }
    public func plusMinutes(_ n: Int) -> LocalTime { LocalTime(secondOfDay: secondOfDay + (n % 1440) * 60) }
    public func minusMinutes(_ n: Int) -> LocalTime { plusMinutes(-n) }
    public func isAfter(_ o: LocalTime) -> Bool { self > o }
    public func isBefore(_ o: LocalTime) -> Bool { self < o }
    public static func < (a: LocalTime, b: LocalTime) -> Bool { a.secondOfDay < b.secondOfDay }

    public var description: String { "\(pad(hour)):\(pad(minute))" + (second == 0 ? "" : ":\(pad(second))") }
    public static func parse(_ text: String) throws -> LocalTime {
        let p = text.split(separator: ":").map { Int($0.prefix(2)) }
        guard p.count >= 2, let h = p[0], let m = p[1], (0...23).contains(h), (0...59).contains(m) else { throw TimeParseError(text) }
        return LocalTime(h, m, p.count > 2 ? (p[2] ?? 0) : 0)
    }
    public init(from decoder: Decoder) throws { self = try LocalTime.parse(try decoder.singleValueContainer().decode(String.self)) }
    public func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(description) }
}

// MARK: ZoneId

public struct ZoneId: Hashable, CustomStringConvertible, Sendable {
    public let id: String
    let tz: TimeZone
    public init?(_ id: String) { guard let tz = TimeZone(identifier: id) else { return nil }; self.id = id; self.tz = tz }
    public init(timeZone: TimeZone) { id = timeZone.identifier; tz = timeZone }
    /// Unknown ids fall back to UTC rather than crashing on stored data.
    public static func of(_ id: String) -> ZoneId { ZoneId(id) ?? .utc }
    public static let utc = ZoneId(timeZone: TimeZone(secondsFromGMT: 0)!)
    public static var systemDefault: ZoneId { ZoneId(timeZone: .current) }
    public var description: String { id }
    func offsetSeconds(atEpochSecond s: Int64) -> Int64 { Int64(tz.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(s)))) }
    public func offsetSeconds(at instant: Instant) -> Int { Int(offsetSeconds(atEpochSecond: instant.epochSecond)) }
}

// MARK: Instant

public struct Instant: Hashable, Comparable, Codable, CustomStringConvertible, Sendable {
    public let epochMilli: Int64
    public init(epochMilli: Int64) { self.epochMilli = epochMilli }
    public init(date: Date) { epochMilli = Int64((date.timeIntervalSince1970 * 1000).rounded()) }
    public static func ofEpochMilli(_ ms: Int64) -> Instant { Instant(epochMilli: ms) }
    public static func ofEpochSecond(_ s: Int64) -> Instant { Instant(epochMilli: s * 1000) }
    public static func now() -> Instant { Instant(date: Date()) }
    public var date: Date { Date(timeIntervalSince1970: Double(epochMilli) / 1000) }
    /// Floored, so instants before 1970 land on the right second.
    public var epochSecond: Int64 { Int64((Double(epochMilli) / 1000).rounded(.down)) }

    public func plus(_ d: Duration) -> Instant { Instant(epochMilli: epochMilli + d.seconds * 1000) }
    public func minus(_ d: Duration) -> Instant { Instant(epochMilli: epochMilli - d.seconds * 1000) }
    public func plusSeconds(_ n: Int64) -> Instant { Instant(epochMilli: epochMilli + n * 1000) }
    public func minusSeconds(_ n: Int64) -> Instant { plusSeconds(-n) }
    public func plusMillis(_ n: Int64) -> Instant { Instant(epochMilli: epochMilli + n) }
    public func isAfter(_ o: Instant) -> Bool { self > o }
    public func isBefore(_ o: Instant) -> Bool { self < o }
    public static func < (a: Instant, b: Instant) -> Bool { a.epochMilli < b.epochMilli }
    public func atZone(_ zone: ZoneId) -> ZonedDateTime { ZonedDateTime(instant: self, zone: zone) }

    /// ISO-8601 in UTC, the same text java.time.Instant.toString() gives at millisecond precision.
    public var description: String {
        let z = atZone(.utc), ms = Int(epochMilli - epochSecond * 1000)
        return "\(z.date)T\(pad(z.time.hour)):\(pad(z.time.minute)):\(pad(z.time.second))" + (ms == 0 ? "" : ".\(pad(ms, 3))") + "Z"
    }
    public static func parse(_ text: String) throws -> Instant {
        let parts = text.split(separator: "T")
        guard parts.count == 2, parts[1].hasSuffix("Z") else { throw TimeParseError(text) }
        let clock = parts[1].dropLast().split(separator: ".")
        guard let first = clock.first else { throw TimeParseError(text) }
        let date = try LocalDate.parse(String(parts[0])), time = try LocalTime.parse(String(first))
        var ms: Int64 = 0
        if clock.count > 1 { ms = Int64((String(clock[1]) + "000").prefix(3)) ?? 0 }
        return Instant(epochMilli: (Int64(date.epochDay) * 86400 + Int64(time.secondOfDay)) * 1000 + ms)
    }
    public init(from decoder: Decoder) throws { self = try Instant.parse(try decoder.singleValueContainer().decode(String.self)) }
    public func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(description) }
}

// MARK: ZonedDateTime

public struct ZonedDateTime: Hashable, CustomStringConvertible, Sendable {
    public let instant: Instant
    public let zone: ZoneId
    public let date: LocalDate
    public let time: LocalTime

    public init(instant: Instant, zone: ZoneId) {
        self.instant = instant; self.zone = zone
        let local = instant.epochSecond + zone.offsetSeconds(atEpochSecond: instant.epochSecond)
        let day = Int((Double(local) / 86400).rounded(.down))
        date = LocalDate(epochDay: day)
        time = LocalTime(secondOfDay: Int(local - Int64(day) * 86400))
    }

    /// java.time rules at clock changes: a local time that does not exist (spring forward) moves
    /// forward by the gap; one that happens twice (fall back) takes the earlier instant.
    public static func of(_ date: LocalDate, _ time: LocalTime, _ zone: ZoneId) -> ZonedDateTime {
        let local = Int64(date.epochDay) * 86400 + Int64(time.secondOfDay)
        let before = zone.offsetSeconds(atEpochSecond: local - 86400), after = zone.offsetSeconds(atEpochSecond: local + 86400)
        let valid = [before, after].filter { zone.offsetSeconds(atEpochSecond: local - $0) == $0 }
        let offset = valid.contains(before) || valid.isEmpty ? before : after
        return ZonedDateTime(instant: Instant.ofEpochSecond(local - offset), zone: zone)
    }

    public func toInstant() -> Instant { instant }
    public func toLocalDate() -> LocalDate { date }
    public func toLocalTime() -> LocalTime { time }
    public var description: String { "\(date)T\(time)[\(zone)]" }
}

extension LocalDate {
    public func atStartOfDay(_ zone: ZoneId) -> ZonedDateTime { ZonedDateTime.of(self, .midnight, zone) }
    public func atTime(_ time: LocalTime, _ zone: ZoneId) -> ZonedDateTime { ZonedDateTime.of(self, time, zone) }
}
