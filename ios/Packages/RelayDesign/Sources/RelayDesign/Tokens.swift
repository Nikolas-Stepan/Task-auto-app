import CoreText
import SwiftUI
import UIKit

/// Relay colour roles. Each status colour has exactly one meaning everywhere in the app:
///  - `signal`      attention that is not a problem: recording, "needs your authorisation", the capture key.
///                  Used as a FILL with `onSignal` text – never as text on paper (too little contrast).
///  - `completion`  done, and verified done. Nothing turns green on a claim alone.
///  - `delegation`  forwarded to the AI / owned by the AI.
///  - `exception`   a real problem: blocked, failed, refused. Never used for "late" or "overdue".
/// `rule` is for decorative separators only; anything interactive draws its boundary with `edge` (3:1 contrast).
public struct RelayColors: Equatable, Sendable {
    public var paper, paperRaised, paperSunken, ink, inkMuted, rule, edge, signal, onSignal, completion, delegation, exception: Color
    /// Text/icon colour on a `completion`, `delegation` or `exception` fill.
    public var onStatus: Color
    public var isDark: Bool
    public var highContrast = false

    public static let light = RelayColors(
        paper: Color(hex: 0xF1EDE3), paperRaised: Color(hex: 0xFFFDF9), paperSunken: Color(hex: 0xE7E2D5),
        ink: Color(hex: 0x222521), inkMuted: Color(hex: 0x55584F), rule: Color(hex: 0xC8C2B2), edge: Color(hex: 0x7A766B),
        signal: Color(hex: 0xEDB735), onSignal: Color(hex: 0x222521), completion: Color(hex: 0x38684C),
        delegation: Color(hex: 0x2956A3), exception: Color(hex: 0xB84639), onStatus: Color(hex: 0xFAF8F2), isDark: false)

    /// Charcoal rather than black; the status hues are lifted so they stay readable as text.
    public static let dark = RelayColors(
        paper: Color(hex: 0x161715), paperRaised: Color(hex: 0x242623), paperSunken: Color(hex: 0x0F100F),
        ink: Color(hex: 0xECE8DD), inkMuted: Color(hex: 0xA8A59B), rule: Color(hex: 0x3D3E39), edge: Color(hex: 0x8C897F),
        signal: Color(hex: 0xF0C04F), onSignal: Color(hex: 0x1C1D1B), completion: Color(hex: 0x7DBB95),
        delegation: Color(hex: 0x8FB0EC), exception: Color(hex: 0xEE9384), onStatus: Color(hex: 0x1C1D1B), isDark: true)

    /// Muted text becomes full ink and separators become visible edges.
    public var asHighContrast: RelayColors {
        var c = self
        c.inkMuted = ink; c.rule = edge; c.edge = ink; c.paperRaised = paper; c.paperSunken = paper; c.highContrast = true
        return c
    }

    /// The border of a slip or a control group.
    public var frame: Color { highContrast ? edge : rule }
}

public extension Color {
    init(hex: UInt32) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255, opacity: 1)
    }
}

/// A 4pt grid. Layout uses these steps only.
public enum Grid {
    public static let x1: CGFloat = 4, x2: CGFloat = 8, x3: CGFloat = 12, x4: CGFloat = 16, x5: CGFloat = 20, x6: CGFloat = 24
    public static let x8: CGFloat = 32, x10: CGFloat = 40, x12: CGFloat = 48, x16: CGFloat = 64
    /// Screen gutter.
    public static let gutter: CGFloat = 16
    /// Minimum interactive size.
    public static let touch: CGFloat = 48
}

/// Soft corners: slips are cards that sit above the page.
public enum Radii {
    public static let slip: CGFloat = 20, control: CGFloat = 14, tag: CGFloat = 7
}

public extension View {
    /// A raised card: soft corners and a shadow that lifts it off the page. High contrast draws a firm border instead.
    func relayCard(_ c: RelayColors, radius: CGFloat = Radii.slip) -> some View {
        background(c.paperRaised, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(c.highContrast ? c.edge : c.rule.opacity(c.isDark ? 0.9 : 0.45), lineWidth: 1) }
            .compositingGroup()
            .shadow(color: .black.opacity(c.highContrast ? 0 : c.isDark ? 0.35 : 0.07), radius: 14, x: 0, y: 6)
    }
}

/// Buttons sink a little under the finger and spring back.
public struct PressStyle: ButtonStyle {
    public init() {}
    public func makeBody(configuration: Configuration) -> some View {
        configuration.label.scaleEffect(configuration.isPressed ? 0.95 : 1).opacity(configuration.isPressed ? 0.85 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.6), value: configuration.isPressed)
    }
}

/// Display = Space Grotesk, body = Inter, metadata (references, timestamps, field labels) = IBM Plex Mono.
/// Every style scales with Dynamic Type.
public struct RelayTextStyle {
    let file: String, size: CGFloat, em: CGFloat, relativeTo: Font.TextStyle, fallback: Font.Weight, monospaced: Bool

