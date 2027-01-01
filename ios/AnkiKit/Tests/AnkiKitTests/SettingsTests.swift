// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation
import XCTest

@testable import AnkiKit

final class SettingsTests: CollectionTestCase {
    func testTimeBudgetSettingsSurviveSaving() throws {
        var settings = TimeBudgetSettings()
        var deck = DeckBudget(enabled: true, minutes: 45)
        deck.overrides.minDR = 70
        deck.overrides.weekdayMinutes = [10, 20, 30, 40, 50, 60, 0]
        settings.decks[1] = deck
        settings.maxDR = 97
        settings.order = [.newCards, .reReview, .firstReview]
        settings.limitNewCards = false

        try backend.save(settings)
        XCTAssertEqual(try backend.timeBudgetSettings(), settings)
    }

    func testTimeBudgetSettingsKeepWhatTheyDoNotKnow() throws {
        let json = """
            {"decks": {"5": {"enabled": true, "minutes": 7, "overrides": {"future": [1], "minDr": null}},
                       "bad": {}, "6": 3},
             "order": ["new", "unknown", "new"], "minDr": "oops"}
            """
        let settings = TimeBudgetSettings(json: try JSONValue(data: Data(json.utf8)))
        XCTAssertEqual(Array(settings.decks.keys), [5])
        XCTAssertEqual(settings.minDR, 60)
        XCTAssertEqual(settings.order, [.newCards, .firstReview, .reReview])
        XCTAssertFalse(settings.decks[5]!.overrides.anySet)
        XCTAssertEqual(
            settings.json["decks"]?["5"]?["overrides"], .object(["future": .array([.int(1)])]))
    }

    func testBandProblemTakesOverridesIntoAccount() {
        let settings = TimeBudgetSettings()
        XCTAssertNil(settings.problem())
        var overrides = DeckOverrides()
        overrides.maxDR = 50
        XCTAssertEqual(settings.problem(with: overrides), .dr)
        overrides = DeckOverrides()
        overrides.idealMin = 95
        XCTAssertEqual(settings.problem(with: overrides), .ideal)
    }

    func testDeckListShowsMinutesForDeckWithBudgetAndNothingForItsSubdecks() throws {
        let parent = try backend.addDeck(named: "Languages")
        let child = try backend.addDeck(named: "Languages::Dutch")
        let other = try backend.addDeck(named: "Other")
        // new decks start out collapsed
        try backend.setCollapsed(false, deck: parent)
        try addNote(["a", "b"], deck: child)
        try addNote(["c", "d"], deck: other)
        var settings = TimeBudgetSettings()
        settings.decks[parent] = DeckBudget(minutes: 25)
        try backend.save(settings)

        let list = try backend.deckList(checked: true)
        func status(_ id: Int64) -> DeckList.Row.Status? { list.rows.first { $0.id == id }?.status }
        XCTAssertEqual(status(parent), .budget(text: "25 min", left: true))
        XCTAssertEqual(status(child), .inParentBudget)
        XCTAssertEqual(status(other), .counts(new: 1, learning: 0, review: 0))
        XCTAssertEqual(list.rows.first { $0.id == child }?.level, 1)
        XCTAssertEqual(list.rows.first { $0.id == child }?.fullName, "Languages::Dutch")

        XCTAssertEqual(try backend.budgetSecondsLeft(deck: child), 25 * 60)
        XCTAssertNil(try backend.budgetSecondsLeft(deck: other))
    }

    func testBudgetWithoutCardsIsDoneOnceChecked() throws {
        let deck = try backend.addDeck(named: "Empty")
        var settings = TimeBudgetSettings()
        settings.decks[deck] = DeckBudget(minutes: 25)
        try backend.save(settings)

        XCTAssertTrue(try backend.deckList(checked: false).needsCheck)
        let list = try backend.deckList(checked: true)
        XCTAssertFalse(list.needsCheck)
        XCTAssertEqual(list.rows.first { $0.id == deck }?.status, .budget(text: "0 min", left: false))
    }

    func testMinutesLeftAreRoundedUp() {
        XCTAssertEqual(BudgetStatus.remaining(secs: 61, backend.tr), "2 min")
        XCTAssertEqual(BudgetStatus.remaining(secs: 60, backend.tr), "1 min")
        XCTAssertEqual(BudgetStatus.remaining(secs: -5, backend.tr), "0 min")
    }

    func testNewCardLimitsNameTheParentThatCapsADeck() throws {
        let parent = try backend.addDeck(named: "A")
        let child = try backend.addDeck(named: "A::B")
        try backend.setNewCardLimit(deck: parent, to: 5)

        var limits = try backend.newCardLimits()
        let limit = try XCTUnwrap(limits.first { $0.id == child })
        XCTAssertNil(limit.own)
        XCTAssertEqual(limit.cappingParent(in: limits)?.id, parent)

        try backend.setNewCardLimit(deck: parent, to: nil)
        limits = try backend.newCardLimits()
        XCTAssertNil(limits.first { $0.id == child }?.cappingParent(in: limits))
    }

