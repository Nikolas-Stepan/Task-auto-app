import RelayDesign
import SpillwayCore
import SwiftUI

struct SearchScreen: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c
    @FocusState private var focused: Bool
    @State private var query = ""
    @State private var history: [TaskItem] = []

    private var matches: [TaskItem] {
        let terms = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        return history.filter { item in
            if item.occurrence.status.isTerminal && item.occurrence.status != .DONE { return false }
            let task = item.task
            var fields = [task.title, task.notes ?? "", task.purchase?.value.merchant ?? ""]
            fields += task.people.map(\.value)
            fields += task.checklist.map(\.text)
            let text = fields.joined(separator: " ")
            return terms.allSatisfy { text.localizedStandardContains($0) }
        }.sorted {
            ($0.occurrence.completedAt ?? $0.task.createdAt) > ($1.occurrence.completedAt ?? $1.task.createdAt)
        }
    }

    var body: some View {
        let results = matches
        VStack(spacing: 0) {
            BackBar("Search")
            HStack {
                Image(systemName: "magnifyingglass").accessibilityHidden(true)
                TextField(tr("Search tasks, notes and lists"), text: $query)
                    .focused($focused).autocorrectionDisabled().submitLabel(.search)
                if !query.isEmpty {
                    RelayIconButton("xmark.circle", "Clear") { query = ""; focused = true }
                }
            }
            .foregroundStyle(c.ink).padding(.horizontal, Grid.x3).frame(minHeight: Grid.touch)
            .background(c.paperRaised, in: RoundedRectangle(cornerRadius: Radii.control))
            .padding(Grid.gutter).frame(maxWidth: 720)
            SlipPage {
                if results.isEmpty { MonoText("No matches") }
                section("Open", results.filter { !$0.occurrence.status.isTerminal })
                section("Filed", results.filter { $0.occurrence.status == .DONE })
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .onAppear {
            history = (try? model.tasks.items(includeHistory: true)) ?? model.items
            if query.isEmpty { focused = true }
        }
    }

    @ViewBuilder private func section(_ title: String, _ list: [TaskItem]) -> some View {
        if !list.isEmpty {
            SectionHeader(title, count: list.count)
            ForEach(list) { item in
                DispatchSlip("Dispatch slip", ref: item.ref, onTap: { model.open(.occurrence(item.id)) }) {
                    SlipTitle(item.task.title)
                    if let notes = item.task.notes, !notes.isEmpty {
                        Text(verbatim: notes).relay(.bodySmall, c.inkMuted).lineLimit(2)
                    }
                    if !item.task.checklist.isEmpty {
                        Text(verbatim: item.task.checklist.map(\.text).joined(separator: ", ")).relay(.bodySmall, c.inkMuted).lineLimit(2)
                    }
                }
            }
        }
    }
}
