import RelayDesign
import SpillwayCore
import SwiftUI

@main
struct SpillwayApp: App {
    var body: some Scene {
        WindowGroup {
            RelayTheme { ComponentGallery() }
        }
    }
}

/// Temporary first screen: every design component once, so CI compiles and screenshots them.
struct ComponentGallery: View {
    @State private var on = true
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Grid.x3) {
                Text("\(SpillwayCore.name) for iPhone").relay(.display).accessibilityLabel("Spillway for iPhone")
                MonoText("fonts loaded: \(RelayFonts.loadedCount)/8")
                SectionHeader("Desk", count: 2)
                DispatchSlip("Task · Call", ref: refNumber("T", "t1"), tone: .signal, onTap: {}) {
                    StatusTag("Needs you", .signal)
                } content: {
                    SlipTitle("Call Mum about Sunday")
                    FieldRow("Due", "Today 18:00", origin: .stated)
                    FieldRow("Reminds", "Every 30 min", origin: .suggested)
                } stub: {
                    SlipActions {
                        RelayButton("Done", kind: .confirm, icon: "checkmark") {}
                        RelayButton("Later", kind: .secondary) {}
                        RelayButton("Hand to AI", kind: .delegate) {}
                        RelayButton("Drop", kind: .destructive) {}
                    }
                }
                ConfirmationStamp("Done")
                Notice("Speech recognition is off. You can type instead.", tone: .exception, title: "Blocked")
                EmptyState("Nothing on the desk", "Say or type what is on your mind.") { RelayButton("Capture", kind: .signal) {} }
                ToggleRow("Haptics", isOn: $on, detail: "A tap when a slip is filed")
                SettingRow("Waking hours", value: "08:00–22:00", onTap: {})
                EvidenceLine("Event created · id 42")
                HStack { ForEach([Tone.neutral, .signal, .completion, .delegation, .exception, .deferred], id: \.self) { ToneGlyph($0) } }
            }
            .padding(Grid.gutter)
        }
    }
}
