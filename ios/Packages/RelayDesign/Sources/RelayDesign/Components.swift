import SwiftUI

// MARK: Buttons

public enum ButtonKind {
    /// Ink-filled: the one main action in a group.
    case primary
    /// Outlined.
    case secondary
    /// Text only.
    case quiet
    /// Signal-yellow fill: capture/record.
    case signal
    /// Blue: forwarding to the AI.
    case delegate
    /// Green: marks something done.
    case confirm
    /// Outlined in exception red: stop, delete, revoke.
    case destructive
}

/// A flat button, at least 48pt tall. Every gesture in Relay has one of these as its equivalent.
public struct RelayButton: View {
    let text: String, kind: ButtonKind, icon: String?, action: () -> Void
    @Environment(\.relayColors) private var c
    @Environment(\.isEnabled) private var isEnabled

    public init(_ text: String, kind: ButtonKind = .primary, icon: String? = nil, action: @escaping () -> Void) {
        self.text = text; self.kind = kind; self.icon = icon; self.action = action
    }

    private var look: (bg: Color, fg: Color, border: Color?) {
        switch kind {
        case .primary: return (c.ink, c.paper, nil)
        case .secondary: return (.clear, c.ink, c.edge)
        case .quiet: return (.clear, c.ink, nil)
        case .signal: return (c.signal, c.onSignal, nil)
        case .delegate: return (c.delegation, c.onStatus, nil)
        case .confirm: return (c.completion, c.onStatus, nil)
        case .destructive: return (.clear, c.exception, c.exception)
        }
    }

    public var body: some View {
        let style = look
        Button(action: action) {
            HStack(spacing: Grid.x2) {
                if let icon { Image(systemName: icon).font(.system(size: 15, weight: .semibold)).accessibilityHidden(true) }
                Text(tr(text)).relay(.label).lineLimit(2).multilineTextAlignment(.center)
            }
            .foregroundStyle(style.fg)
            .padding(.horizontal, kind == .quiet ? Grid.x3 : Grid.x5)
            .padding(.vertical, Grid.x2)
            .frame(minWidth: Grid.touch, minHeight: Grid.touch)
            .background(style.bg, in: RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
            .overlay {
                if let border = style.border { RoundedRectangle(cornerRadius: Radii.control, style: .continuous).strokeBorder(border.opacity(kind == .secondary ? 0.55 : 1), lineWidth: 1) }
            }
            // Filled buttons cast their own colour, so the main action is the first thing the eye finds.
            .shadow(color: style.border == nil && kind != .quiet && isEnabled ? style.bg.opacity(0.3) : .clear, radius: 8, x: 0, y: 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .opacity(isEnabled ? 1 : 0.4)
    }
}

/// A 48pt icon-only control. `description` is required: it is what VoiceOver reads.
public struct RelayIconButton: View {
    let icon: String, description: String, tint: Color?, action: () -> Void
    @Environment(\.relayColors) private var c
    @Environment(\.isEnabled) private var isEnabled

    public init(_ icon: String, _ description: String, tint: Color? = nil, action: @escaping () -> Void) {
        self.icon = icon; self.description = description; self.tint = tint; self.action = action
    }

    public var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 20, weight: .medium)).foregroundStyle(tint ?? c.ink)
                .frame(width: Grid.touch, height: Grid.touch).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .opacity(isEnabled ? 1 : 0.4)
        .accessibilityLabel(description)
    }
}

// MARK: Tone

/// What a piece of status means. Every tone also has a distinct glyph shape, so meaning never rests on colour alone.
public enum Tone: Sendable {
    case neutral, signal, completion, delegation, exception, deferred

    /// Colour for text/lines in this tone on paper. Signal is a fill colour, so its text reads in ink.
    public func ink(_ c: RelayColors) -> Color {
        switch self {
        case .neutral, .signal: return c.ink
        case .deferred: return c.inkMuted
        case .completion: return c.completion
        case .delegation: return c.delegation
        case .exception: return c.exception
        }
    }

    /// Colour for marks, bars and fills in this tone.
    public func mark(_ c: RelayColors) -> Color { self == .signal ? c.signal : ink(c) }
}

