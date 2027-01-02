// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI

/// The daily time of each deck, and the settings that go with it.
struct TimeBudgetView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    @State private var settings = TimeBudgetSettings()
    @State private var setup = StudySetup()
    @State private var limits: [DeckNewLimit] = []
    @State private var loaded = false
    @State private var expanded: Set<String> = []
    @State private var showsAdvanced = false

    var body: some View {
        let tr = model.tr
        NavigationStack {
            Form {
                Section {
                    ForEach(shownDecks) { limit in
                        NavigationLink {
                            DeckBudgetView(
                                deck: limit.deck, budget: budget(limit.deck), settings: settings,
                                limits: $limits)
                        } label: {
                            row(limit.deck)
                        }
                    }
                } header: {
                    Text(tr.qtMiscTimeBudgetMinutes())
                }
                Section {
                    DisclosureGroup(
                        showsAdvanced
                            ? tr.qtMiscTimeBudgetHideAdvanced() : tr.qtMiscTimeBudgetShowAdvanced(),
                        isExpanded: $showsAdvanced
                    ) {
                        SharedSettings(settings: $settings)
                    }
                    .accessibilityIdentifier("advanced")
                } footer: {
                    if showsAdvanced { Text(tr.qtMiscTimeBudgetAdvancedIntro()) }
                }
            }
            .navigationTitle(tr.qtMiscTimeBudgetTitle())
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(tr.actionsCancel()) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(tr.actionsSave(), action: save).disabled(!loaded)
                }
            }
        }
        .interactiveDismissDisabled()
        .task { await load() }
    }

    private var shownDecks: [DeckNewLimit] {
        limits.filter { $0.deck.parentNames.allSatisfy(expanded.contains) }
    }

    private func hasSubdecks(_ deck: Backend.DeckName) -> Bool {
        limits.contains { $0.deck.name.hasPrefix(deck.name + "::") }
    }

    /// What a deck uses. One that was never changed follows the default, and
    /// goes on doing so, as nothing is stored for it.
    private func current(_ deck: Backend.DeckName) -> DeckBudget {
        settings.decks[deck.id]
            ?? DeckBudget(
                enabled: deck.level == 0 && setup.defaultMinutes != nil,
                minutes: setup.defaultMinutes ?? TimeBudgetSettings.defaultMinutes)
    }

    private func budget(_ deck: Backend.DeckName) -> Binding<DeckBudget> {
        Binding(
            get: { current(deck) },
            set: { if $0 != current(deck) { settings.decks[deck.id] = $0 } })
    }

    private func row(_ deck: Backend.DeckName) -> some View {
        let value = current(deck)
        return HStack(spacing: 8) {
            Button {
                withAnimation {
                    if expanded.remove(deck.name) == nil { expanded.insert(deck.name) }
                }
            } label: {
                Image(systemName: "chevron.right")
                    .rotationEffect(.degrees(expanded.contains(deck.name) ? 90 : 0))
                    .frame(width: 24, height: 30)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .foregroundStyle(.secondary)
            .opacity(hasSubdecks(deck) ? 1 : 0)
            .disabled(!hasSubdecks(deck))
            .accessibilityHidden(!hasSubdecks(deck))
            .accessibilityLabel(
                model.tr.qtMiscTimeBudgetToggleSubdecks(deck: deck.basename).withoutIsolation)
            Text(deck.basename)
            Spacer()
            if value.enabled {
                Text(minutes(value)).foregroundStyle(.secondary).monospacedDigit()
            }
        }
        .padding(.leading, CGFloat(deck.level) * 16)
    }

    private func minutes(_ budget: DeckBudget) -> String {
        guard let range = budget.overrides.minutesRange, range.lowerBound != range.upperBound else {
            let minutes = budget.overrides.minutesRange?.lowerBound ?? budget.minutes
            return BudgetStatus.remaining(secs: minutes * 60, model.tr)
        }
        let text = model.tr.qtMiscTimeBudgetMinutesRange(
            min: String(range.lowerBound), max: String(range.upperBound)).withoutIsolation
        return model.tr.qtMiscTimeBudgetMinutesLeft(minutes: text).withoutIsolation
    }

    private func load() async {
        guard !loaded else { return }
        do {
            (settings, setup, limits) = try await model.core.background {
                (try $0.timeBudgetSettings(), try $0.studySetup(), try $0.newCardLimits())
            }
            loaded = true
        } catch {
            model.show(error)
        }
    }

    private func save() {
        let problem =
            settings.problem()
            ?? limits.lazy.compactMap { limit in
                settings.problem(with: current(limit.deck).overrides)
            }.first
        if let problem {
            return model.show(problem.message(model.tr))
        }
        let saved = settings
        Task {
            if await model.change({ try $0.save(saved) }) != nil { dismiss() }
        }
    }
}

