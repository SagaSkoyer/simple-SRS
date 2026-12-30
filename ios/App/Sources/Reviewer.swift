// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import AnkiProto
import SwiftUI

/// Goes through the cards of the current deck.
@MainActor @Observable
final class Reviewer {
    enum Side {
        case question, answer
    }

    private(set) var card: StudyCard?
    private(set) var side = Side.question
    /// Whether there are no more cards.
    private(set) var finished = false
    private(set) var intervals: [String] = []
    private(set) var undoLabel: String?
    /// When the card was shown, and when it was turned around.
    private(set) var shownAt = Date()
    private(set) var answeredAt: Date?
    private(set) var notice: String?
    /// While the collection is being changed, or the next card fetched.
    private(set) var busy = true
    private(set) var options: Backend.ReviewerOptions?

    let page: WebPage
    private let model: AppModel
    private let deck: Int64
    private let sounds: SoundPlayer
    private var theme: PageTheme
    private var customScheduling: String?
    /// Identifies the card to the code for custom scheduling.
    private var stateKey = ""
    private var statesChanged = true
    private var pageReady = false
    private var noticeCount = 0

    init(model: AppModel, deck: Int64, theme: PageTheme) {
        self.model = model
        self.deck = deck
        self.theme = theme
        sounds = SoundPlayer(folder: model.folder.media)
        page = WebPage(
            model: model, access: .card,
            pages: ["/reviewer.html": StandardPage.reviewer(theme: theme)])
        page.onCommand = { [weak self] in self?.handle($0) }
        page.onAppRequest = { [weak self] in try self?.answerRequest($0, $1) }
    }

    func start() async {
        page.load("/reviewer.html")
        let deck = deck
        do {
            (customScheduling, options) = try await model.core.background { core in
                try core.selectDeck(deck)
                return (try core.customScheduling(), try core.reviewerOptions())
            }
        } catch {
            model.show(error)
        }
        // the script is at the end of the page
        while !pageReady {
            pageReady = (try? await page.view.evaluateJavaScript("typeof _showQuestion === 'function'")) as? Bool ?? false
            if !pageReady { try? await Task.sleep(for: .milliseconds(20)) }
        }
        await next()
    }

    func stop() {
        sounds.stop()
    }

    func setTheme(_ theme: PageTheme) {
        guard theme != self.theme else { return }
        self.theme = theme
        page.run(
            """
            document.documentElement.className = '\(theme.night ? "night-mode" : "")';
            document.documentElement.dataset.bsTheme = '\(theme.night ? "dark" : "light")';
            document.body.className = \(JSONValue.string(bodyClasses).javaScript)
            """)
    }

    private var bodyClasses: String {
        "\(card?.bodyClasses ?? "card") ios \(theme.bodyClasses)"
    }

    // MARK: Showing cards

    func next() async {
        busy = true
        defer { busy = false }
        do {
            let (card, undo) = try await model.core.background { core in
                (try core.nextCard(), try core.undoLabel())
            }
            undoLabel = undo
            self.card = card
            guard let card else {
                sounds.stop()
                finished = true
                return
            }
            finished = false
            showQuestion(card)
            // have RWKV look ahead while the card is being read
            let core = model.core
            Task {
                try? await Task.sleep(for: .milliseconds(100))
                _ = try? await core.background { try $0.prefetchTimeBudgetCards() }
            }
        } catch {
            model.show(error)
        }
    }

    private func showQuestion(_ card: StudyCard) {
        side = .question
        shownAt = Date()
        answeredAt = nil
        intervals = []
        page.call(
            "_showQuestion", .string(card.question), .string(card.rendered.answer),
            .string(bodyClasses))
        page.call("_drawFlag", JSONValue(card.flag))
        page.call("_drawMark", .bool(card.isMarked))
        if card.autoplay { sounds.play(card.sounds(answer: false)) } else { sounds.stop() }

        if let customScheduling {
            stateKey = UUID().uuidString
            statesChanged = false
            page.run(
                """
                anki.mutateNextCardStates('\(stateKey)', async (states, customData, ctx) => {
                    \(customScheduling)
                }).finally(() => bridgeCommand('statesMutated'))
                """)
        }
    }

    func showAnswer() async {
        guard let card, side == .question, !busy else { return }
        busy = true
        defer { busy = false }
        let typed = try? await page.view.evaluateJavaScript("getTypedAnswer()") as? String
        do {
            // the code is not from us, so don't count on it finishing
            let deadline = Date().addingTimeInterval(3)
            while !statesChanged && Date() < deadline {
                try await Task.sleep(for: .milliseconds(20))
            }
            guard let latest = self.card else { return }
            let showsIntervals = options?.showsIntervals ?? true
            let (html, intervals) = try await model.core.background { core in
                (
                    try core.answerHTML(card, typed: typed ?? ""),
                    showsIntervals ? try core.intervals(latest) : []
                )
            }
            self.intervals = intervals
            answeredAt = Date()
            side = .answer
            page.view.endEditing(true)
            page.call("_showAnswer", .string(html), .string(bodyClasses))
            if card.autoplay { sounds.play(card.sounds(answer: true)) }
        } catch {
            model.show(error)
        }
    }

