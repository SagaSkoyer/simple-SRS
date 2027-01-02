// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

// The settings of the time budgets, kept in the collection's config, so they
// sync. The format is that of rslib/src/scheduler/time_budget and
// qt/aqt/time_budget.py; keep them in step.

/// The groups of cards a session draws from.
public enum CardGroup: String, CaseIterable, Sendable, Identifiable {
    case newCards = "new"
    case firstReview
    /// Cards already answered today whose latest answer was Again.
    case reReview
    /// Cards already answered today whose latest answer was a pass.
    case rePassed

    public var id: String { rawValue }

    /// Each group once: those in `order` first, then the rest. Passed cards
    /// follow the failed ones if left out, as the two were one group before.
    public static func complete(_ order: [CardGroup]) -> [CardGroup] {
        var out: [CardGroup] = []
        for group in order + allCases where !out.contains(group) {
            out.append(group)
            if group == .reReview && !order.contains(.rePassed) {
                out.append(.rePassed)
            }
        }
        return out
    }

    private static func withoutPassed(_ order: [CardGroup]) -> [CardGroup] {
        complete(order).filter { $0 != .rePassed }
    }

    private static func groups(from json: JSONValue?) -> [CardGroup]? {
        json?.array.map { $0.compactMap { $0.string.flatMap { CardGroup(rawValue: $0) } } }
    }

    /// The stored order, if any; see `stored_order` in rslib. `withPassed` is
    /// out of date if an older version has changed `order` since.
    static func order(from json: JSONValue?, withPassed: JSONValue?) -> [CardGroup]? {
        guard let order = groups(from: json) else { return nil }
        if let full = groups(from: withPassed), withoutPassed(full) == withoutPassed(order) {
            return complete(full)
        }
        return complete(order)
    }

    /// Versions that do not know passed cards as a group fail to read all of
    /// the settings if "order" has them, so they are only in a key of their own.
    static func json(of order: [CardGroup]) -> (order: JSONValue, withPassed: JSONValue) {
        func array(_ groups: [CardGroup]) -> JSONValue { .array(groups.map { .string($0.rawValue) }) }
        return (array(withoutPassed(order)), array(complete(order)))
    }

    public func label(_ tr: Tr) -> String {
        switch self {
        case .firstReview: tr.qtMiscTimeBudgetFirstReview()
        case .newCards: tr.qtMiscTimeBudgetNewCards()
        case .reReview: tr.qtMiscTimeBudgetReReview()
        case .rePassed: tr.qtMiscTimeBudgetReReviewPassed()
        }
    }
}

/// What one deck uses in place of the shared settings. What is nil follows
/// them.
public struct DeckOverrides: Equatable, Sendable {
    public var maxPassesPerCard: Int?
    public var minDR: Int?
    public var maxDR: Int?
    public var idealMin: Int?
    public var idealMax: Int?
    public var order: [CardGroup]?
    /// Minutes for each day of the week, Monday first.
    public var weekdayMinutes: [Int]?
    /// Keys of newer versions, which are kept as they are.
    var unknown: [String: JSONValue] = [:]

    public init() {}

    init(json: JSONValue?) {
        guard var object = json?.object else { return }
        func take(_ key: String) -> JSONValue? {
            let value = object.removeValue(forKey: key)
            return value == .null ? nil : value
        }
        maxPassesPerCard = take("dailyPassLimit")?.int
        minDR = take("minDr")?.int
        maxDR = take("maxDr")?.int
        idealMin = take("idealMin")?.int
        idealMax = take("idealMax")?.int
        order = CardGroup.order(from: take("order"), withPassed: take("orderWithPassed"))
        if let days = take("weekdayMinutes")?.array?.prefix(7) {
            let minutes = days.compactMap(\.int)
            weekdayMinutes = minutes.count == days.count ? minutes : nil
        }
        // Settings of older versions: limits on reviews start from the default again.
        for key in ["maxReviewsPerCard", "maxPassesPerCard", "limitNewCards"] { _ = take(key) }
        unknown = object
    }