/// The glyph that accompanies a tone.
public struct ToneGlyph: View {
    let tone: Tone, size: CGFloat
    @Environment(\.relayColors) private var c
    public init(_ tone: Tone, size: CGFloat = 10) { self.tone = tone; self.size = size }

    public var body: some View {
        let color = tone.mark(c), outline = c.ink
        Canvas { ctx, canvas in
            let s = min(canvas.width, canvas.height), sw = max(s / 6, 1.5)
            switch tone {
            case .neutral: ctx.stroke(Path(CGRect(x: sw / 2, y: sw / 2, width: s - sw, height: s - sw)), with: .color(color), lineWidth: sw)
            case .signal:
                ctx.fill(Path(ellipseIn: CGRect(x: 0, y: 0, width: s, height: s)), with: .color(color))
                ctx.stroke(Path(ellipseIn: CGRect(x: sw / 2, y: sw / 2, width: s - sw, height: s - sw)), with: .color(outline), lineWidth: sw / 1.5)
            case .completion: ctx.fill(Path(CGRect(x: 0, y: 0, width: s, height: s)), with: .color(color))
            case .delegation:
                var p = Path(); p.move(to: .zero); p.addLine(to: CGPoint(x: s, y: s / 2)); p.addLine(to: CGPoint(x: 0, y: s)); p.closeSubpath()
                ctx.fill(p, with: .color(color))
            case .exception:
                var p = Path(); p.move(to: CGPoint(x: s / 2, y: 0)); p.addLine(to: CGPoint(x: s, y: s)); p.addLine(to: CGPoint(x: 0, y: s)); p.closeSubpath()
                ctx.fill(p, with: .color(color))
            case .deferred: ctx.stroke(Path(ellipseIn: CGRect(x: sw / 2, y: sw / 2, width: s - sw, height: s - sw)), with: .color(color), lineWidth: sw)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

// MARK: Primitives

/// A 1pt separator.
public struct Hairline: View {
    let color: Color?
    @Environment(\.relayColors) private var c
    public init(_ color: Color? = nil) { self.color = color }
    public var body: some View { Rectangle().fill(color ?? c.rule).frame(height: 1).accessibilityHidden(true) }
}

/// The tear line between a slip and its stub: a dashed rule with punched half-holes at each edge.
/// `notch` should be the colour behind the slip so the holes read as cut-outs.
public struct Perforation: View {
    let notch: Color?
    @Environment(\.relayColors) private var c
    public init(notch: Color? = nil) { self.notch = notch }

    public var body: some View {
        let line = c.frame, hole = notch ?? c.paper
        Canvas { ctx, size in
            let y = size.height / 2, r: CGFloat = 5
            var dash = Path(); dash.move(to: CGPoint(x: r * 2, y: y)); dash.addLine(to: CGPoint(x: size.width - r * 2, y: y))
            ctx.stroke(dash, with: .color(line), style: StrokeStyle(lineWidth: 1, dash: [4, 4]))
            for x in [0, size.width] {
                let circle = Path(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r))
                ctx.fill(circle, with: .color(hole))
                ctx.stroke(circle, with: .color(line), lineWidth: 1)
            }
        }
        .frame(height: 12).clipped().accessibilityHidden(true)
    }
}

/// Uppercase monospaced label: field names, section names, reference numbers.
public struct MonoLabel: View {
    let text: String, color: Color?, lines: Int
    @Environment(\.relayColors) private var c
    public init(_ text: String, color: Color? = nil, lines: Int = 1) { self.text = text; self.color = color; self.lines = lines }
    public var body: some View { Text(tr(text.uppercased())).relay(.monoLabel, color ?? c.inkMuted).lineLimit(lines) }
}

/// Monospaced metadata line (timestamps, engine names, token counts).
public struct MonoText: View {
    let text: String, color: Color?, lines: Int?
    @Environment(\.relayColors) private var c
    public init(_ text: String, color: Color? = nil, lines: Int? = nil) { self.text = text; self.color = color; self.lines = lines }
    public var body: some View { Text(tr(text)).relay(.mono, color ?? c.inkMuted).lineLimit(lines) }
}

/// A deterministic, human-readable reference for any id, e.g. "D-4F2A-91". Same id → same reference on both
/// platforms, so a slip, its notification and its receipt all carry the same number.
public func refNumber(_ prefix: Character, _ id: String) -> String {
    var h: UInt32 = 0x811C9DC5
    for unit in id.utf16 { h = (h ^ UInt32(unit)) &* 0x01000193 }
    let hex = String(h, radix: 16, uppercase: true)
    let padded = String(repeating: "0", count: 8 - hex.count) + hex
    return "\(prefix)-\(padded.prefix(4))-\(padded.dropFirst(4).prefix(2))"
}

/// Section header: mono name, optional count, then a rule to the edge. Marked as a heading for VoiceOver.
public struct SectionHeader<Trailing: View>: View {
    let title: String, count: Int?, trailing: Trailing
    @Environment(\.relayColors) private var c

    public init(_ title: String, count: Int? = nil, @ViewBuilder trailing: () -> Trailing) {
        self.title = title; self.count = count; self.trailing = trailing()
    }

    public var body: some View {
        HStack(spacing: Grid.x2) {
            Text(tr(title)).relay(.title, c.ink).accessibilityAddTraits(.isHeader)
            if let count {
                Text(tr("\(count)")).relay(.monoLabel, c.inkMuted).padding(.horizontal, 7).padding(.vertical, 3)
                    .background(c.paperSunken, in: Capsule()).accessibilityLabel(tr("\(count) slips"))
            }
            Spacer(minLength: Grid.x2)
            trailing
        }
        .padding(.top, Grid.x5).padding(.bottom, Grid.x1)
    }
}

public extension SectionHeader where Trailing == EmptyView {
    init(_ title: String, count: Int? = nil) { self.init(title, count: count) { EmptyView() } }
}

/// A small status tag: glyph + mono word. Signal tags are filled yellow with ink text; other tones are outlined.
public struct StatusTag: View {
    let text: String, tone: Tone
    @Environment(\.relayColors) private var c
    public init(_ text: String, _ tone: Tone) { self.text = text; self.tone = tone }

    public var body: some View {
        let filled = tone == .signal
        HStack(spacing: 5) {
            ToneGlyph(filled ? .neutral : tone, size: 8)
            MonoLabel(text, color: filled ? c.onSignal : tone.ink(c))
        }
        .padding(.horizontal, 6).padding(.vertical, 3)
        .background(filled ? c.signal : tone.ink(c).opacity(0.1), in: RoundedRectangle(cornerRadius: Radii.tag, style: .continuous))
        .overlay { if !filled && c.highContrast { RoundedRectangle(cornerRadius: Radii.tag, style: .continuous).strokeBorder(tone.ink(c), lineWidth: 1) } }
        .accessibilityElement(children: .combine)
    }
}

/// A notice block with a tone bar on the leading edge. Use for engine notes, blockers, permission hints.
public struct Notice<Action: View>: View {
    let text: String, tone: Tone, title: String?, action: Action
    @Environment(\.relayColors) private var c

    public init(_ text: String, tone: Tone = .neutral, title: String? = nil, @ViewBuilder action: () -> Action) {
        self.text = text; self.tone = tone; self.title = title; self.action = action()
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: Grid.x1) {
            if let title {
                HStack(spacing: Grid.x2) { ToneGlyph(tone, size: 9); MonoLabel(title, color: tone.ink(c), lines: 2) }
            }
            Text(tr(text)).relay(.bodySmall, c.ink).fixedSize(horizontal: false, vertical: true)
            action
        }
        .padding(Grid.x4)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(tone.mark(c).opacity(tone == .neutral ? 0.06 : 0.13), in: RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: Radii.control, style: .continuous).strokeBorder(tone.mark(c).opacity(c.highContrast ? 1 : 0.35), lineWidth: 1) }
    }
}

public extension Notice where Action == EmptyView {
    init(_ text: String, tone: Tone = .neutral, title: String? = nil) { self.init(text, tone: tone, title: title) { EmptyView() } }
}

/// A line of evidence: a check and the text.
public struct EvidenceLine: View {
    let text: String, color: Color?
    @Environment(\.relayColors) private var c
    public init(_ text: String, color: Color? = nil) { self.text = text; self.color = color }
    public var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Grid.x2) {
            Image(systemName: "checkmark").font(.system(size: 11, weight: .bold)).foregroundStyle(color ?? c.ink).accessibilityHidden(true)
            MonoText(text, color: color ?? c.ink)
        }
    }
}

