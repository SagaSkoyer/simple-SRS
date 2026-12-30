// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation
import XCTest

@testable import AnkiKit

final class StudyTests: CollectionTestCase {
    func testNextCardHasBothSidesRendered() throws {
        try addNote(["the front", "the back"])

        let card = try nextCard()
        XCTAssertTrue(card.question.contains("the front"))
        XCTAssertFalse(card.question.contains("the back"))
        let answer = try backend.answerHTML(card, typed: "")
        XCTAssertTrue(answer.contains("the front"))
        XCTAssertTrue(answer.contains("the back"))
        XCTAssertEqual(card.newCount, 1)
    }

    func testNextCardIsNilWhenDeckIsFinished() throws {
        XCTAssertNil(try backend.nextCard())
    }

    func testAnsweringMovesCardOutOfNewQueueAndCanBeUndone() throws {
        try addNote(["a", "b"])

        XCTAssertFalse(try backend.answer(nextCard(), .easy, milliseconds: 1500))
        XCTAssertNil(try backend.nextCard())

        XCTAssertNotNil(try backend.undoLabel())
        _ = try backend.undo()
        XCTAssertEqual(try nextCard().newCount, 1)
    }

    func testSoundsBecomeButtonsOnTheirOwnSideOnly() throws {
        try addNote(["front [sound:front one.mp3]", "back [sound:back.mp3]"])

        let card = try nextCard()
        XCTAssertEqual(card.sounds(answer: false), ["front one.mp3"])
        // the front side is part of the answer, but its sound isn't
        XCTAssertEqual(card.sounds(answer: true), ["back.mp3"])
        XCTAssertEqual(card.replaySounds(answer: true), ["front one.mp3", "back.mp3"])
        XCTAssertTrue(card.question.contains("pycmd('play:q:0')"))
        XCTAssertEqual(card.sound(command: "play:q:0"), "front one.mp3")
        XCTAssertEqual(card.sound(command: "play:a:0"), "back.mp3")
        XCTAssertNil(card.sound(command: "play:a:1"))
    }

    func testTextToSpeechIsLeftOut() throws {
        try setTemplate(notetype: "Basic", question: "{{Front}}{{tts en_US:Front}}")
        try addNote(["word", "b"])

        let card = try nextCard()
        XCTAssertEqual(card.sounds(answer: false), [])
        XCTAssertFalse(card.question.contains("anki:play"))
        XCTAssertFalse(card.question.contains("pycmd"))
    }

    func testTypedAnswerIsCompared() throws {
        try addNote(["2+2", "four"], notetype: "Basic (type in the answer)")

        let card = try nextCard()
        XCTAssertTrue(card.question.contains("id=typeans"))
        let right = try backend.answerHTML(card, typed: "four")
        XCTAssertTrue(right.contains("typeGood"))
        XCTAssertFalse(right.contains("typeBad"))
        let wrong = try backend.answerHTML(card, typed: "five")
        XCTAssertTrue(wrong.contains("typeBad"))
        for answer in [right, wrong] {
            XCTAssertFalse(answer.contains("[[type:"))
            XCTAssertEqual(answer.components(separatedBy: "<hr id=answer>").count, 2)
        }
    }

    func testTypedAnswerOfClozeAsksForTheDeletion() throws {
        try setTemplate(
            notetype: "Cloze", question: "{{cloze:Text}} {{type:cloze:Text}}",
            answer: "{{cloze:Text}} {{type:cloze:Text}}")
        try addNote(["the {{c1::sky}} is blue"], notetype: "Cloze")

        let card = try nextCard()
        XCTAssertTrue(card.question.contains("id=typeans"))
        XCTAssertFalse(try backend.answerHTML(card, typed: "sky").contains("typeBad"))
    }

    func testTypedAnswerNamesUnknownField() throws {
        try setTemplate(notetype: "Basic", question: "{{Front}} [[type:Missing]]")
        try addNote(["a", "b"])

        let card = try nextCard()
        XCTAssertNil(card.typedAnswer)
        XCTAssertTrue(card.question.contains("Missing"))
        XCTAssertFalse(card.question.contains("typeans"))
    }