/// A number that can be typed, and is kept within its bounds.
private struct NumberRow: View {
    let title: String
    @Binding var value: Int
    let range: ClosedRange<Int>
    @FocusState private var focused: Bool

    var body: some View {
        LabeledContent(title) {
            HStack(spacing: 12) {
                TextField(title, value: $value, format: .number.grouping(.never))
                    .keyboardType(.numberPad)
                    .multilineTextAlignment(.trailing)
                    .focused($focused)
                    .frame(minWidth: 44, maxWidth: 72)
                    .accessibilityLabel(title)
                Stepper(title, value: $value, in: range).labelsHidden()
            }
        }
        .onChange(of: value) { _, new in
            value = min(max(new, range.lowerBound), range.upperBound)
        }
    }
}

/// A limit on a card's reviews. The field shows ∞ while it is empty, which is
/// no limit.
private struct ReviewCapRow: View {
    let title: String
    @Binding var cap: Int

    private var number: Binding<Int?> {
        Binding(
            get: { cap < TimeBudgetSettings.noReviewCap ? cap : nil },
            set: { cap = min(max($0 ?? TimeBudgetSettings.noReviewCap, 1), TimeBudgetSettings.noReviewCap) })
    }

    var body: some View {
        LabeledContent(title) {
            TextField(
                title, value: number, format: .number.grouping(.never),
                prompt: Text(verbatim: "∞").foregroundStyle(.primary)
            )
            .keyboardType(.numberPad)
            .multilineTextAlignment(.trailing)
            .frame(minWidth: 44, maxWidth: 72)
            .accessibilityLabel(title)
        }
    }
}

private struct SharedSettings: View {
    @Environment(AppModel.self) private var model
    @Binding var settings: TimeBudgetSettings

    var body: some View {
        let tr = model.tr
        Helped(tr.qtMiscTimeBudgetHelpMaxReviews()) {
            ReviewCapRow(title: tr.qtMiscTimeBudgetMaxReviews(), cap: $settings.maxPassesPerCard)
        }
        Helped(tr.qtMiscTimeBudgetHelpMinDr()) {
            NumberRow(title: tr.qtMiscTimeBudgetMinDr(), value: $settings.minDR, range: 0...100)
        }
        Helped(tr.qtMiscTimeBudgetHelpMaxDr()) {
            NumberRow(title: tr.qtMiscTimeBudgetMaxDr(), value: $settings.maxDR, range: 0...100)
        }
        Helped(tr.qtMiscTimeBudgetHelpIdealMin()) {
            NumberRow(title: tr.qtMiscTimeBudgetIdealMin(), value: $settings.idealMin, range: 0...100)
        }
        Helped(tr.qtMiscTimeBudgetHelpIdealMax()) {
            NumberRow(title: tr.qtMiscTimeBudgetIdealMax(), value: $settings.idealMax, range: 0...100)
        }
        Helped(tr.qtMiscTimeBudgetOrderHelp()) {
            OrderEditor(title: tr.qtMiscTimeBudgetDefaultOrder(), order: $settings.order)
                .disabled(settings.newThenByRecall)
        }
        Helped(tr.qtMiscTimeBudgetNewThenByRecallHelp()) {
            Toggle(tr.qtMiscTimeBudgetNewThenByRecall(), isOn: $settings.newThenByRecall)
        }
    }
}

