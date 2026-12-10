import AppIntents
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
            .onOpenURL { model.handle($0) }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { model.tick(); capture.takeShared(model) }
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

/// "Add to Spillway" in Shortcuts and Siri: the text lands in the capture box, to be checked before filing.
struct AddToSpillwayIntent: AppIntent {
    static var title: LocalizedStringResource = "Add to Spillway"
    static var description = IntentDescription("Hands text to Spillway to sort into slips.")
    static var openAppWhenRun = true
    @Parameter(title: "What's on your mind") var text: String

    func perform() async throws -> some IntentResult {
        Shared.queue(text)
        return .result()
    }
}

struct SpillwayShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: AddToSpillwayIntent(), phrases: ["Add to \(.applicationName)", "Capture in \(.applicationName)"],
                    shortTitle: "Add to Spillway", systemImageName: "mic")
    }
}
