import BackgroundTasks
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
            .environmentObject(model.dispatch)
            .onReceive(minute) { _ in model.tick() }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { model.tick() }
                if phase == .background {
                    model.models.unloadAll()
                    // Lets iOS wake the app now and then to record due reminders and re-plan the notices.
                    let request = BGAppRefreshTaskRequest(identifier: "app.spillway.ios.refresh")
                    request.earliestBeginDate = Date(timeIntervalSinceNow: 30 * 60)
                    try? BGTaskScheduler.shared.submit(request)
                }
            }
        }
        .backgroundTask(.appRefresh("app.spillway.ios.refresh")) { await model.tick() }
    }
}
