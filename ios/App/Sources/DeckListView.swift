// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI

struct DeckListView: View {
    @Environment(AppModel.self) private var model

    private enum Sheet: Identifiable {
        case stats, budget, options, add, login
        case deckOptions(DeckList.Row)

        var id: String {
            if case .deckOptions(let row) = self { return "deck-\(row.id)" }
            return String(describing: self)
        }
    }

    @State private var path: [Int64] = []
    @State private var sheet: Sheet?
    @State private var renaming: DeckList.Row?
    @State private var addsDeck = false
    @State private var deckName = ""

    var body: some View {
        let tr = model.tr
        NavigationStack(path: $path) {
            List {
                Section {
                    ForEach(model.deckList.rows) { row in
                        DeckRow(row: row) { path = [row.id] }
                            .contextMenu { menu(for: row) }
                            .swipeActions {
                                Button(tr.actionsOptions()) { sheet = .deckOptions(row) }.tint(.gray)
                            }
                    }
                } footer: {
                    Text(model.deckList.studiedToday)
                }
            }
            .overlay {
                // there is always a text once it was loaded
                if model.deckList.rows.isEmpty, !model.deckList.studiedToday.isEmpty {
                    ContentUnavailableView(tr.actionsDecks(), systemImage: "rectangle.stack")
                }
            }
            .refreshable { await model.sync() }
            .navigationTitle("Simple SRS")
            .toolbar { toolbar }
            .navigationDestination(for: Int64.self) { deck in
                StudyView(deck: deck)
            }
        }
        .sheet(item: $sheet, onDismiss: { Task { await model.refresh() } }) { sheet in
            switch sheet {
            case .stats: StatsView()
            case .budget: TimeBudgetView()
            case .options: OptionsView()
            case .add: NoteEditorView(note: nil)
            case .login: LoginView { Task { await model.sync() } }
            case .deckOptions(let row): DeckOptionsView(deck: row.id, name: row.name)
            }
        }
        .alert(tr.decksNewDeckName(), isPresented: $addsDeck) {
            TextField("", text: $deckName)
            Button(tr.actionsCancel(), role: .cancel) {}
            Button(tr.actionsAdd()) { changeDeck { try $0.addDeck(named: $1) } }
        }
        .alert(
            tr.actionsNewName(), isPresented: .init(presenting: $renaming), presenting: renaming
        ) { row in
            TextField("", text: $deckName)
            Button(tr.actionsCancel(), role: .cancel) {}
            Button(tr.actionsRename()) { changeDeck { try $0.rename(deck: row.id, to: $1) } }
        }
    }

    private func changeDeck(_ work: @escaping @Sendable (Backend, String) throws -> Void) {
        let name = deckName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        Task { await model.change { try work($0, name) } }
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        let tr = model.tr
        ToolbarItemGroup(placement: .topBarTrailing) {
            Button {
                if model.settings.account == nil {
                    sheet = .login
                } else {
                    Task { await model.sync() }
                }
            } label: {
                Label(tr.qtMiscSync(), systemImage: "arrow.triangle.2.circlepath")
                    .symbolEffect(.pulse, isActive: model.mediaSyncing)
            }
            Button {
                sheet = .add
            } label: {
                Label(tr.actionsAddNote(), systemImage: "plus")
            }
            Menu {
                Button(tr.statisticsTitle(), systemImage: "chart.bar") { sheet = .stats }
                Button(tr.qtMiscTimeBudgetMenu(), systemImage: "hourglass") { sheet = .budget }
                Button(tr.decksCreateDeck(), systemImage: "rectangle.stack.badge.plus") {
                    deckName = ""
                    addsDeck = true
                }
                if let label = model.undoLabel {
                    Button(
                        tr.undoUndoAction(val: label).withoutIsolation,
                        systemImage: "arrow.uturn.backward"
                    ) {
                        Task { await model.undo() }
                    }
                }
                Divider()
                Button(tr.actionsOptions(), systemImage: "gearshape") { sheet = .options }
            } label: {
                Label(tr.studyingMore(), systemImage: "ellipsis.circle")
            }
        }
    }

    @ViewBuilder private func menu(for row: DeckList.Row) -> some View {
        let tr = model.tr
        if !row.filtered {
            Button(tr.actionsOptions(), systemImage: "slider.horizontal.3") {
                sheet = .deckOptions(row)
            }
            Button(tr.qtMiscTimeBudgetMenu(), systemImage: "hourglass") { sheet = .budget }
        }
        Button(tr.actionsRename(), systemImage: "pencil") {
            deckName = row.fullName
            renaming = row
        }
        Button(tr.actionsDelete(), systemImage: "trash", role: .destructive) {
            // a filtered deck only borrows its cards
            let text =
                row.filtered
                ? tr.studyingDeletingThisDeckFromTheDeck()
                : tr.iosDeleteDeckConfirm(deck: row.fullName).withoutIsolation
            model.confirm(text, action: tr.actionsDelete(), destructive: true) {
                Task { await model.change { try $0.delete(deck: row.id) } }
            }
        }
    }
}

private struct DeckRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize
    let row: DeckList.Row
    let open: () -> Void

    var body: some View {
        HStack(spacing: 4) {
            Button {
                Task { await model.change { try $0.setCollapsed(!row.collapsed, deck: row.id) } }
            } label: {
                Image(systemName: "chevron.right")
                    .rotationEffect(.degrees(row.collapsed ? 0 : 90))
                    .frame(width: 28, height: 32)
                    .contentShape(.rect)
            }
            .foregroundStyle(.secondary)
            .opacity(row.hasSubdecks ? 1 : 0)
            .disabled(!row.hasSubdecks)
            .accessibilityHidden(!row.hasSubdecks)
            .accessibilityLabel(
                row.collapsed ? model.tr.browsingSidebarExpand() : model.tr.browsingSidebarCollapse())

            Button(action: open) {
                HStack {
                    Text(row.name)
                        .foregroundStyle(row.filtered ? Color.accentColor : .primary)
                    Spacer(minLength: 12)
                    status
                }
                .frame(minHeight: 32)
                .contentShape(.rect)
            }
            .accessibilityIdentifier("deck-\(row.fullName)")
        }
        .buttonStyle(.plain)
        .padding(.leading, CGFloat(row.level) * 18)
    }

    @ViewBuilder private var status: some View {
        switch row.status {
        case .budget(let text, let left):
            Text(text)
                .monospacedDigit()
                .fontWeight(left ? .semibold : .regular)
                .foregroundStyle(left ? Color.accentColor : .secondary)
        case .counts(let new, let learning, let review):
            CountsView(new: new, learning: learning, review: review)
        case .inParentBudget:
            EmptyView()
        }
    }
}

/// The numbers of new, learning and review cards.
struct CountsView: View {
    @Environment(AppModel.self) private var model
    let new: Int
    let learning: Int
    let review: Int
    /// The one the current card is from.
    var underlined: Int?

    var body: some View {
        HStack(spacing: 10) {
            count(new, .blue, 0)
            count(learning, .red, 1)
            count(review, .green, 2)
        }
        .monospacedDigit()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(
            "\(model.tr.actionsNew()) \(new), \(model.tr.decksLearnHeader()) \(learning), \(model.tr.decksReviewHeader()) \(review)")
    }

    private func count(_ value: Int, _ color: Color, _ index: Int) -> some View {
        Text(value, format: .number.grouping(.never))
            .underline(underlined == index)
            .foregroundStyle(value == 0 ? AnyShapeStyle(.tertiary) : AnyShapeStyle(color))
    }
}