/// A setting with what it does below it.
private struct Helped<Content: View>: View {
    let help: String
    @ViewBuilder let content: Content

    init(_ help: String, @ViewBuilder content: () -> Content) {
        self.help = help
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            content
            Text(help).font(.caption).foregroundStyle(.secondary)
        }
    }
}

private struct OrderEditor: View {
    @Environment(AppModel.self) private var model
    let title: String
    @Binding var order: [CardGroup]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
            ForEach(Array(order.enumerated()), id: \.element) { index, group in
                HStack {
                    Text("\(index + 1).").foregroundStyle(.secondary).monospacedDigit()
                    Text(group.label(model.tr))
                    Spacer()
                    Button {
                        withAnimation { order.swapAt(index, index - 1) }
                    } label: {
                        Image(systemName: "arrow.up").frame(width: 36, height: 32)
                    }
                    .disabled(index == 0)
                    .accessibilityLabel("\(group.label(model.tr)) ↑")
                    Button {
                        withAnimation { order.swapAt(index, index + 1) }
                    } label: {
                        Image(systemName: "arrow.down").frame(width: 36, height: 32)
                    }
                    .disabled(index == order.count - 1)
                    .accessibilityLabel("\(group.label(model.tr)) ↓")
                }
                .buttonStyle(.borderless)
            }
        }
    }
}

/// One deck's time, limit of new cards, and overrides.
private struct DeckBudgetView: View {
    @Environment(AppModel.self) private var model
    let deck: Backend.DeckName
    @Binding var budget: DeckBudget
    let settings: TimeBudgetSettings
    @Binding var limits: [DeckNewLimit]

    var body: some View {
        let tr = model.tr
        Form {
            Section {
                Toggle(tr.qtMiscTimeBudgetEnabled(), isOn: $budget.enabled)
                    .accessibilityIdentifier("budget-enabled")
                if budget.enabled && budget.overrides.weekdayMinutes == nil {
                    NumberRow(
                        title: tr.qtMiscTimeBudgetMinutes(), value: $budget.minutes,
                        range: 1...TimeBudgetSettings.maxMinutes)
                }
            }
            if let index = limits.firstIndex(where: { $0.id == deck.id }) {
                NewLimitSection(limits: $limits, index: index)
            }
            if budget.enabled {
                Section {
                    weekdays
                } footer: {
                    Text(tr.qtMiscTimeBudgetHelpWeekdayMinutes())
                }
                Section {
                    override(tr.qtMiscTimeBudgetMaxReviews(), \.maxPassesPerCard, settings.maxPassesPerCard) {
                        ReviewCapRow(title: tr.qtMiscTimeBudgetMaxReviews(), cap: $0)
                    }
                    number(tr.qtMiscTimeBudgetMinDr(), \.minDR, settings.minDR, 0...100)
                    number(tr.qtMiscTimeBudgetMaxDr(), \.maxDR, settings.maxDR, 0...100)
                    number(tr.qtMiscTimeBudgetIdealMin(), \.idealMin, settings.idealMin, 0...100)
                    number(tr.qtMiscTimeBudgetIdealMax(), \.idealMax, settings.idealMax, 0...100)
                    override(tr.qtMiscTimeBudgetOrder(), \.order, settings.order) {
                        OrderEditor(title: tr.qtMiscTimeBudgetOrder(), order: $0)
                    }
                } header: {
                    Text(tr.qtMiscTimeBudgetOverrides())
                } footer: {
                    Text(tr.qtMiscTimeBudgetOverridesIntro())
                }
            }
        }
        .navigationTitle(deck.basename)
        .scrollDismissesKeyboard(.interactively)
    }