/// An empty slip outline with a short, plain sentence. Never scolds.
public struct EmptyState<Action: View>: View {
    let title: String, message: String, icon: String, action: Action
    @Environment(\.relayColors) private var c

    public init(_ title: String, _ message: String, icon: String = "tray", @ViewBuilder action: () -> Action) {
        self.title = title; self.message = message; self.icon = icon; self.action = action()
    }

    public var body: some View {
        VStack(spacing: Grid.x3) {
            Image(systemName: icon).font(.system(size: 30, weight: .medium)).foregroundStyle(c.ink)
                .frame(width: 76, height: 76).background(c.signal.opacity(0.28), in: Circle()).accessibilityHidden(true)
            Text(tr(title)).relay(.headline, c.ink).multilineTextAlignment(.center)
            Text(tr(message)).relay(.body, c.inkMuted).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            action.padding(.top, Grid.x2)
        }
        .padding(.horizontal, Grid.x6).padding(.vertical, Grid.x8)
        .frame(maxWidth: .infinity)
        .relayCard(c)
    }
}

public extension EmptyState where Action == EmptyView {
    init(_ title: String, _ message: String, icon: String = "tray") { self.init(title, message, icon: icon) { EmptyView() } }
}

// MARK: Slip

/// Where a value on a slip came from. The rule is visual and consistent:
/// solid = from you, dashed = suggested by Spillway, nothing = a default.
public enum Origin: Sendable {
    case stated, setByYou, suggested, `default`

