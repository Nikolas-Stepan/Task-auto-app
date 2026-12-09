import SwiftUI
import SpillwayCore

@main
struct SpillwayApp: App {
    var body: some Scene {
        WindowGroup {
            Text("\(SpillwayCore.name) for iPhone")
                .font(.title)
                .accessibilityLabel("Spillway for iPhone")
        }
    }
}
