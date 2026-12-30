// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

/// What the deck list shows.
public struct DeckList: Sendable {
    public struct Row: Identifiable, Equatable, Sendable {
        public enum Status: Equatable, Sendable {
            case counts(new: Int, learning: Int, review: Int)
            /// The deck has a time budget. `left` is false if nothing is.
            case budget(text: String, left: Bool)
            /// The deck is studied with the budget of one above it.
            case inParentBudget
        }

        public let id: Int64
        public let name: String
        public let fullName: String
        /// How many decks it is inside of.
        public let level: Int
        public let hasSubdecks: Bool
        public let collapsed: Bool
        public let filtered: Bool
        public private(set) var status: Status

        public func with(status: Status) -> Row {
            var row = self
            row.status = status
            return row
        }
    }

    public var rows: [Row] = []
    public var studiedToday = ""
    /// Whether the status is only right once RWKV has looked at the cards; see
    /// `Backend.deckList(checked:)`.
    public var needsCheck = false

    public init() {}

    init(
        tree: Anki_Decks_DeckTreeNode,
        budgets: [Int64: Anki_Scheduler_TimeBudgetStatusResponse.Deck], tr: Tr
    ) {
        func add(_ node: Anki_Decks_DeckTreeNode, parent: String?, inBudget: Bool) {
            let fullName = parent.map { "\($0)::\(node.name)" } ?? node.name
            let budget = node.filtered ? nil : budgets[node.deckID]
            let status: Row.Status =
                if let budget {
                    .budget(text: BudgetStatus.text(budget, tr), left: BudgetStatus.hasAny(budget))
                } else if inBudget && !node.filtered {
                    .inParentBudget
                } else {
                    .counts(
                        new: Int(node.newCount), learning: Int(node.learnCount),
                        review: Int(node.reviewCount))
                }
            rows.append(
                Row(
                    id: node.deckID, name: node.name, fullName: fullName,
                    level: Int(node.level) - 1, hasSubdecks: !node.children.isEmpty,
                    collapsed: node.collapsed, filtered: node.filtered, status: status))
            if !node.collapsed {
                for child in node.children {
                    add(child, parent: fullName, inBudget: inBudget || budget != nil)
                }
            }
        }
        for child in tree.children {
            add(child, parent: nil, inBudget: false)
        }
    }
}

extension Backend {
    /// - Parameter checked: also have RWKV work out which decks have nothing
    ///   left. It may go through the review log first, so show the list without
    ///   it until this is done.
    public func deckList(checked: Bool) throws -> DeckList {
        let budgets = try timeBudgetStatus(.with { $0.checkDone = checked }).decks
        let now = Int64(Date().timeIntervalSince1970)
        var list = DeckList(
            tree: try deckTree(.with { $0.now = now }),
            budgets: Dictionary(uniqueKeysWithValues: budgets.map { ($0.deckID, $0) }),
            tr: tr)
        list.studiedToday = try studiedToday().val.withoutIsolation
        list.needsCheck = try !checked && (!budgets.isEmpty || rwkvOptions().allDecks)
        return list
    }

    public func setCollapsed(_ collapsed: Bool, deck id: Int64) throws {
        _ = try setDeckCollapsed(
            .with {
                $0.deckID = id
                $0.collapsed = collapsed
                $0.scope = .reviewer
            })
    }

    /// The time left of the budget that covers a deck, in seconds, or nil if
    /// there is none.
    public func budgetSecondsLeft(deck id: Int64) throws -> Int? {
        let budgets = try timeBudgetStatus(.init()).decks.filter { !$0.endless }
        guard !budgets.isEmpty else { return nil }
        let deck = try deck(id)
        guard case .normal = deck.kind else { return nil }
        let name = DeckName(id: id, name: deck.name)
        let names = Set([name.name] + name.parentNames)
        // the innermost one applies
        let covering = try normalDecks(includingEmptyDefault: true)
            .filter { names.contains($0.name) }
            .sorted { $0.level > $1.level }
        for deck in covering {
            if let budget = budgets.first(where: { $0.deckID == deck.id }) {
                return Int(budget.remainingSecs)
            }
        }
        return nil
    }
}