    public var label: String {
        switch self {
        case .stated: return "You said"
        case .setByYou: return "Set by you"
        case .suggested: return "Suggested"
        case .default: return "Default"
        }
    }
    public var spoken: String {
        switch self {
        case .stated: return "you said this"
        case .setByYou: return "you set this"
        case .suggested: return "suggested by Spillway – check it"
        case .default: return "a default"
        }
    }
}

/// The small origin mark shown at the end of a field.
public struct OriginMark: View {
    let origin: Origin
    @Environment(\.relayColors) private var c
    public init(_ origin: Origin) { self.origin = origin }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radii.tag)
        MonoLabel(origin.label, color: origin == .setByYou ? c.paper : origin == .default ? c.inkMuted : c.ink)
            .fixedSize().padding(.horizontal, 5).padding(.vertical, 2)
            .background(origin == .setByYou ? c.ink : .clear, in: shape)
            .overlay {
                if origin == .stated { shape.strokeBorder(c.ink, lineWidth: 1) }
                if origin == .suggested { shape.strokeBorder(c.ink, style: StrokeStyle(lineWidth: 1, dash: [3, 2])) }
            }
    }
}

/// One labelled line on a slip: DUE, REMINDS, REPEATS, OWNER, … The labels are fixed words so the difference
/// between a deadline, a reminder and a recurrence is never left to an icon. A leading bar repeats the origin
/// rule (solid / dashed / none) next to the value itself.
public struct FieldRow: View {
    let label: String, value: String, origin: Origin?, valueColor: Color?, onTap: (() -> Void)?
    @Environment(\.relayColors) private var c
    @Environment(\.dynamicTypeSize) private var typeSize

    /// `verbatim`: the value is someone's own words – shown as written, never translated.
    public init(_ label: String, _ value: String, origin: Origin? = nil, valueColor: Color? = nil, verbatim: Bool = false, onTap: (() -> Void)? = nil) {
        self.label = label; self.value = verbatim ? value : tr(value); self.origin = origin; self.valueColor = valueColor; self.onTap = onTap
    }

    @ViewBuilder private var bar: some View {
        switch origin {
        case .stated, .setByYou: Rectangle().fill(c.ink).frame(width: 2)
        case .suggested: DashedBar().stroke(c.ink, style: StrokeStyle(lineWidth: 2, dash: [3, 3])).frame(width: 2)
        default: Color.clear.frame(width: 2)
        }
    }

