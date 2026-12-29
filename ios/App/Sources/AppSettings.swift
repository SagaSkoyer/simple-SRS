// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import Foundation
import Observation
import Security

/// The settings of this device, as opposed to those that sync.
@MainActor @Observable
final class AppSettings {
    /// Show Fail and Pass in place of the four buttons, as the desktop does.
    var twoButtons: Bool {
        didSet { UserDefaults.standard.set(twoButtons, forKey: "twoButtonReviews") }
    }

    /// Nil if not logged in.
    var account: SyncAccount? {
        didSet { if account != oldValue { Keychain.save(account) } }
    }

    init() {
        twoButtons = UserDefaults.standard.object(forKey: "twoButtonReviews") as? Bool ?? true
        account = Keychain.load()
    }
}

/// Keeps the key of the account, which is as good as a password.
private enum Keychain {
    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "sync-account",
        kSecAttrAccount as String: "default",
    ]

    static func load() -> SyncAccount? {
        var query = query
        query[kSecReturnData as String] = true
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
            let data = result as? Data
        else { return nil }
        return try? JSONDecoder().decode(SyncAccount.self, from: data)
    }

    static func save(_ account: SyncAccount?) {
        SecItemDelete(query as CFDictionary)
        guard let account, let data = try? JSONEncoder().encode(account) else { return }
        var item = query
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(item as CFDictionary, nil)
    }
}
