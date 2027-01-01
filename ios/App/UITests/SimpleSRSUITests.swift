// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import UIKit
import XCTest

/// Goes through the app the way someone would, with a sample collection.
@MainActor
final class SimpleSRSUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() async throws {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-sample-data", "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
    }

    private func screenshot(_ name: String) {
        // elements can be found before they are drawn
        sleep(2)
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func find(
        _ element: XCUIElement, timeout: TimeInterval = 30, file: StaticString = #filePath,
        line: UInt = #line
    ) -> XCUIElement {
        XCTAssertTrue(element.waitForExistence(timeout: timeout), "\(element) is missing", file: file, line: line)
        return element
    }

    /// Text on the page of a card, or another web page.
    private func webText(_ text: String) -> XCUIElement {
        app.webViews.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    private func open(deck: String) {
        find(app.buttons["deck-\(deck)"]).tap()
    }

    private func openMenu(_ item: String) {
        find(app.buttons["More"]).tap()
        find(app.buttons[item]).tap()
    }

    func testStudyingWithTimeBudget() {
        app.launch()
        // what is left is hidden while studying by default, as on the desktop
        _ = find(app.buttons["deck-Languages"])
        openMenu("Options")
        find(app.switches["show-counts"].switches.firstMatch).tap()
        find(app.buttons["Close"]).tap()
        let deck = find(app.buttons["deck-Languages"])
        XCTAssertTrue(deck.label.contains("20 min"), deck.label)
        screenshot("deck-list")
        deck.tap()

        _ = find(webText("de fiets"))
        XCTAssertEqual(find(app.staticTexts["time-left"]).label, "20 min")
        XCTAssertFalse(webText("the bicycle").exists)
        screenshot("question")
        find(app.buttons["show-answer"]).tap()
        _ = find(webText("the bicycle"))
        screenshot("answer")
        // Fail and Pass
        XCTAssertFalse(app.buttons["rating-2"].exists)
        find(app.buttons["rating-3"]).tap()
        _ = find(webText("het huis"))

        find(app.buttons["undo"]).tap()
        _ = find(webText("de fiets"))
    }

    func testMathAndFinishingADeck() {
        app.launch()
        open(deck: "Geography")
        _ = find(webText("The capital of"))
        find(app.buttons["show-answer"]).tap()
        _ = find(webText("Norway"))

        // take the rest away, to get to the end
        for _ in 0..<2 {
            openMenu("Suspend Note")
        }
        _ = find(webText("Congratulations"))
        screenshot("finished")
        find(app.buttons["undo"]).tap()
        _ = find(webText("Area of a circle"))
        find(app.buttons["show-answer"]).tap()
        _ = find(app.buttons["rating-3"])
        screenshot("math")
    }

    func testTypingTheAnswer() {
        app.launch()
        open(deck: "Typing")
        let field = find(app.webViews.textFields.firstMatch)
        field.tap()
        field.typeText("fore\n")
        _ = find(app.buttons["rating-3"])
        screenshot("typed-answer")
    }

    func testFlagAndMark() {
        app.launch()
        open(deck: "Typing")
        _ = find(webText("2 + 2"))
        find(app.buttons["More"]).tap()
        find(app.buttons["Flag Card"]).tap()
        find(app.buttons["Red"]).tap()
        _ = find(webText("⚑"))
        openMenu("Mark Note")
        _ = find(webText("★"))
        screenshot("flag-and-mark")
    }

    func testAddingANote() {
        app.launch()
        find(app.buttons["Add Note"]).tap()
        let front = find(app.webViews.textViews["Front"])
        front.tap()
        front.typeText("a new note")
        let back = find(app.webViews.textViews["Back"])
        back.tap()
        back.typeText("its back")
        screenshot("add-note")
        find(app.buttons["save-note"]).tap()
        // emptied for the next one
        let emptied = NSPredicate(format: "NOT (label CONTAINS 'a new note') AND NOT (value CONTAINS 'a new note')")
        wait(for: [expectation(for: emptied, evaluatedWith: front)], timeout: 15)
        find(app.buttons["Close"]).tap()
    }

    func testStats() {
        app.launch()
        _ = find(app.buttons["deck-Languages"])
        openMenu("Statistics")
        _ = find(webText("Today"))
        screenshot("stats")
    }

    func testDeckOptionsAreSaved() {
        app.launch()
        find(app.buttons["deck-Typing"]).press(forDuration: 1.2)
        find(app.buttons["Options"].firstMatch).tap()
        _ = find(webText("Daily Limits"), timeout: 60)
        screenshot("deck-options")
        find(app.webViews.buttons["Save"]).tap()
        let closed = NSPredicate(format: "exists == false")
        wait(for: [expectation(for: closed, evaluatedWith: app.webViews.firstMatch)], timeout: 30)
        XCTAssertTrue(app.buttons["deck-Typing"].isHittable)
    }

    func testTimeBudgetSettings() {
        app.launch()
        _ = find(app.buttons["deck-Languages"])
        openMenu("Deck Review Options")
        // the one in the list below has the number of cards as well
        find(app.buttons["Geography"]).tap()
        find(app.switches["budget-enabled"].switches.firstMatch).tap()
        screenshot("deck-budget")
        find(app.navigationBars.buttons["Deck Review Options"]).tap()
        screenshot("time-budget")
        find(app.buttons["Save"]).tap()
        let shown = NSPredicate(format: "label CONTAINS '30 min'")
        wait(
            for: [expectation(for: shown, evaluatedWith: app.buttons["deck-Geography"])], timeout: 30)
    }

    func testOptions() {
        app.launch()
        _ = find(app.buttons["deck-Languages"])
        openMenu("Options")
        find(app.switches["two-buttons"].switches.firstMatch).tap()
        screenshot("options")
        find(app.buttons["Close"]).tap()
        open(deck: "Typing")
        find(app.buttons["show-answer"]).tap()
        _ = find(app.buttons["rating-2"])
        screenshot("four-buttons")
    }

    func testFirstStartAsksTheQuestions() {
        app.launchArguments.append("-sample-empty")
        app.launch()
        screenshot("welcome")
        find(app.buttons["Start without an account"]).tap()
        // a newcomer is asked for the kind of goal, then the minutes
        // the input covers the text, so it can't be tapped as an element
        find(webText("No")).coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        screenshot("onboarding")
        find(app.webViews.buttons["Continue"]).tap()
        find(app.webViews.buttons["Continue"]).tap()
        screenshot("onboarding-minutes")
        find(app.webViews.buttons["Finish"]).tap()
        let deck = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'deck-'")).firstMatch
        _ = find(deck)
    }

    func testDarkMode() {
        app.launchArguments.append("-dark")
        app.launch()
        _ = find(app.buttons["deck-Languages"])
        openMenu("Statistics")
        _ = find(webText("Today"))
        screenshot("stats-dark")
        assertDark()
        find(app.buttons["Close"]).tap()

        find(app.buttons["deck-Typing"]).press(forDuration: 1.2)
        find(app.buttons["Options"].firstMatch).tap()
        _ = find(webText("Daily Limits"), timeout: 60)
        screenshot("deck-options-dark")
        assertDark()
        find(app.buttons["Close"]).tap()

        screenshot("deck-list-dark")
        assertDark()
        open(deck: "Languages")
        _ = find(webText("de fiets"))
        screenshot("question-dark")
        assertDark()
    }

    /// Checks the average brightness of the screen.
    private func assertDark(file: StaticString = #filePath, line: UInt = #line) {
        let image = XCUIScreen.main.screenshot().image.cgImage!
        let context = CGContext(
            data: nil, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue)!
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        let pixel = context.data!.load(as: UInt8.self)
        XCTAssertLessThan(pixel, 100, "the screen is light", file: file, line: line)
    }
}