    var json: [String: JSONValue] {
        var out = unknown
        out["dailyPassLimit"] = maxPassesPerCard.map { JSONValue($0) }
        out["minDr"] = minDR.map { JSONValue($0) }
        out["maxDr"] = maxDR.map { JSONValue($0) }
        out["idealMin"] = idealMin.map { JSONValue($0) }
        out["idealMax"] = idealMax.map { JSONValue($0) }
        if let order {
            let json = CardGroup.json(of: order)
            out["order"] = json.order
            out["orderWithPassed"] = json.withPassed
        }
        out["weekdayMinutes"] = weekdayMinutes.map { .array($0.map { JSONValue($0) }) }
        return out
    }

    /// Whether any of the shared settings is replaced.
    public var anySet: Bool {
        var known = self
        known.unknown = [:]
        return known != DeckOverrides()
    }

    /// The least and most time any day of the week is given.
    public var minutesRange: ClosedRange<Int>? {
        guard let low = weekdayMinutes?.min(), let high = weekdayMinutes?.max() else { return nil }
        return low...high
    }
}

public struct DeckBudget: Equatable, Sendable {
    public var enabled: Bool
    public var minutes: Int
    public var overrides: DeckOverrides

    public init(enabled: Bool = true, minutes: Int = TimeBudgetSettings.defaultMinutes, overrides: DeckOverrides = .init()) {
        self.enabled = enabled
        self.minutes = minutes
        self.overrides = overrides
    }
}

/// The time per deck, and the limits shared by all enabled decks.
public struct TimeBudgetSettings: Equatable, Sendable {
    public static let configKey = "rwkvTimeBudget"
    public static let defaultMinutes = 30
    public static let maxMinutes = 24 * 60
    public static let maxNewPerDay = 9999
    /// Stored for no limit on the passes or the total reviews of a card, which
    /// is shown as ∞.
    public static let noReviewCap = 9999

    public var decks: [Int64: DeckBudget] = [:]
    public var maxPassesPerCard = noReviewCap
    /// Only set on desktop, and kept when saving here.
    public var maxTotalReviewsPerCard = noReviewCap
    public var minDR = 60
    public var maxDR = 95
    public var idealMin = 80
    public var idealMax = 90
    public var order = CardGroup.allCases
    /// New cards, then all reviews by predicted recall, in place of `order`.
    public var newThenByRecall = false

    public init() {}

    init(json: JSONValue?) {
        guard let json else { return }
        for (id, deck) in json["decks"]?.object ?? [:] {
            guard let id = Int64(id), deck.object != nil else { continue }
            decks[id] = DeckBudget(
                enabled: deck["enabled"]?.bool ?? true,
                minutes: deck["minutes"]?.int ?? Self.defaultMinutes,
                overrides: DeckOverrides(json: deck["overrides"]))
        }
        maxPassesPerCard = json["dailyPassLimit"]?.int ?? maxPassesPerCard
        maxTotalReviewsPerCard = json["dailyReviewLimit"]?.int ?? maxTotalReviewsPerCard
        minDR = json["minDr"]?.int ?? minDR
        maxDR = json["maxDr"]?.int ?? maxDR
        idealMin = json["idealMin"]?.int ?? idealMin
        idealMax = json["idealMax"]?.int ?? idealMax
        order = CardGroup.order(from: json["order"], withPassed: json["orderWithPassed"]) ?? order
        newThenByRecall = json["newThenByRecall"]?.bool ?? false
    }

    var json: JSONValue {
        let decks = decks.map { id, deck in
            var out: [String: JSONValue] = [
                "enabled": .bool(deck.enabled), "minutes": JSONValue(deck.minutes),
            ]
            let overrides = deck.overrides.json
            if !overrides.isEmpty {
                out["overrides"] = .object(overrides)
            }
            return (String(id), JSONValue.object(out))
        }
        let order = CardGroup.json(of: order)
        return .object([
            "decks": .object(Dictionary(uniqueKeysWithValues: decks)),
            "dailyPassLimit": JSONValue(maxPassesPerCard),
            "dailyReviewLimit": JSONValue(maxTotalReviewsPerCard),
            "minDr": JSONValue(minDR),
            "maxDr": JSONValue(maxDR),
            "idealMin": JSONValue(idealMin),
            "idealMax": JSONValue(idealMax),
            "order": order.order,
            "orderWithPassed": order.withPassed,
            "newThenByRecall": .bool(newThenByRecall),
        ])
    }

