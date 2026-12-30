// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import Foundation
import XCTest

@testable import AnkiKit

final class WebTests: XCTestCase {
    private var root: URL!
    private var files: WebFiles!

    override func setUpWithError() throws {
        root = CollectionTestCase.temporaryFolder()
        for (path, text) in [
            "web/sveltekit/index.html":
                "<meta http-equiv=\"content-security-policy\" content=\"script-src 'self'\"><p>",
            "web/sveltekit/_app/a.js": "", "web/js/reviewer.js": "",
            "media/a b.jpg": "", "secret": "",
        ] {
            let url = root.appendingPathComponent(path)
            try FileManager.default.createDirectory(
                at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try text.write(to: url, atomically: true, encoding: .utf8)
        }
        files = WebFiles(
            assets: root.appendingPathComponent("web"), media: root.appendingPathComponent("media"))
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: root)
    }

    private func name(_ path: String) -> String? {
        if case .file(let url) = files.resolve(path: path) { return url.lastPathComponent }
        return nil
    }

    func testPathsAreFoundInTheirFolders() {
        XCTAssertEqual(name("/_app/a.js"), "a.js")
        XCTAssertEqual(name("/_anki/js/reviewer.js"), "reviewer.js")
        XCTAssertEqual(name("/a b.jpg"), "a b.jpg")
        XCTAssertNil(name("/missing.jpg"))
        XCTAssertNil(name("/"))
    }

    func testAppPagesHaveNoPolicyThatBlocksTheConnection() {
        XCTAssertEqual(
            files.resolve(path: "/deck-options/1"), .page(StandardPage.fontStyle + "<p>"))
    }

    func testFilesOutsideOfTheFoldersAreNotServed() throws {
        XCTAssertNil(files.resolve(path: "/../secret"))
        XCTAssertNil(files.resolve(path: "/_anki/../../secret"))
        try FileManager.default.createSymbolicLink(
            at: root.appendingPathComponent("media/link"),
            withDestinationURL: root.appendingPathComponent("secret"))
        XCTAssertNil(files.resolve(path: "/link"))
    }

    func testRangeHeaders() {
        XCTAssertEqual(WebFiles.range(header: "bytes=0-1", size: 10), 0..<2)
        XCTAssertEqual(WebFiles.range(header: "bytes=4-", size: 10), 4..<10)
        XCTAssertEqual(WebFiles.range(header: "bytes=4-99", size: 10), 4..<10)
        XCTAssertEqual(WebFiles.range(header: "bytes=-3", size: 10), 7..<10)
        XCTAssertNil(WebFiles.range(header: "bytes=10-", size: 10))
        XCTAssertNil(WebFiles.range(header: "bytes=5-2", size: 10))
        XCTAssertNil(WebFiles.range(header: nil, size: 10))
    }

    func testCardsCanNotReachTheCollection() {
        XCTAssertTrue(WebAPI.isAllowed("setSchedulingStates", .card))
        for method in ["graphs", "setConfigJson", "updateDeckConfigs", "getConfigJson"] {
            XCTAssertFalse(WebAPI.isAllowed(method, .card))
            XCTAssertTrue(WebAPI.isAllowed(method, .trusted))
        }
        XCTAssertFalse(WebAPI.isAllowed("removeNotes", .trusted))
    }

    func testEveryAllowedMethodExists() {
        let known = Set(Backend.methodsByName.keys).union(WebAPI.appMethods)
        XCTAssertEqual(WebAPI.trustedMethods.subtracting(known), [])
        XCTAssertEqual(WebAPI.cardMethods.subtracting(known), [])
    }
}
