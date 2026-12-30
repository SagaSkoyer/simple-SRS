// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

// A monthly reminder to optimize the FSRS parameters of all presets. What was
// answered is kept in the collection's config, so one answer counts for all
// devices; see qt/aqt/monthly_optimize.py.

public enum MonthlyOptimize {
    static let lastOptimizeKey = "lastFsrsOptimize"
    static let snoozedMonthKey = "fsrsOptimizeSnoozedMonth"

    /// The month of a study day, as 2026-12.
    /// - Parameter nextDayAt: when the current study day ends
    static func month(nextDayAt: Int64, daysAgo: Int, calendar: Calendar = .init(identifier: .gregorian)) -> String {
        let end = Date(timeIntervalSince1970: TimeInterval(nextDayAt))
        let day = calendar.date(byAdding: .day, value: -1 - daysAgo, to: end) ?? end
        let parts = calendar.dateComponents([.year, .month], from: day)
        let month = String(parts.month ?? 0)
        return "\(parts.year ?? 0)-\(month.count < 2 ? "0" : "")\(month)"
    }
}

extension Backend {
    /// Whether to ask: once a month, if there is anything to optimize.
    public func isOptimizationDue() throws -> Bool {
        guard try config("fsrs")?.bool ?? false else { return false }
        let timing = try schedTimingToday()
        let month = MonthlyOptimize.month(nextDayAt: timing.nextDayAt, daysAgo: 0)
        if let last = try config(MonthlyOptimize.lastOptimizeKey)?.int,
            MonthlyOptimize.month(nextDayAt: timing.nextDayAt, daysAgo: Int(timing.daysElapsed) - last) == month
        {
            return false
        }
        if try config(MonthlyOptimize.snoozedMonthKey)?.string == month {
            return false
        }
        // without reviews, there is nothing to go by
        return try !searchCards(.with { $0.search = "-is:new" }).ids.isEmpty
    }

    public func snoozeOptimization() throws {
        let month = MonthlyOptimize.month(nextDayAt: try schedTimingToday().nextDayAt, daysAgo: 0)
        try setConfig(MonthlyOptimize.snoozedMonthKey, .string(month))
    }

    /// Optimizes all presets, without rescheduling, and leaves everything else
    /// as it is.
    public func optimizeAllPresets() throws {
        var request = try unchangedDeckConfigs(deck: 1)
        request.mode = .computeAllParams
        _ = try updateDeckConfigs(request)
    }

    /// A request to save a deck's options as they are.
    func unchangedDeckConfigs(deck id: Int64) throws -> Anki_DeckConfig_UpdateDeckConfigsRequest {
        let current = try getDeckConfigsForUpdate(.with { $0.did = id })
        var limits = current.currentDeck.limits
        // limits of a past day would otherwise be applied to today
        if !limits.newTodayActive { limits.clearNewToday() }
        if !limits.reviewTodayActive { limits.clearReviewToday() }
        return .with {
            $0.targetDeckID = id
            $0.configs = current.allConfig.map(\.config).filter { $0.id == current.currentDeck.configID }
            $0.cardStateCustomizer = current.cardStateCustomizer
            $0.limits = limits
            $0.newCardsIgnoreReviewLimit = current.newCardsIgnoreReviewLimit
            $0.applyAllParentLimits = current.applyAllParentLimits
            $0.fsrs = current.fsrs
            $0.fsrsHealthCheck = current.fsrsHealthCheck
        }
    }
}