    @ViewBuilder private var row: some View {
        if typeSize.stacksFields {
            // At large text sizes the label sits above the value so neither is truncated.
            VStack(alignment: .leading, spacing: 2) {
                MonoLabel(label, lines: 2)
                if let origin { OriginMark(origin) }
                HStack(spacing: Grid.x2) { bar; Text(verbatim: value).relay(.body, valueColor ?? c.ink).fixedSize(horizontal: false, vertical: true) }
            }
        } else {
            HStack(spacing: Grid.x2) {
                MonoLabel(label).frame(width: 76, alignment: .leading)
                bar
                Text(verbatim: value).relay(.body, valueColor ?? c.ink).lineLimit(3).frame(maxWidth: .infinity, alignment: .leading)
                if let origin { OriginMark(origin) }
            }
        }
    }

    public var body: some View {
        let spoken = "\(label): \(value)" + (origin.map { ", \($0.spoken)" } ?? "")
        if let onTap {
            Button(action: onTap) {
                row.padding(.vertical, Grid.x1).frame(maxWidth: .infinity, minHeight: Grid.touch, alignment: .leading).contentShape(Rectangle())
            }
            .buttonStyle(.plain).accessibilityElement(children: .ignore).accessibilityLabel(spoken).accessibilityAddTraits(.isButton)
        } else {
            row.padding(.vertical, Grid.x1).frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .ignore).accessibilityLabel(spoken)
        }
    }
}

private struct DashedBar: Shape {
    func path(in rect: CGRect) -> Path {
        var p = Path(); p.move(to: CGPoint(x: rect.midX, y: rect.minY)); p.addLine(to: CGPoint(x: rect.midX, y: rect.maxY)); return p
    }
}

public extension DynamicTypeSize {
    /// True when side-by-side layouts should stack (the Android app does this from a 1.3× font scale).
    var stacksFields: Bool { self >= .xxxLarge }
}

/// A dispatch slip: the unit of work on every list. Flat paper, hairline border, a mono header with the slip's kind
/// and reference, an optional tone strip on the leading edge (who owns it / what it needs), and an optional stub
/// below a perforation for its actions.
///
/// With `onTap`, the header and content become one button – keep other buttons in the stub.
public struct DispatchSlip<Status: View, Content: View, Stub: View>: View {
    let kind: String, ref: String?, tone: Tone?, notch: Color?, tapLabel: String?, onTap: (() -> Void)?
    let status: Status, content: Content, stub: Stub
    @Environment(\.relayColors) private var c
    @Environment(\.dynamicTypeSize) private var typeSize

    public init(_ kind: String, ref: String? = nil, tone: Tone? = nil, notch: Color? = nil, tapLabel: String? = nil, onTap: (() -> Void)? = nil,
                @ViewBuilder status: () -> Status, @ViewBuilder content: () -> Content, @ViewBuilder stub: () -> Stub) {
        self.kind = kind; self.ref = ref; self.tone = tone; self.notch = notch; self.tapLabel = tapLabel; self.onTap = onTap
        self.status = status(); self.content = content(); self.stub = stub()
    }

    @ViewBuilder private var header: some View {
        if kind.isEmpty {
            HStack(spacing: Grid.x2) { status; Spacer(minLength: 0) }
        } else if typeSize.stacksFields {
            MonoLabel(kind, lines: 2)
            HStack(spacing: Grid.x2) { status; if let ref { MonoLabel(ref) } }
        } else {
            HStack(spacing: Grid.x2) {
                MonoLabel(kind).frame(maxWidth: .infinity, alignment: .leading)
                status
                if let ref { MonoLabel(ref) }
            }
        }
    }

    private var face: some View {
        VStack(alignment: .leading, spacing: Grid.x2) { header; content }
            .padding(.horizontal, Grid.x5).padding(.vertical, Grid.x4)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
    }