    /// A setting that follows the shared one until it is switched on.
    @ViewBuilder private func override<Value, Editor: View>(
        _ title: String, _ key: WritableKeyPath<DeckOverrides, Value?>, _ shared: Value,
        @ViewBuilder editor: (Binding<Value>) -> Editor
    ) -> some View {
        Toggle(
            title,
            isOn: Binding(
                get: { budget.overrides[keyPath: key] != nil },
                set: { budget.overrides[keyPath: key] = $0 ? shared : nil }))
        if let value = budget.overrides[keyPath: key] {
            editor(
                Binding(
                    get: { budget.overrides[keyPath: key] ?? value },
                    set: { budget.overrides[keyPath: key] = $0 }))
        }
    }

    private func number(
        _ title: String, _ key: WritableKeyPath<DeckOverrides, Int?>, _ shared: Int,
        _ range: ClosedRange<Int>
    ) -> some View {
        override(title, key, shared) { NumberRow(title: title, value: $0, range: range) }
    }

    @ViewBuilder private var weekdays: some View {
        Toggle(
            model.tr.qtMiscTimeBudgetWeekdayMinutes(),
            isOn: Binding(
                get: { budget.overrides.weekdayMinutes != nil },
                set: {
                    budget.overrides.weekdayMinutes =
                        $0 ? Array(repeating: budget.minutes, count: 7) : nil
                }))
        if let days = budget.overrides.weekdayMinutes {
            ForEach(days.indices, id: \.self) { day in
                NumberRow(
                    title: Self.weekday(day),
                    value: Binding(
                        get: { budget.overrides.weekdayMinutes?[day] ?? 0 },
                        set: { budget.overrides.weekdayMinutes?[day] = $0 }),
                    range: 0...TimeBudgetSettings.maxMinutes)
            }
        }
    }

    /// The name of a day, where 0 is Monday.
    private static func weekday(_ day: Int) -> String {
        let names = Calendar.current.standaloneWeekdaySymbols
        return names[(day + 1) % names.count]
    }
}

/// The deck's limit of new cards, which is saved right away.
private struct NewLimitSection: View {
    @Environment(AppModel.self) private var model
    @Binding var limits: [DeckNewLimit]
    let index: Int

    var body: some View {
        let tr = model.tr
        let limit = limits[index]
        Section {
            Toggle(
                tr.qtMiscTimeBudgetNewLimitUsePreset(limit: String(limit.preset)).withoutIsolation,
                isOn: Binding(
                    get: { limits[index].own == nil },
                    set: { save($0 ? nil : limit.preset) }))
            if limit.own != nil {
                NumberRow(
                    title: tr.qtMiscTimeBudgetNewLimit(),
                    value: Binding(get: { limits[index].own ?? 0 }, set: { save($0) }),
                    range: 0...TimeBudgetSettings.maxNewPerDay)
            }
        } header: {
            Text(tr.qtMiscTimeBudgetNewLimit())
        } footer: {
            VStack(alignment: .leading) {
                ForEach(notes(limit), id: \.self) { Text($0) }
            }
        }
    }

    private func notes(_ limit: DeckNewLimit) -> [String] {
        let tr = model.tr
        var notes: [String] = []
        if let today = limit.today {
            notes.append(tr.qtMiscTimeBudgetNewLimitToday(limit: String(today)))
        }
        if let parent = limit.cappingParent(in: limits) {
            notes.append(
                tr.qtMiscTimeBudgetNewLimitCapped(
                    limit: String(parent.limit), deck: parent.deck.name))
        }
        return notes.map(\.withoutIsolation)
    }

    private func save(_ limit: Int?) {
        let limit = limit.map { min(max($0, 0), TimeBudgetSettings.maxNewPerDay) }
        guard limits[index].own != limit else { return }
        limits[index].own = limit
        let id = limits[index].id
        Task { await model.change { try $0.setNewCardLimit(deck: id, to: limit) } }
    }
}