    func answer(_ rating: Rating) async {
        guard let card, side == .answer, !busy else { return }
        busy = true
        let taken = Int(Date().timeIntervalSince(shownAt) * 1000)
        do {
            let isLeech = try await model.core.background {
                try $0.answer(card, rating, milliseconds: taken)
            }
            if isLeech {
                let id = card.card.id
                let suspended = try await model.core.background {
                    try $0.getCard(.with { $0.cid = id }).queue == -1
                }
                show(notice: suspended ? model.tr.iosLeechSuspended() : model.tr.studyingCardWasALeech())
            }
        } catch {
            model.show(error)
        }
        await next()
    }

    // MARK: Sounds

    func replay() {
        guard let card else { return }
        sounds.play(card.replaySounds(answer: side == .answer))
    }

    var hasSounds: Bool {
        guard let card else { return false }
        return !card.replaySounds(answer: side == .answer).isEmpty
    }

    // MARK: Changes to cards

    /// Makes a change, then shows the next card, which may be the same one.
    func change(
        notice: String? = nil, _ work: @escaping @Sendable (Backend) throws -> Void
    ) async {
        guard !busy else { return }
        busy = true
        do {
            try await model.core.background(work)
            if let notice { show(notice: notice) }
        } catch {
            model.show(error)
        }
        await next()
    }

    func undo() async {
        guard let undoLabel else { return }
        await change(notice: model.tr.undoActionUndone(action: undoLabel).withoutIsolation) {
            _ = try $0.undo()
        }
    }

    func remove(wholeNote: Bool, by removal: Backend.Removal) async {
        guard let card = card?.card else { return }
        let tr = model.tr
        let notice =
            switch (removal, wholeNote) {
            case (.bury, _): tr.iosBuried()
            case (.suspend, true): tr.studyingNoteSuspended()
            case (.suspend, false): tr.studyingCardSuspended()
            }
        await change(notice: notice) { try $0.remove(card, wholeNote: wholeNote, by: removal) }
    }

    func setFlag(_ flag: Int) async {
        guard let card else { return }
        // choosing the one it has takes it off
        let flag = flag == card.flag ? 0 : flag
        await changeInPlace { try $0.setFlag(flag, card: card.card.id) } then: { [page] in
            page.call("_drawFlag", JSONValue(flag))
        }
    }

    func toggleMark() async {
        guard let card else { return }
        await changeInPlace { try $0.toggleMark(note: card.card.noteID) } then: { [page] in
            page.call("_drawMark", .bool(!card.isMarked))
        }
    }

    /// Makes a change that leaves the card and its side on the screen.
    private func changeInPlace(
        _ work: @escaping @Sendable (Backend) throws -> Void, then update: () -> Void
    ) async {
        guard let states = card?.states, !busy else { return }
        busy = true
        defer { busy = false }
        do {
            let (updated, undo) = try await model.core.background { core in
                try work(core)
                return (try core.nextCard(), try core.undoLabel())
            }
            undoLabel = undo
            if var updated, updated.card.id == card?.card.id {
                // keep what custom scheduling made of them
                updated.states = states
                card = updated
                update()
            } else if let updated {
                card = updated
                showQuestion(updated)
            }
        } catch {
            model.show(error)
        }
    }

    func show(notice: String) {
        self.notice = notice
        noticeCount += 1
        let count = noticeCount
        Task {
            try? await Task.sleep(for: .seconds(2.5))
            if count == noticeCount { self.notice = nil }
        }
    }

    // MARK: The page

    private func handle(_ command: String) {
        switch command {
        case "ans":
            Task { await showAnswer() }
        case "statesMutated":
            statesChanged = true
        default:
            if let sound = card?.sound(command: command) { sounds.play([sound]) }
        }
    }

    private func answerRequest(_ method: String, _ body: Data) throws -> Data? {
        switch method {
        case "getSchedulingStatesWithContext":
            guard let card else { return nil }
            let reply = Anki_Frontend_SchedulingStatesWithContext.with {
                $0.states = card.states
                $0.context = card.context
            }
            return try reply.serializedData()
        case "setSchedulingStates":
            let request = try Anki_Frontend_SetSchedulingStatesRequest(serializedBytes: body)
            if request.key == stateKey { card?.states = request.states }
            return nil
        default:
            return nil
        }
    }
}
