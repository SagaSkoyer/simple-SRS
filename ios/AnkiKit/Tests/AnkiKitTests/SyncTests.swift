// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

#if os(Linux) || os(macOS)
    import AnkiProto
    import Foundation
    import XCTest

    @testable import AnkiKit

    /// Syncs with a real server on this computer. ios/test-kit.sh builds it.
    final class SyncTests: CollectionTestCase {
        private var server: Process!
        private var serverFolder: URL!
        private var address = ""

        override func setUpWithError() throws {
            guard let path = ProcessInfo.processInfo.environment["ANKI_SYNC_SERVER"] else {
                throw XCTSkip("ANKI_SYNC_SERVER is not set")
            }
            try super.setUpWithError()
            serverFolder = Self.temporaryFolder()
            let port = Int.random(in: 20000..<60000)
            address = "http://127.0.0.1:\(port)/"
            server = Process()
            server.executableURL = URL(fileURLWithPath: path)
            server.environment = [
                "SYNC_USER1": "user:password", "SYNC_HOST": "127.0.0.1", "SYNC_PORT": "\(port)",
                "SYNC_BASE": serverFolder.path,
            ]
            server.standardOutput = FileHandle.nullDevice
            server.standardError = FileHandle.nullDevice
            try server.run()
        }

        override func tearDownWithError() throws {
            guard server != nil else { return }
            server.terminate()
            server.waitUntilExit()
            try? FileManager.default.removeItem(at: serverFolder)
            try super.tearDownWithError()
        }

        /// Logs in, waiting for the server to start.
        private func logIn(_ backend: Backend) throws -> SyncAccount {
            let deadline = Date().addingTimeInterval(20)
            while true {
                do {
                    return try backend.logIn(username: "user", password: "password", server: address)
                } catch let error as BackendError where error.kind == .networkError && Date() < deadline {
                    Thread.sleep(forTimeInterval: 0.1)
                }
            }
        }

        private func waitForMedia(_ backend: Backend) throws {
            let deadline = Date().addingTimeInterval(20)
            while try backend.mediaSyncStatus().active {
                XCTAssertLessThan(Date(), deadline)
                Thread.sleep(forTimeInterval: 0.05)
            }
        }

        func testWrongPasswordIsAnAuthError() throws {
            _ = try logIn(backend)
            XCTAssertThrowsError(
                try backend.logIn(username: "user", password: "wrong", server: address)
            ) { error in
                XCTAssertEqual((error as? BackendError)?.isSyncAuthError, true)
            }
        }

        func testCollectionGoesFromOneDeviceToAnother() throws {
            // the first device uploads all it has
            try addNote(["from the first", "b"])
            try Data("sound".utf8).write(to: folder.media.appendingPathComponent("a.mp3"))
            var account = try logIn(backend)
            var result = try backend.sync(account)
            XCTAssertEqual(result.next, .confirm(.upload))
            try backend.fullSync(.upload, after: result, folder: folder)
            try waitForMedia(backend)
            XCTAssertEqual(try backend.sync(account).next, .done)

            // the second downloads it
            let other = try Backend(languages: ["en"])
            let otherFolder = CollectionFolder(url: Self.temporaryFolder())
            defer { try? FileManager.default.removeItem(at: otherFolder.url) }
            try other.openCollection(in: otherFolder)
            account = try logIn(other)
            result = try other.sync(account)
            XCTAssertEqual(result.next, .confirm(.download))
            try other.fullSync(.download, after: result, folder: otherFolder)
            try waitForMedia(other)
            XCTAssertTrue(try XCTUnwrap(other.nextCard()).question.contains("from the first"))
            XCTAssertTrue(
                FileManager.default.fileExists(
                    atPath: otherFolder.media.appendingPathComponent("a.mp3").path))

            // and what it adds comes back without a full sync
            try addNote(["from the second", "b"], to: other)
            XCTAssertEqual(try other.sync(account).next, .done)
            try waitForMedia(other)
            XCTAssertEqual(try backend.sync(account).next, .done)
            try waitForMedia(backend)
            XCTAssertEqual(try nextCard().newCount, 2)
            try other.closeCollection()
        }
    }
#endif
