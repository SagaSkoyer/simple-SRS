// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

// The questions asked on first use. The page is the desktop's
// (qt/aqt/data/web/js/onboarding.ts); this fills it in and applies the answers,
// as qt/aqt/onboarding.py does. Keep them in step.

public enum Onboarding {
    static let retentionRange = 70...99

    /// The answers as the page sends them.
    public struct Answers: Sendable {
        struct Deck: Sendable {
            let id: Int64
            let enabled: Bool
            let minutes: Int
        }

        var usedAnki: Bool
        var timeBased: Bool
        var defaultMinutes: Int
        var decks: [Deck]
        var oncePerDay: Bool
        /// Desired retention in percent by deck. Nil uses that of the preset.
        var retentions: [(deck: Int64, percent: Int?)]
        var defaultRetention: Int?

        public init?(json: String) {
            guard let json = try? JSONValue(data: Data(json.utf8)),
                let usedAnki = json["usedAnki"]?.bool,
                let timeBased = json["timeBased"]?.bool
            else { return nil }
            self.usedAnki = usedAnki
            self.timeBased = timeBased
            defaultMinutes = json["defaultMinutes"]?.int ?? TimeBudgetSettings.defaultMinutes
            decks = (json["decks"]?.array ?? []).compactMap { deck in
                guard let id = deck["id"]?.int else { return nil }
                return Deck(
                    id: Int64(id), enabled: deck["enabled"]?.bool ?? false,
                    minutes: deck["minutes"]?.int ?? TimeBudgetSettings.defaultMinutes)
            }
            oncePerDay = json["oncePerDay"]?.bool ?? false
            retentions = (json["retentions"]?.array ?? []).compactMap { deck in
                deck["id"]?.int.map { (Int64($0), deck["own"]?.int) }
            }
            defaultRetention = json["defaultRetention"]?["own"]?.int
        }
    }
}

extension Backend {
    /// Whether nothing was set up yet, here or on another device.
    public func needsOnboarding() throws -> Bool {
        for key in [StudySetup.configKey, TimeBudgetSettings.configKey, RwkvOptions.configKey] {
            if let value = try config(key), value.object?.isEmpty != true {
                return false
            }
        }
        return true
    }

    private func presetRetention(_ deck: Anki_Decks_Deck) throws -> Int {
        Int((try deckConfig(deck.normal.configID).desiredRetention * 100).rounded())
    }

    private func onboardingRetentions() throws -> [JSONValue] {
        struct Entry {
            var own: Int?
            var preset: Int
        }
        // the last deck seen on each level
        var parents: [Entry] = []
        return try normalDecks().map { name in
            let deck = try deck(name.id)
            let entry = Entry(
                own: deck.normal.hasDesiredRetention
                    ? Int((deck.normal.desiredRetention * 100).rounded()) : nil,
                preset: try presetRetention(deck))
            let level = name.level
            let parent = level > 0 && level <= parents.count ? parents[level - 1] : nil
            parents = Array(parents.prefix(level)) + [entry]
            return .object([
                "id": .string(String(name.id)),
                "name": .string(name.basename),
                "level": JSONValue(level),
                "own": JSONValue(entry.own),
                "preset": JSONValue(entry.preset),
                // it changes along with its parent
                "follows": .bool(parent.map { $0.own == entry.own && $0.preset == entry.preset } ?? false),
            ])
        }
    }

    /// What the page starts with: the current settings, or the recommended
    /// ones if the questions were not answered before.
    func onboardingState() throws -> JSONValue {
        let answered = try config(StudySetup.configKey) != nil
        let setup = try studySetup()
        let settings = try timeBudgetSettings()
        // with no time set anywhere, suggest one for every deck
        let suggestAll = setup.defaultMinutes == nil && !settings.anyDeckEnabled
        let defaultMinutes = setup.defaultMinutes ?? TimeBudgetSettings.defaultMinutes
        let decks: [JSONValue] = try topLevelDecks().map { name in
            let deck = settings.decks[name.id]
            let week = deck?.overrides.minutesRange.map {
                tr.qtMiscTimeBudgetMinutesRange(min: String($0.lowerBound), max: String($0.upperBound))
            }
            return .object([
                "id": .string(String(name.id)),
                "name": .string(name.name),
                "enabled": .bool(suggestAll || (deck?.enabled ?? (setup.defaultMinutes != nil))),
                "minutes": JSONValue(deck?.minutes ?? defaultMinutes),
                "week": JSONValue(week),
            ])
        }
        return .object([
            "usedAnki": JSONValue(setup.usedAnki),
            "timeBased": .bool(!(answered && suggestAll)),
            "defaultMinutes": JSONValue(defaultMinutes),
            "maxMinutes": JSONValue(TimeBudgetSettings.maxMinutes),
            "decks": .array(decks),
            "oncePerDay": .bool(try rwkvOptions().oncePerDay),
            "retentions": .array(try onboardingRetentions()),
            "defaultRetention": .object([
                "id": .string(""),
                "name": .string(tr.qtMiscOnboardingRetentionNewDecks()),
                "level": JSONValue(0),
                "own": .null,
                "preset": JSONValue(Int((try deckConfig(1).desiredRetention * 100).rounded())),
                "follows": .bool(false),
            ]),
            "minRetention": JSONValue(Onboarding.retentionRange.lowerBound),
            "maxRetention": JSONValue(Onboarding.retentionRange.upperBound),
            // "ankiconnect" is left out, as the add-on is only for desktops
        ])
    }

