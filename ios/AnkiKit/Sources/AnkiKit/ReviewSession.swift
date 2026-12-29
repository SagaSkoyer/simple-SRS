// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

public enum Rating: Int, CaseIterable, Sendable {
    case again, hard, good, easy

    var proto: Anki_Scheduler_CardAnswer.Rating {
        switch self {
        case .again: .again
        case .hard: .hard
        case .good: .good
        case .easy: .easy
        }
    }
}

/// The card being studied.
public struct StudyCard: Sendable {
    public let card: Anki_Cards_Card
    /// The states it can move to. Custom scheduling may change them.
    public var states: Anki_Scheduler_SchedulingStates
    public let context: Anki_Scheduler_SchedulingContext
    public let queue: Anki_Scheduler_QueuedCards.Queue
    public let newCount: Int
    public let learningCount: Int
    public let reviewCount: Int

    public let rendered: RenderedCard
    /// The question, with a field to type into if the card asks for that.
    public let question: String
    public let typedAnswer: TypedAnswer?
    public let isMarked: Bool

    public let autoplay: Bool
    public let replaysQuestionOnAnswer: Bool
    /// The most time a card can take, in milliseconds.
    public let timeLimit: Int
    public let showsTimer: Bool
    public let stopsTimerOnAnswer: Bool
    /// The predicted recall, if it is to be shown and known.
    public let recall: String?
    /// The time left of the deck's budget, if it has one.
    public let secondsLeft: Int?

    public var flag: Int { Int(card.flags & 0b111) }
    /// The classes of the page's body.
    public var bodyClasses: String { "card card\(card.templateIdx + 1)" }

    /// The sounds to play when a side is shown.
    public func sounds(answer: Bool) -> [String] {
        (answer ? rendered.answerSounds : rendered.questionSounds).compactMap { $0 }
    }

    /// The sounds to play when asked to play them again.
    public func replaySounds(answer: Bool) -> [String] {
        answer && replaysQuestionOnAnswer
            ? sounds(answer: false) + sounds(answer: true) : sounds(answer: answer)
    }

    /// The sound of a button, from the command it sends: "play:q:0".
    public func sound(command: String) -> String? {
        let parts = command.split(separator: ":")
        guard parts.count == 3, parts[0] == "play", let index = Int(parts[2]) else { return nil }
        let sounds = parts[1] == "q" ? rendered.questionSounds : rendered.answerSounds
        return sounds.indices.contains(index) ? sounds[index] : nil
    }
}

extension Backend {
    /// The next card of the current deck, or nil if it is finished.
    public func nextCard() throws -> StudyCard? {
        let queue = try getQueuedCards(.with { $0.fetchLimit = 1 })
        guard let top = queue.cards.first else { return nil }
        let card = top.card
        var states = top.states
        states.current.customData = card.customData

        let rendered = try render(card: card.id)
        let (question, typed) = try TypedAnswer.prepare(
            question: rendered.question, card: card, backend: self)
        let config = try deckConfig(for: card)
        let note = try getNote(.with { $0.nid = card.noteID })
        return StudyCard(
            card: card, states: states, context: top.context, queue: top.queue,
            newCount: Int(queue.newCount), learningCount: Int(queue.learningCount),
            reviewCount: Int(queue.reviewCount),
            rendered: rendered, question: question, typedAnswer: typed,
            isMarked: note.tags.contains { $0.lowercased() == Self.markedTag },
            autoplay: !config.disableAutoplay,
            replaysQuestionOnAnswer: !config.skipQuestionWhenReplayingAnswer,
            timeLimit: Int(config.capAnswerTimeToSecs) * 1000,
            showsTimer: config.showTimer, stopsTimerOnAnswer: config.stopTimerOnAnswer,
            recall: try recallText(card),
            secondsLeft: try budgetSecondsLeft(deck: getCurrentDeck().id))
    }

    private func recallText(_ card: Anki_Cards_Card) throws -> String? {
        guard try showsRetrievability() else { return nil }
        if card.ctype == 0 {
            return tr.qtMiscRwkvRetrievabilityNew()
        }
        let response = try cardRetrievability(.with { $0.cid = card.id })
        return response.hasRetrievability ? BudgetStatus.recall(response.retrievability) : nil
    }

