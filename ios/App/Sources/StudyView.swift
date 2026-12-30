// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI

/// Studying a deck, and what is shown once it is finished.
struct StudyView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    let deck: Int64
    @State private var reviewer: Reviewer?

    var body: some View {
        ZStack {
            if let reviewer {
                ReviewerView(reviewer: reviewer, deck: deck)
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard reviewer == nil else { return }
            let reviewer = Reviewer(
                model: model, deck: deck, theme: PageTheme(night: colorScheme == .dark))
            self.reviewer = reviewer
            Task { await reviewer.start() }
        }
        .onDisappear {
            reviewer?.stop()
            Task { await model.refresh() }
        }
        .onChange(of: colorScheme) { _, scheme in
            reviewer?.setTheme(PageTheme(night: scheme == .dark))
        }
    }
}

private struct ReviewerView: View {
    @Environment(AppModel.self) private var model

    private enum Sheet: Identifiable {
        case edit(Int64), info(Int64), deckOptions(String), more

        var id: String { String(describing: self) }
    }

    let reviewer: Reviewer
    let deck: Int64
    @State private var sheet: Sheet?

    var body: some View {
        // the page is kept, so an undo from the end doesn't have to load it
        WebPageView(page: reviewer.page)
            .opacity(reviewer.finished || reviewer.card == nil ? 0 : 1)
            .overlay {
                if reviewer.finished {
                    CongratsView { command in finishedCommand(command) }
                } else if reviewer.card == nil {
                    // RWKV may have to go through the review log first
                    ProgressView()
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if !reviewer.finished, reviewer.card != nil {
                    AnswerBar(reviewer: reviewer)
                }
            }
            .overlay(alignment: .top) {
                if let notice = reviewer.notice {
                    Text(notice)
                        .font(.subheadline)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.regularMaterial, in: .capsule)
                        .padding(.top, 8)
                        .transition(.opacity)
                }
            }
            .animation(.default, value: reviewer.notice)
            .toolbar { toolbar }
            .sheet(item: $sheet) { sheet in
                switch sheet {
                case .edit(let note):
                    NoteEditorView(note: note) { Task { await reviewer.next() } }
                case .info(let card):
                    CardInfoView(card: card)
                case .deckOptions(let name):
                    DeckOptionsView(deck: deck, name: name)
                        .onDisappear { Task { await reviewer.next() } }
                case .more:
                    StudyMoreView { new, reviews in
                        Task {
                            await reviewer.change { try $0.extendToday(new: new, reviews: reviews) }
                        }
                    }
                }
            }
    }

    private func finishedCommand(_ command: String) {
        let deck = deck
        Task {
            switch command {
            case "unbury": await reviewer.change { try $0.unbury(deck: deck) }
            case "continueTimeBudget": await reviewer.change { try $0.continueTimeBudget() }
            case "customStudy": sheet = .more
            // cards in learning became due while it was open
            case "due": await reviewer.next()
            default: break
            }
        }
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        let tr = model.tr
        ToolbarItem(placement: .principal) {
            if let card = reviewer.card {
                StudyStatus(card: card, options: reviewer.options, reviewer: reviewer)
            }
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            if let label = reviewer.undoLabel {
                Button {
                    Task { await reviewer.undo() }
                } label: {
                    Label(
                        tr.undoUndoAction(val: label).withoutIsolation,
                        systemImage: "arrow.uturn.backward")
                }
                .accessibilityIdentifier("undo")
            }
            if let card = reviewer.card {
                Menu {
                    menu(for: card)
                } label: {
                    Label(tr.studyingMore(), systemImage: "ellipsis.circle")
                }
            }
        }
    }