    public var anyDeckEnabled: Bool { decks.values.contains(where: \.enabled) }

    /// Which band is upside down once a deck's overrides are applied, if any.
    public enum BandProblem: Sendable {
        case dr, ideal

        public func message(_ tr: Tr) -> String {
            switch self {
            case .dr: tr.qtMiscTimeBudgetMinAboveMax()
            case .ideal: tr.qtMiscTimeBudgetIdealMinAboveMax()
            }
        }
    }

    public func problem(with overrides: DeckOverrides = .init()) -> BandProblem? {
        if overrides.minDR ?? minDR > overrides.maxDR ?? maxDR {
            return .dr
        }
        if overrides.idealMin ?? idealMin > overrides.idealMax ?? idealMax {
            return .ideal
        }
        return nil
    }
}

/// What was chosen in the onboarding.
public struct StudySetup: Equatable, Sendable {
    public static let configKey = "studySetup"

    /// Nil until answered.
    public var usedAnki: Bool?
    /// The time of each top-level deck without one of its own. Nil gives such
    /// decks no budget.
    public var defaultMinutes: Int?

    public init() {}

    init(json: JSONValue?) {
        usedAnki = json?["usedAnki"]?.bool
        defaultMinutes = json?["defaultMinutes"]?.int
    }

    var json: JSONValue {
        .object([
            "usedAnki": JSONValue(usedAnki),
            "defaultMinutes": JSONValue(defaultMinutes),
        ])
    }
}

/// The RWKV settings that apply outside of time budgets.
public struct RwkvOptions: Equatable, Sendable {
    public static let configKey = "rwkvOptions"
    static let pulledTodayKey = "rwkvPulledToday"
    static let showRetrievabilityKey = "showRetrievability"
    static let endlessModeKey = "endlessMode"
    static let endlessCapsKey = "endlessReviewCaps"

    /// Pick the due cards once a day, instead of as cards are answered.
    public var oncePerDay = false

    public init() {}

    init(json: JSONValue?) {
        oncePerDay = json?["oncePerDay"]?.bool ?? false
    }

    var json: JSONValue {
        .object(["oncePerDay": .bool(oncePerDay)])
    }
}

/// How many times a card may be answered per day in the endless mode.
/// `noCap` is no limit.
public struct EndlessCaps: Equatable, Sendable {
    /// The caps that can be entered.
    public static let range = 1...99
    /// Stored for no limit, which is shown as ∞.
    public static let noCap = 99_999

    /// On the day the card was introduced, counting its introduction.
    public var firstDay = EndlessCaps.noCap
    /// On every day after that.
    public var laterDays = EndlessCaps.noCap

    public init(firstDay: Int = EndlessCaps.noCap, laterDays: Int = EndlessCaps.noCap) {
        self.firstDay = firstDay
        self.laterDays = laterDays
    }

    init(json: JSONValue?) {
        // older versions stored 0 for no limit
        func cap(_ key: String) -> Int {
            let value = json?[key]?.int ?? 0
            return value == 0 ? EndlessCaps.noCap : value
        }
        firstDay = cap("firstDay")
        laterDays = cap("laterDays")
    }

    var json: JSONValue {
        .object(["firstDay": JSONValue(firstDay), "laterDays": JSONValue(laterDays)])
    }
}

/// A deck's limit of new cards per day.
public struct DeckNewLimit: Identifiable, Equatable, Sendable {
    public let deck: Backend.DeckName
    /// The limit of the deck's preset.
    public let preset: Int
    /// The deck's own limit, used in place of the preset's.
    public var own: Int?
    /// A limit for today alone, used in place of both.
    public let today: Int?

    public var id: Int64 { deck.id }
    public var limit: Int { own ?? preset }