    public func answerHTML(_ card: StudyCard, typed: String) throws -> String {
        try TypedAnswer.finish(
            answer: card.rendered.answer, typed: card.typedAnswer, provided: typed, backend: self)
    }

    /// Answers the card. Returns whether that made it a leech.
    public func answer(_ card: StudyCard, _ rating: Rating, milliseconds: Int) throws -> Bool {
        let state =
            switch rating {
            case .again: card.states.again
            case .hard: card.states.hard
            case .good: card.states.good
            case .easy: card.states.easy
            }
        _ = try answerCard(
            .with {
                $0.cardID = card.card.id
                $0.currentState = card.states.current
                $0.newState = state
                $0.rating = rating.proto
                $0.answeredAtMillis = Int64(Date().timeIntervalSince1970 * 1000)
                $0.millisecondsTaken = UInt32(clamping: min(milliseconds, card.timeLimit))
            })
        return try stateIsLeech(state).val
    }

    /// When each rating would show the card again, in the order of `Rating`.
    public func intervals(_ card: StudyCard) throws -> [String] {
        try describeNextStates(card.states).vals.map(\.withoutIsolation)
    }

    /// The code that changes the states of each card, if any was set up.
    public func customScheduling() throws -> String? {
        let code = try config("cardStateCustomizer")?.string ?? ""
        return code.isEmpty ? nil : code
    }

    public struct ReviewerOptions: Sendable {
        public let showsCounts: Bool
        public let showsIntervals: Bool
    }

    public func reviewerOptions() throws -> ReviewerOptions {
        let reviewing = try getPreferences().reviewing
        return ReviewerOptions(
            showsCounts: reviewing.showRemainingDueCounts,
            showsIntervals: reviewing.showIntervalsOnButtons)
    }

    public func setReviewerOptions(showsCounts: Bool, showsIntervals: Bool) throws {
        var preferences = try getPreferences()
        preferences.reviewing.showRemainingDueCounts = showsCounts
        preferences.reviewing.showIntervalsOnButtons = showsIntervals
        _ = try setPreferences(preferences)
    }

    // MARK: Card actions

    public static let markedTag = "marked"

    public func setFlag(_ flag: Int, card id: Int64) throws {
        _ = try setFlag(
            .with {
                $0.cardIds = [id]
                $0.flag = UInt32(flag)
            })
    }

    public func toggleMark(note id: Int64) throws {
        let note = try getNote(.with { $0.nid = id })
        let request = Anki_Tags_NoteIdsAndTagsRequest.with {
            $0.noteIds = [id]
            $0.tags = Self.markedTag
        }
        if note.tags.contains(where: { $0.lowercased() == Self.markedTag }) {
            _ = try removeNoteTags(request)
        } else {
            _ = try addNoteTags(request)
        }
    }

    public enum Removal: Sendable {
        case bury, suspend
    }

    /// Buries or suspends a card, or all cards of its note.
    public func remove(_ card: Anki_Cards_Card, wholeNote: Bool, by removal: Removal) throws {
        _ = try buryOrSuspendCards(
            .with {
                if wholeNote {
                    $0.noteIds = [card.noteID]
                } else {
                    $0.cardIds = [card.id]
                }
                $0.mode = removal == .bury ? .buryUser : .suspend
            })
    }

    public func unbury(deck id: Int64) throws {
        _ = try unburyDeck(
            .with {
                $0.deckID = id
                $0.mode = .all
            })
    }

    /// Raises today's limits of the current deck.
    public func extendToday(new: Int = 0, reviews: Int = 0) throws {
        let id = try getCurrentDeck().id
        if new > 0 {
            _ = try customStudy(
                .with {
                    $0.deckID = id
                    $0.newLimitDelta = Int32(new)
                })
        }
        if reviews > 0 {
            _ = try customStudy(
                .with {
                    $0.deckID = id
                    $0.reviewLimitDelta = Int32(reviews)
                })
        }
    }
}
