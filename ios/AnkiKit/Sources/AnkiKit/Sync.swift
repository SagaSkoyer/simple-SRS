// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

/// The account to sync with. The key takes the place of the password.
public struct SyncAccount: Codable, Equatable, Sendable {
    public var username: String
    public var key: String
    /// The address of a server other than AnkiWeb.
    public var customServer: String?
    /// The address AnkiWeb told us to use.
    public var assignedServer: String?

    public init(username: String, key: String, customServer: String? = nil, assignedServer: String? = nil) {
        self.username = username
        self.key = key
        self.customServer = customServer
        self.assignedServer = assignedServer
    }

    var auth: Anki_Sync_SyncAuth {
        .with {
            $0.hkey = key
            if let server = assignedServer ?? customServer {
                $0.endpoint = server
            }
            $0.ioTimeoutSecs = 60
        }
    }
}

public enum SyncDirection: Sendable {
    case upload, download
}

/// What is left to do after the changes of both sides were compared.
public struct SyncResult: Sendable {
    public enum Next: Equatable, Sendable {
        case done
        /// One side is empty, so only one direction makes sense, but have the
        /// user confirm it.
        case confirm(SyncDirection)
        /// Both sides changed in ways that can't be merged.
        case choose
    }

    public let next: Next
    /// To be shown to the user, if not empty.
    public let serverMessage: String
    /// The account, with a new address if the server gave one.
    public let account: SyncAccount
    let mediaUSN: Int32
}

/// How far along something is.
public struct SyncProgress: Equatable, Sendable {
    public var text = ""
    /// From 0 to 1, if known.
    public var fraction: Double?

    public init(text: String = "", fraction: Double? = nil) {
        self.text = text
        self.fraction = fraction
    }
}

extension BackendError {
    /// Whether the user has to log in again.
    public var isSyncAuthError: Bool { kind == .syncAuthError }
}

extension Backend {
    /// - Parameter server: the address of a server other than AnkiWeb
    public func logIn(username: String, password: String, server: String?) throws -> SyncAccount {
        let auth = try syncLogin(
            .with {
                $0.username = username
                $0.password = password
                if let server { $0.endpoint = server }
            })
        return SyncAccount(username: username, key: auth.hkey, customServer: server)
    }

    /// Exchanges changes with the server. Once it is done, the media are synced
    /// on their own; see `mediaSyncStatus`.
    public func sync(_ account: SyncAccount) throws -> SyncResult {
        let response = try syncCollection(
            .with {
                $0.auth = account.auth
                $0.syncMedia = true
            })
        var account = account
        if response.hasNewEndpoint {
            account.assignedServer = response.newEndpoint
        }
        let next: SyncResult.Next =
            switch response.required {
            case .noChanges, .normalSync, .UNRECOGNIZED: .done
            case .fullDownload: .confirm(.download)
            case .fullUpload: .confirm(.upload)
            case .fullSync: .choose
            }
        return SyncResult(
            next: next, serverMessage: response.serverMessage, account: account,
            mediaUSN: response.serverMediaUsn)
    }

    /// Replaces the whole collection here or on the server. The media are
    /// synced afterwards.
    public func fullSync(
        _ direction: SyncDirection, after result: SyncResult, folder: CollectionFolder
    ) throws {
        if direction == .download {
            try backUp(to: folder, force: true, wait: true)
        }
        // the core closes the collection for this, and opens it again
        try fullUploadOrDownload(
            .with {
                $0.auth = result.account.auth
                $0.upload = direction == .upload
                $0.serverUsn = result.mediaUSN
            })
    }

    /// The progress of whatever the core is busy with.
    public func currentProgress() -> SyncProgress? {
        guard let progress = try? latestProgress() else { return nil }
        switch progress.value {
        case .normalSync(let sync):
            return SyncProgress(
                text: [sync.stage, sync.added, sync.removed].filter { !$0.isEmpty }
                    .joined(separator: "\n").withoutIsolation)
        case .fullSync(let sync):
            // checked by the other side once it is all there
            let finished = sync.transferred == sync.total
            return SyncProgress(
                text: finished ? tr.syncChecking() : "",
                fraction: sync.total == 0 ? nil : Double(sync.transferred) / Double(sync.total))
        case .computeParams(let params):
            let preset = tr.deckConfigOptimizingPreset(
                currentCount: Int(params.currentPreset), totalCount: Int(params.totalPresets))
            return SyncProgress(
                text: preset.withoutIsolation,
                fraction: params.total == 0 ? nil : Double(params.current) / Double(params.total))
        case .computeMemory(let memory):
            return SyncProgress(
                text: memory.label.withoutIsolation,
                fraction: memory.totalCards == 0
                    ? nil : Double(memory.currentCards) / Double(memory.totalCards))
        default:
            return nil
        }
    }
}