    @ViewBuilder private func menu(for card: StudyCard) -> some View {
        let tr = model.tr
        if reviewer.hasSounds {
            Button(tr.actionsReplayAudio(), systemImage: "speaker.wave.2") { reviewer.replay() }
        }
        Menu {
            ForEach(Array(flagNames.enumerated()), id: \.offset) { index, name in
                Button {
                    Task { await reviewer.setFlag(index + 1) }
                } label: {
                    if card.flag == index + 1 { Label(name, systemImage: "checkmark") } else { Text(name) }
                }
            }
        } label: {
            Label(tr.studyingFlagCard(), systemImage: card.flag == 0 ? "flag" : "flag.fill")
        }
        Button(tr.studyingMarkNote(), systemImage: card.isMarked ? "star.fill" : "star") {
            Task { await reviewer.toggleMark() }
        }
        Divider()
        Button(tr.studyingBuryCard(), systemImage: "tray.and.arrow.down") {
            Task { await reviewer.remove(wholeNote: false, by: .bury) }
        }
        Button(tr.studyingBuryNote(), systemImage: "tray.2") {
            Task { await reviewer.remove(wholeNote: true, by: .bury) }
        }
        Button(tr.actionsSuspendCard(), systemImage: "pause.circle") {
            Task { await reviewer.remove(wholeNote: false, by: .suspend) }
        }
        Button(tr.studyingSuspendNote(), systemImage: "pause.rectangle") {
            Task { await reviewer.remove(wholeNote: true, by: .suspend) }
        }
        Divider()
        Button(tr.iosEditNote(), systemImage: "pencil") { sheet = .edit(card.card.noteID) }
        Button(tr.actionsCardInfo(), systemImage: "info.circle") { sheet = .info(card.card.id) }
        Button(tr.deckConfigTitle(), systemImage: "slider.horizontal.3") {
            let name = model.deckList.rows.first { $0.id == deck }?.name ?? ""
            sheet = .deckOptions(name)
        }
        Button(tr.studyingDeleteNote(), systemImage: "trash", role: .destructive) {
            let note = card.card.noteID
            model.confirm(tr.iosDeleteNoteConfirm(), action: tr.actionsDelete(), destructive: true) {
                Task { await reviewer.change { try $0.delete(note: note) } }
            }
        }
    }

    private var flagNames: [String] {
        let tr = model.tr
        return [
            tr.actionsFlagRed(), tr.actionsFlagOrange(), tr.actionsFlagGreen(), tr.actionsFlagBlue(),
            tr.actionsFlagPink(), tr.actionsFlagTurquoise(), tr.actionsFlagPurple(),
        ]
    }
}

/// The time left or the number of cards, along with what else was asked for.
private struct StudyStatus: View {
    @Environment(AppModel.self) private var model
    let card: StudyCard
    let options: Backend.ReviewerOptions?
    let reviewer: Reviewer

    var body: some View {
        HStack(spacing: 12) {
            if options?.showsCounts ?? true {
                if let seconds = card.secondsLeft {
                    Text(BudgetStatus.remaining(secs: seconds, model.tr))
                        .fontWeight(.semibold)
                        .monospacedDigit()
                        .accessibilityIdentifier("time-left")
                } else {
                    CountsView(
                        new: card.newCount, learning: card.learningCount, review: card.reviewCount,
                        underlined: queueIndex)
                }
            }
            if let recall = card.recall {
                Text("R \(recall)").foregroundStyle(.secondary).monospacedDigit()
            }
            if card.showsTimer {
                TimelineView(.periodic(from: reviewer.shownAt, by: 1)) { context in
                    Text(time(at: context.date)).foregroundStyle(.secondary).monospacedDigit()
                }
            }
        }
        .font(.subheadline)
    }

    private var queueIndex: Int {
        switch card.queue {
        case .learning: 1
        case .review: 2
        default: 0
        }
    }

    private func time(at now: Date) -> String {
        let end = card.stopsTimerOnAnswer ? reviewer.answeredAt ?? now : now
        let seconds = min(max(0, Int(end.timeIntervalSince(reviewer.shownAt))), card.timeLimit / 1000)
        return Duration.seconds(seconds).formatted(.time(pattern: .minuteSecond))
    }
}

