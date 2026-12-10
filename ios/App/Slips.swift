import RelayDesign
import SpillwayCore
import SwiftUI

extension TaskItem {
    var ref: String { refNumber("D", occurrence.id) }
    var isForwarded: Bool { occurrence.status == .AI_WORKING || occurrence.assignee == .AI }
}

private func ordinal(_ n: Int) -> String {
    let suffix: String
    if (11...13).contains(n % 100) { suffix = "th" } else if n % 10 == 1 { suffix = "st" } else if n % 10 == 2 { suffix = "nd" } else if n % 10 == 3 { suffix = "rd" } else { suffix = "th" }
    return "\(n)\(suffix)"
}

/// The fields of a task slip. Deadline, reminder, recurrence and owner are always separate, labelled lines.
struct TaskSlipFields: View {
    let item: TaskItem, now: Instant, zone: ZoneId
    var compact = false
    @Environment(\.relayColors) private var c

    var body: some View {
        let o = item.occurrence, t = item.task
        if let d = t.deadline {
            FieldRow("Due", Format.deadline(d.value, now.atZone(zone).date).capitalizedFirst, origin: d.provenance.origin)
        }
        if item.isForwarded {
            FieldRow("Reminds", "Paused while forwarded")
        } else if o.status == .DONE {
            if let at = o.completedAt { FieldRow("Done", Format.whenShort(at, now, zone).capitalizedFirst) }
        } else if o.status == .IN_PROGRESS {
            if let at = o.startedAt { FieldRow("Started", Format.ago(at, now).capitalizedFirst) }
            if let at = o.nextReminderAt {
                FieldRow("Reminds", "Check-in " + Format.whenShort(at, now, zone), origin: o.nextReminderIsOverride ? .setByYou : nil)
            }
        } else if let at = o.nextReminderAt {
            FieldRow("Reminds", "Next: " + Format.whenShort(at, now, zone) + (compact ? "" : " · " + Format.interval(t.reminder.interval)),
                     origin: o.nextReminderIsOverride ? .setByYou : t.reminder.provenance.origin)
        }
        if let r = t.recurrence { FieldRow("Repeats", Format.recurrence(r.value).capitalizedFirst, origin: r.provenance.origin) }
        if item.isForwarded { FieldRow("Owner", "AI – forwarded", valueColor: c.delegation) }
        if !compact {
            if let first = t.people.first { FieldRow("People", t.people.map(\.value).joined(separator: ", "), origin: first.provenance.origin, verbatim: true) }
            if let q = t.clarifications.first(where: { $0.answer == nil }) { Notice(q.question, tone: .signal, title: "Open question") }
        }
    }
}

/// A slip's when-and-what as small chips, for lists. The slip's own page has the full labelled fields.
struct SlipChips: View {
    let item: TaskItem, now: Instant, zone: ZoneId
    @Environment(\.relayColors) private var c

