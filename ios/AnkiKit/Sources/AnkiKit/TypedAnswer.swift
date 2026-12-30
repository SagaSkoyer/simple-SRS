// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

/// Cards that ask for the answer to be typed, which have a [[type:Field]] in
/// their text.
public struct TypedAnswer: Sendable {
    /// What should be typed.
    let expected: String
    let font: String
    let fontSize: Int
    let combining: Bool
    let ignoreCase: Bool

    private static func style(_ font: String, _ size: Int) -> String {
        // the name goes into an attribute, inside of single quotes
        let name = font.filter { !"'\"<>&;\\".contains($0) }
        return "font-family: '\(name)'; font-size: \(size)px;"
    }

    /// The question with a text field in it, along with what is needed to
    /// check what gets typed. If the card asks for nothing to be typed, nil.
    static func prepare(
        question: String, card: Anki_Cards_Card, backend: Backend
    ) throws -> (html: String, typed: TypedAnswer?) {
        guard let match = question.firstMatch(of: /\[\[type:(.+?)\]\]/) else {
            return (question, nil)
        }
        // whatever comes before the last colon is a modifier
        var modifiers = match.1.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        let fieldName = modifiers.removeLast()
        let isCloze = modifiers.contains("cloze")

        let note = try backend.getNote(.with { $0.nid = card.noteID })
        let notetype = try backend.getNotetype(.with { $0.ntid = note.notetypeID })
        let index = notetype.fields.firstIndex { $0.name == fieldName }
        var expected = index.flatMap { note.fields.indices.contains($0) ? note.fields[$0] : nil }
        if isCloze, let text = expected {
            let cloze = try backend.extractClozeForTyping(
                .with {
                    $0.text = text
                    $0.ordinal = card.templateIdx + 1
                }
            ).val
            expected = cloze.isEmpty ? nil : cloze
        }

        func replace(with html: String) -> String {
            question.replacing(/\[\[type:.+?\]\]/) { _ in html }
        }
        guard let index, let expected else {
            return (
                replace(
                    with: isCloze
                        ? backend.tr.studyingPleaseRunToolsemptyCards()
                        : backend.tr.studyingTypeAnswerUnknownField(val: fieldName)), nil
            )
        }
        if expected.isEmpty {
            return (replace(with: ""), nil)
        }
        let config = notetype.fields[index].config
        let typed = TypedAnswer(
            expected: expected, font: config.fontName, fontSize: Int(config.fontSize),
            combining: !modifiers.contains("nc"), ignoreCase: modifiers.contains("ci"))
        let html = replace(
            with: """
                <center><input type=text id=typeans onkeypress="_typeAnsPress();" \
                autocomplete=off autocorrect=off autocapitalize=off spellcheck=false \
                style="\(style(typed.font, typed.fontSize))"></center>
                """)
        return (html, typed)
    }

    /// The answer with a comparison of what was typed in it.
    static func finish(
        answer: String, typed: TypedAnswer?, provided: String, backend: Backend
    ) throws -> String {
        guard let typed else {
            return answer.replacing(/\[\[type:.+?\]\]/, with: "")
        }
        guard answer.contains(/\[\[type:.+?\]\]/) else { return answer }
        let comparison = try backend.compareAnswer(
            .with {
                $0.expected = typed.expected
                $0.provided = provided
                $0.combining = typed.combining
                $0.ignoreCase = typed.ignoreCase
            }
        ).val
        // the line between the two sides is to come before the comparison, also
        // if that is in the front side
        let line = "<hr id=answer>"
        let withoutLine = answer.replacingOccurrences(of: line, with: "")
        let html =
            (withoutLine == answer ? "" : line)
            + "<div style=\"\(style(typed.font, typed.fontSize))\">\(comparison)</div>"
        return withoutLine.replacing(/\[\[type:.+?\]\]/) { _ in html }
    }
}
