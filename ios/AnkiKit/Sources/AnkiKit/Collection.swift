// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

/// The folder the collection is kept in.
public struct CollectionFolder: Sendable {
    public let url: URL

    public init(url: URL) {
        self.url = url
    }

    public var collection: URL { url.appendingPathComponent("collection.anki2") }
    public var media: URL { url.appendingPathComponent("collection.media", isDirectory: true) }
    public var mediaDatabase: URL { url.appendingPathComponent("collection.media.db2") }
    public var backups: URL { url.appendingPathComponent("backups", isDirectory: true) }
}

/// Shorthand for what the screens need from the core.
extension Backend {
    // MARK: Opening

    public func openCollection(in folder: CollectionFolder) throws {
        for directory in [folder.url, folder.media, folder.backups] {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        }
        var request = Anki_Collection_OpenCollectionRequest()
        request.collectionPath = folder.collection.path
        request.mediaFolderPath = folder.media.path
        request.mediaDbPath = folder.mediaDatabase.path
        try openCollection(request)
    }

    public func closeCollection() throws {
        try closeCollection(Anki_Collection_CloseCollectionRequest())
    }

    /// Makes a backup if it is time for one, or if `force` is set.
    public func backUp(to folder: CollectionFolder, force: Bool, wait: Bool) throws {
        var request = Anki_Collection_CreateBackupRequest()
        request.backupFolder = folder.backups.path
        request.force = force
        request.waitForCompletion = wait
        _ = try createBackup(request)
    }

    // MARK: Config

    /// A value from the collection's config, or nil if it is not set.
    public func config(_ key: String) throws -> JSONValue? {
        do {
            let value = try JSONValue(data: getConfigJson(.with { $0.val = key }).json)
            return value == .null ? nil : value
        } catch let error as BackendError where error.kind == .notFoundError {
            return nil
        }
    }

    public func setConfig(_ key: String, _ value: JSONValue) throws {
        _ = try setConfigJson(
            .with {
                $0.key = key
                $0.valueJson = try value.data()
            })
    }

    public func deleteConfig(_ key: String) throws {
        _ = try removeConfig(.with { $0.val = key })
    }

    public func configBool(_ key: Anki_Config_ConfigKey.BoolEnum) throws -> Bool {
        try getConfigBool(.with { $0.key = key }).val
    }

    public func configString(_ key: Anki_Config_ConfigKey.StringEnum) throws -> String {
        try getConfigString(.with { $0.key = key }).val
    }

    // MARK: Decks

    public struct DeckName: Identifiable, Hashable, Sendable {
        public let id: Int64
        public let name: String

        public init(id: Int64, name: String) {
            self.id = id
            self.name = name
        }

        /// The name without those of the decks above it.
        public var basename: String { name.components(separatedBy: "::").last ?? name }
        /// How many decks this one is inside of.
        public var level: Int { name.components(separatedBy: "::").count - 1 }
        /// The names of the decks above this one, outermost first.
        public var parentNames: [String] {
            let parts = name.components(separatedBy: "::")
            return (1..<max(parts.count, 1)).map { parts[..<$0].joined(separator: "::") }
        }
    }

    /// The decks cards can be added to, each before its subdecks. An empty
    /// default deck is left out unless asked for.
    public func normalDecks(includingEmptyDefault: Bool = false) throws -> [DeckName] {
        try getDeckNames(
            .with {
                $0.skipEmptyDefault = !includingEmptyDefault
                $0.includeFiltered = false
            }
        ).entries.map { DeckName(id: $0.id, name: $0.name) }
    }

    public func topLevelDecks() throws -> [DeckName] {
        try normalDecks().filter { $0.level == 0 }
    }

    public func deck(_ id: Int64) throws -> Anki_Decks_Deck {
        try getDeck(.with { $0.did = id })
    }

    @discardableResult
    public func addDeck(named name: String) throws -> Int64 {
        var deck = try newDeck()
        deck.name = name
        return try addDeck(deck).id
    }

    public func rename(deck id: Int64, to name: String) throws {
        _ = try renameDeck(
            .with {
                $0.deckID = id
                $0.newName = name
            })
    }

    /// Deletes a deck with its subdecks and cards. The cards of a filtered deck
    /// go back to where they came from.
    public func delete(deck id: Int64) throws {
        _ = try removeDecks(.with { $0.dids = [id] })
    }

    public func selectDeck(_ id: Int64) throws {
        _ = try setCurrentDeck(.with { $0.did = id })
    }

    public func deckConfig(_ id: Int64) throws -> Anki_DeckConfig_DeckConfig.Config {
        // falls back to the default preset if it is missing
        try getDeckConfig(.with { $0.dcid = id }).config
    }

    /// The preset of the deck a card is in, or came from if it is in a
    /// filtered deck.
    public func deckConfig(for card: Anki_Cards_Card) throws -> Anki_DeckConfig_DeckConfig.Config {
        let home = card.originalDeckID != 0 ? card.originalDeckID : card.deckID
        return try deckConfig(deck(home).normal.configID)
    }

    // MARK: Undo

    /// What can be undone, or nil.
    public func undoLabel() throws -> String? {
        let label = try getUndoStatus().undo
        // opening a deck counts as a change, but is not one to take back
        return label.isEmpty || label == tr.browsingSelectDeck() ? nil : label
    }
}