private struct AnswerBar: View {
    @Environment(AppModel.self) private var model
    let reviewer: Reviewer

    var body: some View {
        let tr = model.tr
        HStack(spacing: 10) {
            switch reviewer.side {
            case .question:
                button(tr.studyingShowAnswer(), .accentColor) { await reviewer.showAnswer() }
                    .keyboardShortcut(.space, modifiers: [])
                    .accessibilityIdentifier("show-answer")
            case .answer:
                if model.settings.twoButtons {
                    rating(.again, tr.statisticsTrueRetentionFail(), .red)
                    rating(.good, tr.statisticsTrueRetentionPass(), .green)
                } else {
                    rating(.again, tr.studyingAgain(), .red)
                    rating(.hard, tr.studyingHard(), .orange)
                    rating(.good, tr.studyingGood(), .green)
                    rating(.easy, tr.studyingEasy(), .blue)
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .frame(maxWidth: 700)
        .frame(maxWidth: .infinity)
        .background(.bar)
    }

    private func rating(_ rating: Rating, _ title: String, _ color: Color) -> some View {
        let interval = reviewer.intervals.indices.contains(rating.rawValue)
            ? reviewer.intervals[rating.rawValue] : nil
        return button(title, subtitle: interval, color) { await reviewer.answer(rating) }
            .keyboardShortcut(
                KeyEquivalent(Character(String(rating.rawValue + 1))), modifiers: [])
            .accessibilityIdentifier("rating-\(rating.rawValue + 1)")
    }

    private func button(
        _ title: String, subtitle: String? = nil, _ color: Color,
        action: @escaping @MainActor () async -> Void
    ) -> some View {
        Button {
            Task { await action() }
        } label: {
            VStack(spacing: 2) {
                Text(title).font(.headline)
                if let subtitle, !subtitle.isEmpty {
                    Text(subtitle).font(.caption)
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .frame(maxWidth: .infinity, minHeight: 44)
            .foregroundStyle(color)
            .background(color.opacity(0.15), in: .rect(cornerRadius: 12))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}

/// The core's page for a finished deck.
private struct CongratsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    let onCommand: (String) -> Void
    @State private var page: WebPage?

    var body: some View {
        ZStack {
            Color(WebPage.canvas).ignoresSafeArea()
            // the page has next to no margin of its own
            if let page { WebPageView(page: page).padding(.horizontal, 14) }
        }
        .onAppear {
            guard page == nil else { return }
            let page = WebPage(model: model, access: .trusted)
            page.onCommand = onCommand
            page.load("/congrats" + (colorScheme == .dark ? "#night" : ""))
            self.page = page
        }
        .task {
            // cards in learning may become due
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(30))
                let core = model.core
                let due = try? await core.background {
                    try !$0.getQueuedCards(.with { $0.fetchLimit = 1 }).cards.isEmpty
                }
                if due == true, !Task.isCancelled { return onCommand("due") }
            }
        }
    }
}

/// Raises today's limits.
private struct StudyMoreView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let onDone: (Int, Int) -> Void
    @State private var new = 0
    @State private var reviews = 0

    var body: some View {
        let tr = model.tr
        NavigationStack {
            Form {
                Section(tr.iosMoreNewCards()) {
                    Stepper("\(new)", value: $new, in: 0...9999, step: 5)
                        .accessibilityIdentifier("more-new")
                }
                Section(tr.iosMoreReviews()) {
                    Stepper("\(reviews)", value: $reviews, in: 0...9999, step: 10)
                }
            }
            .navigationTitle(tr.iosMoreCardsToday())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(tr.actionsCancel()) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(tr.decksStudy()) {
                        dismiss()
                        onDone(new, reviews)
                    }
                    .disabled(new == 0 && reviews == 0)
                }
            }
        }
        .presentationDetents([.medium])
    }
}
