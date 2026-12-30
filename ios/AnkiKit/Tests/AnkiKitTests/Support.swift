// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation
import XCTest

@testable import AnkiKit

/// A test with an empty collection of its own.
class CollectionTestCase: XCTestCase {
    private(set) var backend: Backend!
    private(set) var folder: CollectionFolder!

    override func setUpWithError() throws {
        folder = CollectionFolder(url: Self.temporaryFolder())
        backend = try Backend(languages: ["en"])
        try backend.openCollection(in: folder)
    }

    override func tearDownWithError() throws {
        try? backend.closeCollection()
        backend = nil
        try? FileManager.default.removeItem(at: folder.url)
    }

    static func temporaryFolder() -> URL {
        FileManager.default.temporaryDirectory
            .appendingPathComponent("AnkiKitTests-\(UUID().uuidString)", isDirectory: true)
    }

    func notetypeID(named name: String, _ backend: Backend? = nil) throws -> Int64 {
        try XCTUnwrap((backend ?? self.backend).notetypes().first { $0.name == name }?.id)
    }

    /// Adds a note, in the default deck unless told otherwise.
    @discardableResult
    func addNote(
        _ fields: [String], notetype: String = "Basic", deck: Int64 = 1, tags: [String] = [],
        to backend: Backend? = nil
    ) throws -> Int64 {
        let backend = backend ?? self.backend!
        var draft = try backend.newDraft(
            notetype: notetypeID(named: notetype, backend), deck: deck)
        for (index, field) in fields.enumerated() {
            draft.fields[index].html = field
        }
        draft.tags = tags
        return try backend.save(draft)
    }

    func nextCard() throws -> StudyCard {
        try XCTUnwrap(backend.nextCard())
    }

    func setTemplate(notetype name: String, question: String? = nil, answer: String? = nil) throws {
        var notetype = try backend.getNotetype(.with { $0.ntid = try notetypeID(named: name) })
        if let question { notetype.templates[0].config.qFormat = question }
        if let answer { notetype.templates[0].config.aFormat = answer }
        _ = try backend.updateNotetype(notetype)
    }
}