    public static let timer = RelayTextStyle(file: "plex_mono_medium", size: 64, em: -0.02, relativeTo: .largeTitle, fallback: .medium, monospaced: true)
    public static let display = RelayTextStyle(file: "space_grotesk_bold", size: 38, em: -0.02, relativeTo: .largeTitle, fallback: .bold, monospaced: false)
    public static let headline = RelayTextStyle(file: "space_grotesk_bold", size: 24, em: 0, relativeTo: .title, fallback: .bold, monospaced: false)
    public static let title = RelayTextStyle(file: "space_grotesk_medium", size: 18, em: 0, relativeTo: .headline, fallback: .medium, monospaced: false)
    public static let body = RelayTextStyle(file: "inter_regular", size: 16, em: 0, relativeTo: .body, fallback: .regular, monospaced: false)
    public static let bodySmall = RelayTextStyle(file: "inter_regular", size: 14, em: 0, relativeTo: .subheadline, fallback: .regular, monospaced: false)
    public static let label = RelayTextStyle(file: "inter_semibold", size: 15, em: 0.01, relativeTo: .callout, fallback: .semibold, monospaced: false)
    public static let mono = RelayTextStyle(file: "plex_mono_regular", size: 13, em: 0, relativeTo: .footnote, fallback: .regular, monospaced: true)
    /// Uppercase field labels and reference numbers.
    public static let monoLabel = RelayTextStyle(file: "plex_mono_medium", size: 11, em: 0.08, relativeTo: .caption2, fallback: .medium, monospaced: true)
    public static let stamp = RelayTextStyle(file: "space_grotesk_bold", size: 18, em: 0.12, relativeTo: .headline, fallback: .bold, monospaced: false)

    public var font: Font {
        if let name = RelayFonts.names[file] { return .custom(name, size: size, relativeTo: relativeTo) }
        return .system(size: size, weight: fallback, design: monospaced ? .monospaced : .default)
    }
}

/// The bundled font files. Their PostScript names are read from the files themselves, so nothing is guessed.
public enum RelayFonts {
    static let names: [String: String] = {
        var out = [String: String]()
        for file in ["space_grotesk_bold", "space_grotesk_medium", "inter_regular", "inter_medium", "inter_semibold",
                     "plex_mono_regular", "plex_mono_medium", "plex_mono_semibold"] {
            guard let url = Bundle.module.url(forResource: file, withExtension: "ttf", subdirectory: "Fonts") else { continue }
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
            if let descriptors = CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [CTFontDescriptor], let first = descriptors.first,
               let name = CTFontDescriptorCopyAttribute(first, kCTFontNameAttribute) as? String {
                out[file] = name
            }
        }
        return out
    }()

    /// How many of the eight bundled faces loaded (for the launch self-check).
    public static var loadedCount: Int { names.count }
}

public extension View {
    /// Applies a Relay text style (font, tracking) and optionally a colour.
    @ViewBuilder func relay(_ style: RelayTextStyle, _ color: Color? = nil) -> some View {
        if let color { font(style.font).tracking(style.size * style.em).foregroundStyle(color) } else { font(style.font).tracking(style.size * style.em) }
    }
}

/// Optional haptics. The app decides whether they are on (Settings → Haptics); components only say what happened.
@MainActor
public enum RelayHaptics {
    public static var enabled = true
    /// A swipe crossed its threshold.
    public static func tick() { if enabled { UIImpactFeedbackGenerator(style: .light).impactOccurred() } }
    /// Something was committed: done, saved, approved.
    public static func confirm() { if enabled { UINotificationFeedbackGenerator().notificationOccurred(.success) } }
    /// Something was refused or could not happen.
    public static func reject() { if enabled { UINotificationFeedbackGenerator().notificationOccurred(.error) } }
}

private struct RelayColorsKey: EnvironmentKey { static let defaultValue = RelayColors.light }
private struct RelayReduceMotionKey: EnvironmentKey { static let defaultValue = false }

public extension EnvironmentValues {
    var relayColors: RelayColors {
        get { self[RelayColorsKey.self] }
        set { self[RelayColorsKey.self] = newValue }
    }
    /// True when either the system or the in-app setting asks for no motion.
    var relayReduceMotion: Bool {
        get { self[RelayReduceMotionKey.self] }
        set { self[RelayReduceMotionKey.self] = newValue }
    }
}

/// Motion is mechanical and short: things slide like paper and settle.
public enum RelayMotion {
    /// Paper leaving or returning to a stack.
    public static let slide = 0.22
    /// The confirmation stamp landing.
    public static let stamp = 0.26
    /// Small state changes (lamp, tag).
    public static let quick = 0.12
    /// Fast out, firm stop – like a carriage return. Nil when motion is reduced, so changes are instant.
    public static func spec(_ duration: Double, reduced: Bool) -> Animation? {
        reduced ? nil : .spring(response: duration * 1.7, dampingFraction: 0.8)
    }
}

/// Root of the Relay design system: resolves the palette from the system and in-app settings.
public struct RelayTheme<Content: View>: View {
    /// nil follows the system appearance.
    let dark: Bool?
    let highContrast: Bool, reduceMotion: Bool
    let content: Content
    @Environment(\.colorScheme) private var systemScheme
    @Environment(\.colorSchemeContrast) private var systemContrast
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion

    public init(dark: Bool? = nil, highContrast: Bool = false, reduceMotion: Bool = false, @ViewBuilder content: () -> Content) {
        self.dark = dark; self.highContrast = highContrast; self.reduceMotion = reduceMotion; self.content = content()
    }

    public var body: some View {
        let isDark = dark ?? (systemScheme == .dark)
        let base = isDark ? RelayColors.dark : RelayColors.light
        let colors = (highContrast || systemContrast == .increased) ? base.asHighContrast : base
        content
            .environment(\.relayColors, colors)
            .environment(\.relayReduceMotion, reduceMotion || systemReduceMotion)
            .foregroundStyle(colors.ink)
            .tint(colors.ink)
            .background(LinearGradient(colors: [colors.paper, colors.paperSunken], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
            .preferredColorScheme(dark.map { $0 ? .dark : .light })
    }
}
