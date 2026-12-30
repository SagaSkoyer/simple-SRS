// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

/// A note being added or edited.
public struct NoteDraft: Sendable {
    public struct Field: Codable, Equatable, Sendable {
        public let name: String
        /// Shown while it is empty.
        public let hint: String
        public var html: String
        public let font: String
        public let fontSize: Int
        public let rtl: Bool
    }

    public private(set) var note: Anki_Notes_Note
    public let notetype: Anki_Notetypes_Notetype
    /// The deck to add to. Nil when editing.
    public var deckID: Int64?
    public var fields: [Field]
    public var tags: [String]

    public var isNew: Bool { deckID != nil }
    public var isCloze: Bool { notetype.config.kind == .cloze }

    init(note: Anki_Notes_Note, notetype: Anki_Notetypes_Notetype, deckID: Int64?, backend: Backend) throws {
        self.note = note
        self.notetype = notetype
        self.deckID = deckID
        tags = note.tags
        fields = try zip(notetype.fields, note.fields).map { field, html in
            Field(
                name: field.name, hint: field.config.description_p,
                // file names with spaces need encoding to be loaded
                html: try backend.encodeIriPaths(.with { $0.val = html }).val,
                font: field.config.fontName, fontSize: Int(field.config.fontSize),
                rtl: field.config.rtl)
        }
    }

    /// Tags as typed, separated by spaces.
    public static func splitTags(_ text: String) -> [String] {
        text.split { $0.isWhitespace || $0 == "\u{3000}" }.map(String.init)
    }

    /// The number the next cloze deletion should have.
    public func nextClozeNumber() -> Int {
        let numbers = fields.flatMap { field in
            field.html.matches(of: /\{\{c(\d+)::/).compactMap { Int($0.1) }
        }
        return (numbers.max() ?? 0) + 1
    }

    /// Empty fields may be left with a line break in them by the web view.
    static func cleaned(_ html: String) -> String {
        ["<br>", "<div><br></div>"].contains(html) ? "" : html
    }

    func updatedNote(_ backend: Backend) throws -> Anki_Notes_Note {
        var note = note
        note.fields = try fields.map { field in
            try backend.decodeIriPaths(.with { $0.val = Self.cleaned(field.html) }).val
        }
        note.tags = tags
        return note
    }
}

extension Backend {
    public struct NotetypeName: Identifiable, Hashable, Sendable {
        public let id: Int64
        public let name: String
    }

    public func notetypes() throws -> [NotetypeName] {
        try getNotetypeNames().entries.map { NotetypeName(id: $0.id, name: $0.name) }
    }

    /// An empty note, with the note type and deck that were used last.
    public func newDraft() throws -> NoteDraft {
        let defaults = try defaultsForAdding(.init())
        return try newDraft(notetype: defaults.notetypeID, deck: defaults.deckID)
    }

    /// - Parameter previous: a note whose fields and tags to keep, as far as
    ///   the note types have them in common
    public func newDraft(
        notetype id: Int64, deck: Int64, keeping previous: NoteDraft? = nil
    ) throws -> NoteDraft {
        var draft = try NoteDraft(
            note: newNote(.with { $0.ntid = id }), notetype: getNotetype(.with { $0.ntid = id }),
            deckID: deck, backend: self)
        if let previous {
            for index in draft.fields.indices where previous.fields.indices.contains(index) {
                draft.fields[index].html = previous.fields[index].html
            }
            draft.tags = previous.tags
        }
        return draft
    }

    public func draft(editing note: Int64) throws -> NoteDraft {
        let note = try getNote(.with { $0.nid = note })
        return try NoteDraft(
            note: note, notetype: getNotetype(.with { $0.ntid = note.notetypeID }), deckID: nil,
            backend: self)
    }

    public enum DraftProblem: Equatable, Sendable {
        /// It can't be saved like this.
        case error(String)
        /// It can be, but probably shouldn't.
        case warning(String)
    }

    public func check(_ draft: NoteDraft) throws -> DraftProblem? {
        let note = try draft.updatedNote(self)
        switch try noteFieldsCheck(note).state {
        case .empty: return draft.isNew ? .error(tr.addingTheFirstFieldIsEmpty()) : nil
        case .missingCloze: return .warning(tr.addingYouHaveAClozeDeletionNote())
        case .notetypeNotCloze: return .warning(tr.addingClozeOutsideClozeNotetype())
        case .fieldNotCloze: return .warning(tr.addingClozeOutsideClozeField())
        // the desktop marks these while typing
        case .duplicate: return draft.isNew ? .warning(tr.iosDuplicateNote()) : nil
        case .normal, .UNRECOGNIZED: return nil
        }
    }

    /// Returns the ID of the note.
    @discardableResult
    public func save(_ draft: NoteDraft) throws -> Int64 {
        let note = try draft.updatedNote(self)
        if let deck = draft.deckID {
            return try addNote(
                .with {
                    $0.note = note
                    $0.deckID = deck
                }
            ).noteID
        }
        _ = try updateNotes(.with { $0.notes = [note] })
        return note.id
    }

    public func delete(note id: Int64) throws {
        _ = try removeNotes(.with { $0.noteIds = [id] })
    }

    /// Known tags that complete what was typed.
    public func tags(completing text: String) throws -> [String] {
        try completeTag(
            .with {
                $0.input = text
                $0.matchLimit = 20
            }
        ).tags
    }
}