    func testFlagAndMarkAreShownOnTheCard() throws {
        try addNote(["a", "b"], tags: ["other"])
        let card = try nextCard()
        XCTAssertEqual(card.flag, 0)
        XCTAssertFalse(card.isMarked)

        try backend.setFlag(3, card: card.card.id)
        try backend.toggleMark(note: card.card.noteID)
        var changed = try nextCard()
        XCTAssertEqual(changed.flag, 3)
        XCTAssertTrue(changed.isMarked)

        try backend.toggleMark(note: card.card.noteID)
        changed = try nextCard()
        XCTAssertFalse(changed.isMarked)
        XCTAssertEqual(try backend.getNote(.with { $0.nid = card.card.noteID }).tags, ["other"])
    }

    func testBuryCardLeavesItsSiblingAndBuryNoteDoesNot() throws {
        try addNote(["a", "b"], notetype: "Basic (and reversed card)")
        let first = try nextCard()

        try backend.remove(first.card, wholeNote: false, by: .bury)
        let second = try nextCard()
        XCTAssertNotEqual(first.card.id, second.card.id)

        try backend.remove(first.card, wholeNote: true, by: .bury)
        XCTAssertNil(try backend.nextCard())

        try backend.unbury(deck: 1)
        XCTAssertNotNil(try backend.nextCard())
    }

    func testSuspendedCardDoesNotComeBackOnUnbury() throws {
        try addNote(["a", "b"])
        try backend.remove(nextCard().card, wholeNote: false, by: .suspend)
        try backend.unbury(deck: 1)
        XCTAssertNil(try backend.nextCard())
    }

    func testExtendingTodayAllowsMoreNewCards() throws {
        for index in 0..<3 {
            try addNote(["\(index)", "b"])
        }
        try backend.setNewCardLimit(deck: 1, to: 1)
        XCTAssertEqual(try nextCard().newCount, 1)

        try backend.extendToday(new: 1)
        XCTAssertEqual(try nextCard().newCount, 2)
    }

    private func useRwkv() throws {
        var options = RwkvOptions()
        options.allDecks = true
        try backend.save(options)
    }

    /// The recall of a card right after it was reviewed is
    /// high, and only shown once asked for.
    func testRecallIsPredictedForReviewedCard() throws {
        try useRwkv()
        try addNote(["a", "b"])
        let card = try nextCard()
        XCTAssertNil(card.recall)
        try backend.setShowsRetrievability(true)
        XCTAssertEqual(try nextCard().recall, "new")

        _ = try backend.answer(card, .good, milliseconds: 2000)
        let response = try backend.cardRetrievability(.with { $0.cid = card.card.id })
        XCTAssertTrue(response.hasRetrievability)
        XCTAssertGreaterThan(response.retrievability, 0.8)
        XCTAssertLessThanOrEqual(response.retrievability, 1)
    }

    func testRwkvStateIsSavedWhileCollectionIsOpen() throws {
        try useRwkv()
        try addNote(["a", "b"])
        _ = try backend.answer(nextCard(), .good, milliseconds: 2000)
        let state = folder.url.appendingPathComponent("collection.rwkv")
        XCTAssertFalse(FileManager.default.fileExists(atPath: state.path))

        // has RWKV go through the review log
        _ = try backend.cardRetrievability(
            .with { $0.cid = try backend.searchCards(.with { $0.search = "" }).ids[0] })
        try backend.saveRwkvState()
        XCTAssertTrue(FileManager.default.fileExists(atPath: state.path))
        // and it is still open
        XCTAssertNoThrow(try backend.deckList(checked: true))
    }

    func testTimeTakenIsCappedByTheLimitOfThePreset() throws {
        try addNote(["a", "b"])
        let card = try nextCard()
        XCTAssertGreaterThan(card.timeLimit, 0)
        _ = try backend.answer(card, .good, milliseconds: 999_999)

        let stats = try backend.cardStats(.with { $0.cid = card.card.id })
        XCTAssertEqual(stats.revlog.first?.takenSecs, Float(card.timeLimit) / 1000)
    }

    func testThereIsAnIntervalForEachRating() throws {
        try addNote(["a", "b"])
        XCTAssertEqual(try backend.intervals(nextCard()).count, Rating.allCases.count)
    }

    func testReviewerOptionsAreSaved() throws {
        try backend.setReviewerOptions(showsCounts: false, showsIntervals: true)
        let options = try backend.reviewerOptions()
        XCTAssertFalse(options.showsCounts)
        XCTAssertTrue(options.showsIntervals)
    }

    func testErrorsCarryTheMessageOfTheCore() throws {
        XCTAssertThrowsError(try backend.deck(12345)) { error in
            XCTAssertEqual((error as? BackendError)?.kind, .notFoundError)
            XCTAssertFalse(error.localizedDescription.isEmpty)
        }
    }
}