    public var body: some View {
        VStack(spacing: 0) {
            Group {
                if let onTap {
                    Button(action: onTap) { face }.buttonStyle(PressStyle())
                        .accessibilityElement(children: .combine).accessibilityHint(tapLabel ?? "Opens the slip")
                } else { face }
            }
            .overlay(alignment: .leading) { if let tone { Capsule().fill(tone.mark(c)).frame(width: 4).padding(.vertical, Grid.x4).padding(.leading, 6) } }
            if Stub.self != EmptyView.self {
                Perforation(notch: notch)
                VStack(alignment: .leading, spacing: Grid.x2) { stub }
                    .padding(.horizontal, Grid.x4).padding(.bottom, Grid.x4)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .relayCard(c)
    }
}

public extension DispatchSlip where Status == EmptyView {
    init(_ kind: String, ref: String? = nil, tone: Tone? = nil, notch: Color? = nil, tapLabel: String? = nil, onTap: (() -> Void)? = nil,
         @ViewBuilder content: () -> Content, @ViewBuilder stub: () -> Stub) {
        self.init(kind, ref: ref, tone: tone, notch: notch, tapLabel: tapLabel, onTap: onTap, status: { EmptyView() }, content: content, stub: stub)
    }
}

public extension DispatchSlip where Stub == EmptyView {
    init(_ kind: String, ref: String? = nil, tone: Tone? = nil, notch: Color? = nil, tapLabel: String? = nil, onTap: (() -> Void)? = nil,
         @ViewBuilder status: () -> Status, @ViewBuilder content: () -> Content) {
        self.init(kind, ref: ref, tone: tone, notch: notch, tapLabel: tapLabel, onTap: onTap, status: status, content: content, stub: { EmptyView() })
    }
}

public extension DispatchSlip where Status == EmptyView, Stub == EmptyView {
    init(_ kind: String, ref: String? = nil, tone: Tone? = nil, notch: Color? = nil, tapLabel: String? = nil, onTap: (() -> Void)? = nil,
         @ViewBuilder content: () -> Content) {
        self.init(kind, ref: ref, tone: tone, notch: notch, tapLabel: tapLabel, onTap: onTap, status: { EmptyView() }, content: content, stub: { EmptyView() })
    }
}

/// Lays children out in rows and wraps onto further lines instead of squeezing labels.
public struct FlowLayout: Layout {
    let spacing: CGFloat
    public init(spacing: CGFloat = Grid.x2) { self.spacing = spacing }

    public func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(proposal.width ?? .infinity, subviews).size
    }

    public func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let result = arrange(bounds.width, subviews)
        for (i, frame) in result.frames.enumerated() {
            subviews[i].place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
        }
    }

    private func arrange(_ width: CGFloat, _ subviews: Subviews) -> (size: CGSize, frames: [CGRect]) {
        var x: CGFloat = 0, y: CGFloat = 0, rowHeight: CGFloat = 0, widest: CGFloat = 0
        var frames = [CGRect]()
        for subview in subviews {
            // Proposing the row width lets a long label wrap inside its own button instead of overflowing.
            let size = subview.sizeThatFits(ProposedViewSize(width: width, height: nil))
            if x > 0 && x + size.width > width { x = 0; y += rowHeight + spacing; rowHeight = 0 }
            frames.append(CGRect(origin: CGPoint(x: x, y: y), size: size))
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
            widest = max(widest, x - spacing)
        }
        return (CGSize(width: widest, height: y + rowHeight), frames)
    }
}

/// The action strip of a slip stub.
public struct SlipActions<Content: View>: View {
    let content: Content
    public init(@ViewBuilder content: () -> Content) { self.content = content() }
    public var body: some View { FlowLayout { content }.frame(maxWidth: .infinity, alignment: .leading) }
}

/// The headline of a slip.
public struct SlipTitle: View {
    let text: String, lines: Int
    @Environment(\.relayColors) private var c
    public init(_ text: String, lines: Int = 3) { self.text = text; self.lines = lines }
    public var body: some View { Text(verbatim: text).relay(.title, c.ink).lineLimit(lines).multilineTextAlignment(.leading) }
}

/// A rubber stamp: double-ruled frame, tilted, in the tone's colour. When `animate` is true it lands – scales down
/// from 1.5× and fades in; with reduced motion it simply appears.
///
/// Use completion only for work that is actually done/verified, delegation for "forwarded", deferred for
/// "redelivery booked".
public struct ConfirmationStamp: View {
    let text: String, tone: Tone, animate: Bool
    @State private var landed = false
    @Environment(\.relayColors) private var c
    @Environment(\.relayReduceMotion) private var reduceMotion