    public func apply(_ answers: Onboarding.Answers) throws {
        let hasDecks = try !topLevelDecks().isEmpty
        if !hasDecks && !answers.usedAnki {
            try selectDeck(addDeck(named: tr.qtMiscOnboardingPlaceholderDeck()))
        }

        var setup = try studySetup()
        setup.usedAnki = answers.usedAnki
        var settings = try timeBudgetSettings()
        if !answers.timeBased {
            // the times are kept, in case the answer changes
            setup.defaultMinutes = nil
            for id in settings.decks.keys {
                settings.decks[id]?.enabled = false
            }
        } else if answers.usedAnki && hasDecks {
            for answer in answers.decks {
                var deck = settings.decks[answer.id] ?? DeckBudget()
                deck.enabled = answer.enabled
                deck.minutes = answer.minutes
                settings.decks[answer.id] = deck
            }
        } else {
            if setup.defaultMinutes == nil && !settings.anyDeckEnabled {
                // back from due card counts
                for id in settings.decks.keys {
                    settings.decks[id]?.enabled = true
                }
            }
            setup.defaultMinutes = answers.defaultMinutes
        }

        // Apps that only know FSRS may review the cards too. Saving the deck
        // options turns it on for them, and works out the memory state of every
        // card, if that has not been done yet.
        let current = try getCurrentDeck()
        var id = current.id
        if case .filtered = current.kind { id = 1 }
        var request = try unchangedDeckConfigs(deck: id)
        request.fsrs = true
        _ = try updateDeckConfigs(request)
        if !answers.timeBased {
            if hasDecks {
                for (id, percent) in answers.retentions {
                    try setRetention(deck: id, percent: percent)
                }
            } else if let percent = answers.defaultRetention {
                // the preset new decks start with
                try setDefaultRetention(percent: percent)
            }
        }
        var options = RwkvOptions()
        options.oncePerDay = answers.oncePerDay
        try save(options)
        // the new answers apply from now on, not from tomorrow
        try deleteConfig(RwkvOptions.pulledTodayKey)
        try save(settings)
        try save(setup)
    }

    private func setRetention(deck id: Int64, percent: Int?) throws {
        // the preset may be used by other decks, so it is left alone
        guard var deck = try? deck(id), case .normal = deck.kind else { return }
        let current = deck.normal.hasDesiredRetention
            ? Int((deck.normal.desiredRetention * 100).rounded()) : nil
        guard current != percent else { return }
        if let percent {
            deck.normal.desiredRetention = Float(percent) / 100
        } else {
            deck.normal.clearDesiredRetention()
        }
        _ = try updateDeck(deck)
    }

    private func setDefaultRetention(percent: Int) throws {
        var request = try unchangedDeckConfigs(deck: 1)
        for index in request.configs.indices where request.configs[index].id == 1 {
            request.configs[index].config.desiredRetention = Float(percent) / 100
        }
        _ = try updateDeckConfigs(request)
    }

    /// The page with the questions.
    public func onboardingPage(theme: PageTheme) throws -> String {
        let data = JSONValue.object(["tr": onboardingStrings(), "state": try onboardingState()])
        return StandardPage.html(
            body: "<form id=onboarding></form><script>onboarding(\(data.javaScript))</script>",
            css: ["css/onboarding.css"], js: ["js/onboarding.js"], theme: theme)
    }

    private func onboardingStrings() -> JSONValue {
        let strings: [String: String] = [
            "usedAnki": tr.qtMiscOnboardingUsedAnki(),
            "yes": tr.qtMiscOnboardingYes(),
            "no": tr.qtMiscOnboardingNo(),
            "target": tr.qtMiscOnboardingTarget(),
            "timeBased": tr.qtMiscOnboardingTimeBased(),
            "timeBasedHelp": tr.qtMiscOnboardingTimeBasedHelp(),
            "dueCounts": tr.qtMiscOnboardingDueCounts(),
            "dueCountsHelp": tr.qtMiscOnboardingDueCountsHelp(),
            "recommended": tr.qtMiscOnboardingRecommended(),
            "notRecommended": tr.qtMiscOnboardingNotRecommended(),
            "deckMinutes": tr.qtMiscOnboardingDeckMinutes(),
            "defaultMinutes": tr.qtMiscOnboardingDefaultMinutes(),
            "minutesEachDeck": tr.qtMiscOnboardingMinutesEachDeck(),
            "minutesPerDay": tr.qtMiscOnboardingMinutesPerDay(),
            "placeholderHelp": tr.qtMiscOnboardingPlaceholderHelp(),
            "defaultHelp": tr.qtMiscOnboardingDefaultHelp(),
            "minutesLater": tr.qtMiscOnboardingMinutesLater(),
            "pull": tr.qtMiscOnboardingPull(),
            "pullOnce": tr.qtMiscOnboardingPullOnce(),
            "pullOnceHelp": tr.qtMiscOnboardingPullOnceHelp(),
            "pullLive": tr.qtMiscOnboardingPullLive(),
            "pullLiveHelp": tr.qtMiscOnboardingPullLiveHelp(),
            "retention": tr.qtMiscOnboardingRetention(),
            "retentionPresetHelp": tr.qtMiscOnboardingRetentionPresetHelp(),
            "expand": tr.browsingSidebarExpand(),
            "collapse": tr.browsingSidebarCollapse(),
            "retentionOnceHelp": tr.qtMiscOnboardingRetentionOnceHelp(),
            "retentionLiveHelp": tr.qtMiscOnboardingRetentionLiveHelp(),
            "total": tr.qtMiscOnboardingTotal(minutes: "%m"),
            "noDecksSelected": tr.qtMiscOnboardingNoDecksSelected(),
            "step": tr.qtMiscOnboardingStep(current: "%c", last: "%t"),
            "back": tr.qtMiscOnboardingBack(),
            "continue": tr.qtMiscOnboardingContinue(),
            "finish": tr.qtMiscOnboardingFinish(),
        ]
        return .object(strings.mapValues { .string($0) })
    }
}

extension Backend {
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
