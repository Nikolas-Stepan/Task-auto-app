import AppIntents
import SpillwayCore
import SwiftUI
import WidgetKit

/// Marks a slip done from the widget, without opening the app.
// shortcut: a notice already handed to iOS for this slip still arrives until the app next runs and re-plans;
// share the notification planner with this extension if that turns out to bother people.
struct DoneIntent: AppIntent {
    static var title: LocalizedStringResource = "Mark slip done"
    @Parameter(title: "Slip") var id: String

    init() {}
    init(id: String) { self.id = id }

    func perform() async throws -> some IntentResult {
        let settings = SettingsStore(UserDefaultsStore(suite: Shared.group))
        let repo = TaskRepository(SQLiteTaskStore(try RowStore(path: Shared.databasePath())), settings)
        _ = try repo.act(id, .done)
        DeskSnapshot.build(try repo.items(), now: .now(), zone: .systemDefault).save()
        return .result()
    }
}

struct DeskEntry: TimelineEntry {
    let date: Date
    let desk: DeskSnapshot
}

struct DeskProvider: TimelineProvider {
    func placeholder(in context: Context) -> DeskEntry {
        DeskEntry(date: Date(), desk: DeskSnapshot(rows: [.init(id: "1", title: "Call the dentist", meta: "Due today")], open: 1))
    }
    func getSnapshot(in context: Context, completion: @escaping (DeskEntry) -> Void) { completion(DeskEntry(date: Date(), desk: .load())) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<DeskEntry>) -> Void) {
        // The app redraws the widgets whenever slips change; the hourly refresh only keeps "due" wording current.
        completion(Timeline(entries: [DeskEntry(date: Date(), desk: .load())], policy: .after(Date().addingTimeInterval(3600))))
    }
}

private let paper = Color(red: 0.95, green: 0.94, blue: 0.91), ink = Color(red: 0.13, green: 0.14, blue: 0.13)
private let signal = Color(red: 0.93, green: 0.71, blue: 0.20), done = Color(red: 0.22, green: 0.43, blue: 0.31)

private func label(_ text: String) -> some View {
    Text(text.uppercased()).font(.system(size: 11, weight: .medium, design: .monospaced)).foregroundStyle(ink.opacity(0.7))
}

private struct DoneButton: View {
    let row: DeskSnapshot.Row
    var body: some View {
        Button(intent: DoneIntent(id: row.id)) {
            Image(systemName: "checkmark").font(.system(size: 15, weight: .bold)).foregroundStyle(.white)
                .frame(width: 36, height: 36).background(done, in: RoundedRectangle(cornerRadius: 4))
        }
        .buttonStyle(.plain).accessibilityLabel("Mark \(row.title) done")
    }
}

/// The capture key: one tap opens Spillway ready to take a thought.
struct CaptureWidgetView: View {
    let entry: DeskEntry
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            label("Spillway")
            Spacer(minLength: 0)
            Image(systemName: "mic.fill").font(.system(size: 26, weight: .semibold)).foregroundStyle(ink)
                .frame(maxWidth: .infinity, minHeight: 56).background(signal, in: RoundedRectangle(cornerRadius: 4))
            Text(entry.desk.open == 0 ? "Desk is clear" : "\(entry.desk.open) on the desk").font(.system(size: 13, weight: .medium)).foregroundStyle(ink)
        }
        .widgetURL(URL(string: "spillway://capture"))
        .containerBackground(paper, for: .widget)
        .accessibilityElement(children: .ignore).accessibilityLabel("Capture a thought in Spillway. \(entry.desk.open) on the desk.")
    }
}

/// The most pressing slip, answerable in place.
struct NextSlipView: View {
    let entry: DeskEntry
    var body: some View {
        Group {
            if let row = entry.desk.rows.first {
                VStack(alignment: .leading, spacing: 6) {
                    label("Next slip")
                    Text(row.title).font(.system(size: 17, weight: .semibold)).foregroundStyle(ink).lineLimit(2)
                    Text(row.meta).font(.system(size: 13)).foregroundStyle(ink.opacity(0.75)).lineLimit(1)
                    Spacer(minLength: 0)
                    HStack {
                        DoneButton(row: row)
                        Spacer()
                        if entry.desk.open > 1 { label("+\(entry.desk.open - 1) more") }
                    }
                }
                .widgetURL(URL(string: "spillway://slip/\(row.id)"))
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    label("Next slip")
                    Text("Desk is clear").font(.system(size: 17, weight: .semibold)).foregroundStyle(ink)
                    Text("Tap to capture a thought.").font(.system(size: 13)).foregroundStyle(ink.opacity(0.75))
                    Spacer(minLength: 0)
                }
                .widgetURL(URL(string: "spillway://capture"))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .containerBackground(paper, for: .widget)
    }
}

/// The Desk as a short list.
struct DeskListView: View {
    let entry: DeskEntry
    @Environment(\.widgetFamily) private var family
    var body: some View {
        let rows = entry.desk.rows.prefix(family == .systemLarge ? 6 : 2)
        VStack(alignment: .leading, spacing: 8) {
            HStack { label("Desk"); Spacer(); label("\(entry.desk.open) open") }
            if rows.isEmpty {
                Text("Desk is clear").font(.system(size: 17, weight: .semibold)).foregroundStyle(ink)
            }
            ForEach(rows) { row in
                HStack(spacing: 10) {
                    DoneButton(row: row)
                    Link(destination: URL(string: "spillway://slip/\(row.id)")!) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.title).font(.system(size: 15, weight: .semibold)).foregroundStyle(ink).lineLimit(1)
                            Text(row.meta).font(.system(size: 12)).foregroundStyle(ink.opacity(0.75)).lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .containerBackground(paper, for: .widget)
    }
}

struct CaptureWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "capture", provider: DeskProvider()) { CaptureWidgetView(entry: $0) }
            .configurationDisplayName("Capture").description("One tap to say or type a thought.").supportedFamilies([.systemSmall])
    }
}

struct NextSlipWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "next", provider: DeskProvider()) { NextSlipView(entry: $0) }
            .configurationDisplayName("Next slip").description("The most pressing slip, with a Done button.").supportedFamilies([.systemSmall, .systemMedium])
    }
}

struct DeskWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "desk", provider: DeskProvider()) { DeskListView(entry: $0) }
            .configurationDisplayName("Desk").description("What is waiting, with Done buttons.").supportedFamilies([.systemMedium, .systemLarge])
    }
}

@main
struct SpillwayWidgets: WidgetBundle {
    var body: some Widget {
        CaptureWidget()
        NextSlipWidget()
        DeskWidget()
    }
}
