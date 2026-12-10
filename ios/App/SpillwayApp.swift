import RelayDesign
import SpillwayCore
import SwiftUI

@main
struct SpillwayApp: App {
    @StateObject private var model = AppModel()
    @StateObject private var capture = CaptureModel()
    @Environment(\.scenePhase) private var scenePhase
    /// Keeps "in 5 min" wording and the Desk's sections current while the app is open.
    private let minute = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    var body: some Scene {
        WindowGroup {
            let s = model.settings
            RelayTheme(dark: s.theme == .DARK ? true : s.theme == .LIGHT ? false : nil, highContrast: s.highContrast, reduceMotion: s.reduceMotion) {
                Shell()
            }
            .environmentObject(model)
            .environmentObject(capture)
            .onReceive(minute) { _ in model.refresh() }
            .onChange(of: scenePhase) { _, phase in if phase == .active { model.refresh() } }
        }
    }
}