    private func chip(_ icon: String, _ text: String, _ color: Color? = nil) -> some View {
        HStack(spacing: 5) {
            Image(systemName: icon).font(.system(size: 12, weight: .semibold)).accessibilityHidden(true)
            Text(tr(text)).relay(.bodySmall).multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
        }
        .foregroundStyle(color ?? c.inkMuted).padding(.horizontal, 10).padding(.vertical, 5)
        .background((color ?? c.ink).opacity(0.08), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    var body: some View {
        let o = item.occurrence, t = item.task
        FlowLayout(spacing: 6) {
            if let d = t.deadline { chip("calendar", "Due " + Format.deadline(d.value, now.atZone(zone).date)) }
            if item.isForwarded {
                chip("paperplane.fill", "With the AI", c.delegation)
            } else if o.status == .DONE {
                if let at = o.completedAt { chip("checkmark", "Done " + Format.whenShort(at, now, zone), c.completion) }
            } else if o.status == .IN_PROGRESS {
                if let at = o.startedAt { chip("play.fill", "Started " + Format.ago(at, now)) }
            } else if let at = o.nextReminderAt {
                chip("bell", "Reminder " + Format.whenShort(at, now, zone))
            }
            if let r = t.recurrence { chip("repeat", Format.recurrence(r.value).capitalizedFirst) }
        }
    }
}

/// The status word for a slip header. Neutral wording – being reminded again is not a failure.
struct TaskStatusTag: View {
    let item: TaskItem
    var body: some View {
        let o = item.occurrence, deferred = o.snoozeCount + o.skipAheadCount
        if o.status == .DONE { StatusTag("Done", .completion) }
        else if o.status == .AI_WORKING { StatusTag("Forwarded", .delegation) }
        else if o.status == .IN_PROGRESS { StatusTag("In hand", .neutral) }
        else if deferred > 0 { StatusTag("Deferred ×\(deferred)", .deferred) }
        else if o.reminderCount > 0 { StatusTag(ordinal(o.reminderCount) + " notice", .neutral) }
    }
}

/// A task as a dispatch slip. With `actions`, the stub carries Done / Later and a More menu; without, it is
/// read-only (Schedule, Archive). Every action is a visible button – nothing is swipe-only.
struct TaskSlip: View {
    let item: TaskItem
    var compact = false
    var actions = false
    @EnvironmentObject private var model: AppModel

    @ViewBuilder private var face: some View {
        SlipTitle(item.task.shownTitle)
        SlipChips(item: item, now: model.now, zone: model.zone)
        if let stamp = model.stamps[item.occurrence.id] {
            ConfirmationStamp(stamp.text, tone: stamp.tone).frame(maxWidth: .infinity, alignment: .trailing)
        }
    }

    var body: some View {
        let o = item.occurrence, inHand = o.status == .IN_PROGRESS
        let live = actions && model.stamps[o.id] == nil && (inHand || (o.status == .OPEN && o.assignee == .USER))
        // On a list the title and chips say it all; the slip's kind and reference number are on its own page.
        let kind = item.task.recurrence != nil ? "Standing order" : ""
        let tone: Tone? = item.isForwarded ? .delegation : nil
        let open = { model.open(.occurrence(o.id)) }
        if live {
            DispatchSlip(kind, tone: tone, onTap: open) { TaskStatusTag(item: item) } content: { face } stub: {
                SlipActions {
                    RelayButton("Done", kind: .confirm, icon: "checkmark") { model.done(item) }
                    RelayButton(inHand ? "Not now" : "Later", kind: .secondary, icon: "clock.arrow.circlepath") { model.later(item) }
                    Menu {
                        if !inHand { Button(tr("Start now")) { model.start(item) } }
                        Button(tr("Skip ahead")) { model.skipAhead(item) }
                    } label: {
                        Image(systemName: "ellipsis").font(.system(size: 20, weight: .medium))
                            .frame(width: Grid.touch, height: Grid.touch).contentShape(Rectangle())
                    }
                    .accessibilityLabel(tr("More actions"))
                }
                .padding(.top, Grid.x1)
            }
        } else {
            DispatchSlip(kind, tone: tone, onTap: open) { TaskStatusTag(item: item) } content: { face }
        }
    }
}

/// Title bar for pushed screens: a labelled Back button, the title as a heading, optional trailing control.
struct BackBar<Trailing: View>: View {
    let title: String
    @ViewBuilder var trailing: Trailing
    @Environment(\.dismiss) private var dismiss
    @Environment(\.relayColors) private var c

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: Grid.x1) {
                RelayIconButton("chevron.backward", "Back") { dismiss() }
                Text(tr(title)).relay(.title, c.ink).lineLimit(2).accessibilityAddTraits(.isHeader).frame(maxWidth: .infinity, alignment: .leading)
                trailing
            }
            .padding(.horizontal, Grid.x1)
            Hairline()
        }
    }
}

extension BackBar where Trailing == EmptyView {
    init(_ title: String) { self.init(title: title) { EmptyView() } }
}

/// Header of a primary destination: big name, a mono status line, optional trailing control.
struct DestinationHeader<Trailing: View>: View {
    let title: String, status: String
    @ViewBuilder var trailing: Trailing
    @Environment(\.relayColors) private var c

    var body: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: Grid.x1) {
                Text(tr(title)).relay(.display, c.ink).accessibilityAddTraits(.isHeader)
                Text(tr(status)).relay(.bodySmall, c.inkMuted).lineLimit(3)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing
        }
        .padding(.top, Grid.x4).padding(.bottom, Grid.x2)
    }
}

extension DestinationHeader where Trailing == EmptyView {
    init(_ title: String, _ status: String) { self.init(title: title, status: status) { EmptyView() } }
}

/// A scrolling page of slips, kept to a readable width on iPad.
struct SlipPage<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: Grid.x3) { content }
                .padding(.horizontal, Grid.gutter).padding(.bottom, Grid.x16)
                .frame(maxWidth: 720).frame(maxWidth: .infinity)
        }
    }
}
