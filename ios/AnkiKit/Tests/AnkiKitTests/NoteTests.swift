// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation
import XCTest

@testable import AnkiKit

final class NoteTests: CollectionTestCase {
    func testEditingKeepsMediaNamesReadableInTheCollection() throws {
        let id = try addNote(["<img src=\"my cat.jpg\">", "b"])

        var draft = try backend.draft(editing: id)
        XCTAssertFalse(draft.isNew)
        XCTAssertEqual(draft.fields[0].html, "<img src=\"my%20cat.jpg\">")
        draft.fields[1].html = "changed"
        draft.tags = NoteDraft.splitTags(" one  two ")
        try backend.save(draft)

        let note = try backend.getNote(.with { $0.nid = id })
        XCTAssertEqual(note.fields, ["<img src=\"my cat.jpg\">", "changed"])
        XCTAssertEqual(note.tags, ["one", "two"])
    }

    func testEmptyFirstFieldCanNotBeAdded() throws {
        var draft = try backend.newDraft(notetype: notetypeID(named: "Basic"), deck: 1)
        draft.fields[0].html = "<br>"
        guard case .error = try backend.check(draft) else {
            return XCTFail("expected an error")
        }
        draft.fields[0].html = "a"
        XCTAssertNil(try backend.check(draft))
    }

    func testClozeWithoutDeletionIsWarnedAbout() throws {
        var draft = try backend.newDraft(notetype: notetypeID(named: "Cloze"), deck: 1)
        XCTAssertTrue(draft.isCloze)
        draft.fields[0].html = "text"
        guard case .warning = try backend.check(draft) else {
            return XCTFail("expected a warning")
        }
        draft.fields[0].html = "{{c1::text}} {{c3::more}}"
        XCTAssertNil(try backend.check(draft))
        XCTAssertEqual(draft.nextClozeNumber(), 4)
    }

    func testChangingNotetypeKeepsWhatWasTyped() throws {
        var draft = try backend.newDraft(notetype: notetypeID(named: "Basic"), deck: 1)
        draft.fields[0].html = "typed"
        draft.tags = ["tag"]
        let changed = try backend.newDraft(
            notetype: notetypeID(named: "Cloze"), deck: 1, keeping: draft)
        XCTAssertEqual(changed.fields[0].html, "typed")
        XCTAssertEqual(changed.tags, ["tag"])
    }

    func testKnownTagsAreCompleted() throws {
        try addNote(["a", "b"], tags: ["biology", "history"])
        XCTAssertEqual(try backend.tags(completing: "bio"), ["biology"])
    }
}
