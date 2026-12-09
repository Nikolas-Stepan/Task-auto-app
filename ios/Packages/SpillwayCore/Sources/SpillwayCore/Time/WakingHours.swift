/// The window in which reminders may fire. Everything outside it is quiet hours.
/// Supports windows that cross midnight (e.g. 10:00–01:00).
public struct WakingHours: Hashable, Codable, With, Sendable {
    public var start: LocalTime
    public var end: LocalTime

    /// `start` must differ from `end`; an empty window falls back to the default rather than crashing on stored data.
    public init(start: LocalTime = LocalTime(8, 0), end: LocalTime = LocalTime(22, 0)) {
        if start == end { self.start = LocalTime(8, 0); self.end = LocalTime(22, 0) } else { self.start = start; self.end = end }
    }

    private var crossesMidnight: Bool { end < start }

    public func contains(_ t: LocalTime) -> Bool {
        crossesMidnight ? (t >= start || t < end) : (t >= start && t < end)
    }

    public func isAwake(_ instant: Instant, _ zone: ZoneId) -> Bool { contains(instant.atZone(zone).time) }

    /// Returns `instant` if it falls inside waking hours, otherwise the next waking-window start.
    public func nextAwake(_ instant: Instant, _ zone: ZoneId) -> Instant {
        let z = instant.atZone(zone)
        if contains(z.time) { return instant }
        let startToday = ZonedDateTime.of(z.date, start, zone).instant
        return startToday > instant ? startToday : ZonedDateTime.of(z.date.plusDays(1), start, zone).instant
    }

    /// Start of the waking window on `date` in `zone`.
    public func startOn(_ date: LocalDate, _ zone: ZoneId) -> Instant { ZonedDateTime.of(date, start, zone).instant }
}