    public init(_ text: String, tone: Tone = .completion, animate: Bool = true) { self.text = text; self.tone = tone; self.animate = animate }

    public var body: some View {
        let color = tone.ink(c)
        Text(tr(text.uppercased())).relay(.stamp, color).lineLimit(1).minimumScaleFactor(0.5)
            .padding(.horizontal, 10).padding(.vertical, 5)
            .overlay { Rectangle().strokeBorder(color, lineWidth: 1) }
            .padding(3)
            .overlay { RoundedRectangle(cornerRadius: 3).strokeBorder(color, lineWidth: 2) }
            .rotationEffect(.degrees(-6))
            .scaleEffect(landed ? 1 : 1.5)
            .opacity(landed ? 0.94 : 0)
            .padding(Grid.x1) // room for the tilt, so the corners stay inside a tight parent
            .onAppear {
                withAnimation(animate ? RelayMotion.spec(RelayMotion.stamp, reduced: reduceMotion) : nil) { landed = true }
            }
            .accessibilityLabel(text)
    }
}

// MARK: Rows

/// A settings line: title, optional explanation, optional value or control at the end.
public struct SettingRow<Trailing: View>: View {
    let title: String, detail: String?, value: String?, onTap: (() -> Void)?, trailing: Trailing
    @Environment(\.relayColors) private var c
    @Environment(\.dynamicTypeSize) private var typeSize

    public init(_ title: String, detail: String? = nil, value: String? = nil, onTap: (() -> Void)? = nil, @ViewBuilder trailing: () -> Trailing) {
        self.title = title; self.detail = detail; self.value = value; self.onTap = onTap; self.trailing = trailing()
    }

    private var texts: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(tr(title)).relay(.body, c.ink).fixedSize(horizontal: false, vertical: true)
            if let detail { Text(tr(detail)).relay(.bodySmall, c.inkMuted).fixedSize(horizontal: false, vertical: true) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private var row: some View {
        // Labels are never truncated: at large text sizes the value moves under the title.
        if typeSize.stacksFields {
            VStack(alignment: .leading, spacing: Grid.x1) { texts; if let value { MonoText(value, color: c.ink) }; trailing }
        } else {
            HStack(spacing: Grid.x3) { texts; if let value { MonoText(value, color: c.ink, lines: 2).multilineTextAlignment(.trailing) }; trailing }
        }
    }

    public var body: some View {
        VStack(spacing: 0) {
            if let onTap {
                Button(action: onTap) { row.padding(.vertical, Grid.x2).frame(minHeight: Grid.touch + Grid.x2).contentShape(Rectangle()) }
                    .buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityAddTraits(.isButton)
            } else {
                row.padding(.vertical, Grid.x2).frame(minHeight: Grid.touch + Grid.x2)
            }
            Hairline()
        }
    }
}

public extension SettingRow where Trailing == EmptyView {
    init(_ title: String, detail: String? = nil, value: String? = nil, onTap: (() -> Void)? = nil) {
        self.init(title, detail: detail, value: value, onTap: onTap) { EmptyView() }
    }
}

/// A switch line; VoiceOver reads it as one switch.
public struct ToggleRow: View {
    let title: String, detail: String?
    @Binding var isOn: Bool
    @Environment(\.relayColors) private var c

    public init(_ title: String, isOn: Binding<Bool>, detail: String? = nil) { self.title = title; self._isOn = isOn; self.detail = detail }

    public var body: some View {
        VStack(spacing: 0) {
            Toggle(isOn: $isOn) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(tr(title)).relay(.body, c.ink).fixedSize(horizontal: false, vertical: true)
                    if let detail { Text(tr(detail)).relay(.bodySmall, c.inkMuted).fixedSize(horizontal: false, vertical: true) }
                }
            }
            // The switch thumb is always white, so the dark palette's cream ink would hide it.
            .tint(c.isDark ? c.edge : c.ink)
            .padding(.vertical, Grid.x2).frame(minHeight: Grid.touch + Grid.x2)
            // The whole row flips the switch: in tall rows the switch itself is a small target far from its label.
            .contentShape(Rectangle()).onTapGesture { isOn.toggle() }
            Hairline()
        }
    }
}