    func testOnboardingIsOnlyNeededUntilAnswered() throws {
        XCTAssertTrue(try backend.needsOnboarding())
        let deck = try backend.addDeck(named: "Mine")
        let answers = try XCTUnwrap(
            Onboarding.Answers(
                json: """
                    {"usedAnki": true, "useFsrs": false, "learningSteps": true, "timeBased": true,
                     "defaultMinutes": 30, "oncePerDay": false, "retentions": [],
                     "decks": [{"id": "\(deck)", "name": "Mine", "enabled": true, "minutes": 12}]}
                    """))
        try backend.apply(answers)

        XCTAssertFalse(try backend.needsOnboarding())
        XCTAssertEqual(try backend.timeBudgetSettings().decks[deck], DeckBudget(minutes: 12))
        XCTAssertTrue(try backend.studySetup().learningSteps)
        XCTAssertTrue(try backend.rwkvOptions().allDecks)
    }

    func testOnboardingOfNewcomerMakesADeck() throws {
        let answers = try XCTUnwrap(
            Onboarding.Answers(
                json: """
                    {"usedAnki": false, "useFsrs": false, "timeBased": true, "defaultMinutes": 20}
                    """))
        try backend.apply(answers)

        let decks = try backend.topLevelDecks()
        XCTAssertEqual(decks.count, 1)
        XCTAssertEqual(try backend.getCurrentDeck().id, decks[0].id)
        XCTAssertEqual(try backend.studySetup().defaultMinutes, 20)
    }

    func testOnboardingWithoutTimeSetsRetentionOfDecks() throws {
        let deck = try backend.addDeck(named: "Mine")
        let answers = try XCTUnwrap(
            Onboarding.Answers(
                json: """
                    {"usedAnki": true, "useFsrs": false, "timeBased": false, "oncePerDay": true,
                     "decks": [], "retentions": [{"id": "\(deck)", "own": 85, "preset": 90}]}
                    """))
        try backend.apply(answers)

        XCTAssertEqual(try backend.deck(deck).normal.desiredRetention, 0.85, accuracy: 0.001)
        XCTAssertNil(try backend.studySetup().defaultMinutes)
        XCTAssertTrue(try backend.rwkvOptions().oncePerDay)
    }

    func testEndlessCapsDefaultToNoLimitAndAreSaved() throws {
        XCTAssertEqual(try backend.endlessCaps(), EndlessCaps())
        try backend.save(EndlessCaps(firstDay: 3))
        XCTAssertEqual(try backend.endlessCaps(), EndlessCaps(firstDay: 3, laterDays: 99_999))
        // as older versions stored it
        try backend.save(EndlessCaps(firstDay: 0, laterDays: 2))
        XCTAssertEqual(try backend.endlessCaps(), EndlessCaps(firstDay: 99_999, laterDays: 2))
    }

    func testOnboardingPageDoesNotAskAboutAnkiConnect() throws {
        XCTAssertNil(try backend.onboardingState()["ankiconnect"])
        _ = try backend.addDeck(named: "</script><b>")
        let page = try backend.onboardingPage(theme: PageTheme(night: false))
        XCTAssertFalse(page.contains("</script><b>"))
    }

    func testOptimizationIsAskedForOncePerMonthAfterReviews() throws {
        XCTAssertFalse(try backend.isOptimizationDue())
        try addNote(["a", "b"])
        _ = try backend.answer(nextCard(), .good, milliseconds: 1000)
        XCTAssertTrue(try backend.isOptimizationDue())

        try backend.snoozeOptimization()
        XCTAssertFalse(try backend.isOptimizationDue())
    }

    func testOptimizingAllPresetsCountsAsThisMonths() throws {
        try addNote(["a", "b"])
        _ = try backend.answer(nextCard(), .good, milliseconds: 1000)
        try backend.optimizeAllPresets()
        XCTAssertFalse(try backend.isOptimizationDue())
    }

    func testMonthIsThatOfTheStudyDay() {
        // the study day ending at 4:00 on March 1 began in February
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let end = calendar.date(from: DateComponents(year: 2026, month: 3, day: 1, hour: 4))!
        let nextDayAt = Int64(end.timeIntervalSince1970)
        XCTAssertEqual(
            MonthlyOptimize.month(nextDayAt: nextDayAt, daysAgo: 0, calendar: calendar), "2026-02")
        XCTAssertEqual(
            MonthlyOptimize.month(nextDayAt: nextDayAt, daysAgo: 28, calendar: calendar), "2026-01")
    }
}