    /// The deck above this one that holds it below its own limit, if any.
    public func cappingParent(in limits: [DeckNewLimit]) -> DeckNewLimit? {
        let parents = Set(deck.parentNames)
        let lowest = limits.filter { parents.contains($0.deck.name) }.min { $0.limit < $1.limit }
        return lowest.flatMap { $0.limit < limit ? $0 : nil }
    }
}

extension Backend {
    public func timeBudgetSettings() throws -> TimeBudgetSettings {
        TimeBudgetSettings(json: try config(TimeBudgetSettings.configKey))
    }

    public func save(_ settings: TimeBudgetSettings) throws {
        try setConfig(TimeBudgetSettings.configKey, settings.json)
    }

    public func studySetup() throws -> StudySetup {
        StudySetup(json: try config(StudySetup.configKey))
    }

    public func save(_ setup: StudySetup) throws {
        try setConfig(StudySetup.configKey, setup.json)
    }

    public func rwkvOptions() throws -> RwkvOptions {
        RwkvOptions(json: try config(RwkvOptions.configKey))
    }

    public func save(_ options: RwkvOptions) throws {
        try setConfig(RwkvOptions.configKey, options.json)
    }

    public func showsRetrievability() throws -> Bool {
        try config(RwkvOptions.showRetrievabilityKey)?.bool ?? false
    }

    public func setShowsRetrievability(_ value: Bool) throws {
        try setConfig(RwkvOptions.showRetrievabilityKey, .bool(value))
    }

    public func endlessMode() throws -> Bool {
        try config(RwkvOptions.endlessModeKey)?.bool ?? false
    }

    public func setEndlessMode(_ value: Bool) throws {
        try setConfig(RwkvOptions.endlessModeKey, .bool(value))
    }

    public func endlessCaps() throws -> EndlessCaps {
        EndlessCaps(json: try config(RwkvOptions.endlessCapsKey))
    }

    public func save(_ caps: EndlessCaps) throws {
        try setConfig(RwkvOptions.endlessCapsKey, caps.json)
    }

    /// The new card limit of every normal deck, each before its subdecks.
    public func newCardLimits() throws -> [DeckNewLimit] {
        let day = try schedTimingToday().daysElapsed
        var presets: [Int64: Int] = [:]
        return try normalDecks().map { name in
            let deck = try deck(name.id).normal
            if presets[deck.configID] == nil {
                presets[deck.configID] = Int(try deckConfig(deck.configID).newPerDay)
            }
            return DeckNewLimit(
                deck: name,
                preset: presets[deck.configID] ?? 0,
                own: deck.hasNewLimit ? Int(deck.newLimit) : nil,
                today: deck.hasNewLimitToday && deck.newLimitToday.today == day
                    ? Int(deck.newLimitToday.limit) : nil)
        }
    }

    /// Gives a deck a new card limit of its own, or nil to use its preset's.
    public func setNewCardLimit(deck id: Int64, to limit: Int?) throws {
        var deck = try deck(id)
        if let limit {
            deck.normal.newLimit = UInt32(limit)
        } else {
            deck.normal.clearNewLimit()
        }
        _ = try updateDeck(deck)
    }
}

/// Remaining study time, as text.
public enum BudgetStatus {
    public static func recall(_ value: Float) -> String {
        "\(Int((value * 100).rounded()))%"
    }

    /// Whether anything is left to study, as far as is known.
    public static func hasAny(_ deck: Anki_Scheduler_TimeBudgetStatusResponse.Deck) -> Bool {
        deck.endless ? deck.hasLowestRecall : !deck.done && deck.remainingSecs > 0
    }

    /// The time left, or 0 min once nothing is left to study today. In the
    /// endless mode, the lowest predicted recall.
    public static func text(_ deck: Anki_Scheduler_TimeBudgetStatusResponse.Deck, _ tr: Tr) -> String {
        if deck.endless {
            return deck.hasLowestRecall ? recall(deck.lowestRecall) : "–"
        }
        return remaining(secs: deck.done ? 0 : Int(deck.remainingSecs), tr)
    }

    public static func remaining(secs: Int, _ tr: Tr) -> String {
        let minutes = max(0, (secs + 59) / 60)
        return tr.qtMiscTimeBudgetMinutesLeft(minutes: String(minutes)).withoutIsolation
    }
}
