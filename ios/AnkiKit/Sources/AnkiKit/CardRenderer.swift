// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

/// A card's two sides, ready to be shown. A field to type the answer into is
/// still marked by [[type:...]]; see `TypedAnswer`.
public struct RenderedCard: Sendable {
    public var question: String
    public var answer: String
    /// Names of the sound files of each side. Text to speech is not supported,
    /// so its place is empty.
    public var questionSounds: [String?]
    public var answerSounds: [String?]
}

extension Backend {
    public func render(card id: Int64) throws -> RenderedCard {
        let card = try renderExistingCard(
            .with {
                $0.cardID = id
                // the front side is to be put into the answer without its sounds
                $0.partialRender = true
            })
        let question = try extractAvTags(
            .with {
                $0.text = Self.join(card.questionNodes, frontSide: nil)
                $0.questionSide = true
            })
        let answer = try extractAvTags(
            .with {
                $0.text = Self.join(card.answerNodes, frontSide: question.text)
                $0.questionSide = false
            })
        let hidePlayButtons = try configBool(.hideAudioPlayButtons)
        func finish(_ side: Anki_CardRendering_ExtractAvTagsResponse, _ sounds: [String?]) throws -> String {
            // LaTeX can't be typeset here, but images of it made on a computer
            // are synced
            var text = try extractLatex(
                .with {
                    $0.text = side.text
                    $0.svg = card.latexSvg
                }
            ).text
            text = try encodeIriPaths(.with { $0.val = text }).val
            text = Self.playButtons(text) { sideKey, index in
                let tags = sideKey == "q" ? question.avTags : answer.avTags
                return !hidePlayButtons && tags.indices.contains(index)
                    && Self.sound(tags[index]) != nil
            }
            return "<style>\(card.css)</style>\(text)"
        }
        let questionSounds = question.avTags.map(Self.sound)
        let answerSounds = answer.avTags.map(Self.sound)
        return RenderedCard(
            question: try finish(question, questionSounds),
            answer: try finish(answer, answerSounds),
            questionSounds: questionSounds,
            answerSounds: answerSounds)
    }

    private static func sound(_ tag: Anki_CardRendering_AVTag) -> String? {
        if case .soundOrVideo(let name) = tag.value { return name }
        return nil
    }

    private static func join(
        _ nodes: [Anki_CardRendering_RenderedTemplateNode], frontSide: String?
    ) -> String {
        nodes.map { node in
            switch node.value {
            case .text(let text): text
            case .replacement(let field):
                // a filter that only an add-on knows is ignored
                field.fieldName == "FrontSide" ? frontSide ?? field.currentText : field.currentText
            case nil: ""
            }
        }.joined()
    }

    /// Puts a button in place of each sound that `isShown`, and drops the rest.
    static func playButtons(_ text: String, isShown: (String, Int) -> Bool) -> String {
        text.replacing(/\[anki:play:(.):(\d+)\]/) { match in
            let (side, index) = (String(match.1), Int(match.2) ?? -1)
            guard isShown(side, index) else { return "" }
            return """
                <a class="replay-button soundLink" href=# \
                onclick="pycmd('play:\(side):\(index)'); return false;" draggable="false">\
                <svg class="playImage" viewBox="0 0 64 64" version="1.1">\
                <circle cx="32" cy="32" r="29" />\
                <path d="M56.502,32.301l-37.502,20.101l0.329,-40.804l37.173,20.703Z" />\
                </svg></a>
                """
        }
    }
}
