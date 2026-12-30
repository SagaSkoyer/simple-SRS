// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import AnkiProto
import SwiftUI

/// The state the whole app shares: the core with its open collection, and
/// whatever keeps it busy.
@MainActor @Observable
final class AppModel {
    enum Phase: Equatable {
        case starting, welcome, ready
        case failed(String)
    }

    struct TaskProgress {
        var title: String
        var details = SyncProgress()
        var canCancel: Bool
    }

    private(set) var phase = Phase.starting
    private(set) var backend: Backend?
    private(set) var deckList = DeckList()
    private(set) var undoLabel: String?
    private(set) var progress: TaskProgress?
    /// Raised whenever the collection may have changed, for screens to reload.
    private(set) var revision = 0
    private(set) var mediaSyncing = false
    var showsOnboarding = false

    let settings = AppSettings()
    let folder: CollectionFolder
    private var cancelled = false
    private var askedToOptimize = false
    private var lastSync: Date?
    private var refreshCount = 0

    init() {
        let support = URL.applicationSupportDirectory
        #if DEBUG
            if SampleData.isWanted {
                folder = SampleData.makeFolder()
                return
            }
        #endif
        folder = CollectionFolder(
            url: support.appendingPathComponent("Collection", isDirectory: true))
    }

    /// The core. Only for screens that are shown once it runs.
    var core: Backend { backend! }
    var tr: Tr { core.tr }

    // MARK: Starting and stopping

    func start() async {
        guard phase != .ready, phase != .welcome else { return }
        phase = .starting
        do {
            if backend == nil {
                backend = try Backend(languages: Locale.preferredLanguages)
            }
            let folder = folder
            let isNew = try await core.background { core in
                try core.openCollection(in: folder)
                #if DEBUG
                    if SampleData.isWanted { try SampleData.fill(core, folder: folder) }
                #endif
                return try core.needsOnboarding()
            }
            if isNew && settings.account == nil {
                phase = .welcome
                return
            }
            phase = .ready
            await refresh()
            if settings.account != nil {
                await sync()
            }
            await askWhatIsNeeded()
        } catch {
            phase = .failed(error.localizedDescription)
        }
    }

    /// Leaves the welcome screen.
    func finishWelcome() async {
        phase = .ready
        await refresh()
        if settings.account != nil {
            await sync()
        }
        await askWhatIsNeeded()
    }

    /// iOS may end the app any time after this.
    func enteredBackground() {
        guard phase == .ready, progress == nil else { return }
        let application = UIApplication.shared
        var id = UIBackgroundTaskIdentifier.invalid
        id = application.beginBackgroundTask {
            application.endBackgroundTask(id)
            id = .invalid
        }
        let folder = folder
        Task {
            try? await core.background { core in
                try? core.saveRwkvState()
                try? core.backUp(to: folder, force: false, wait: true)
            }
            if id != .invalid {
                application.endBackgroundTask(id)
                id = .invalid
            }
        }
    }

    func becameActive() {
        guard phase == .ready, progress == nil else { return }
        // the day may have ended in the meantime
        Task { await refresh() }
    }

    // MARK: Deck list

    /// Loads the deck list again, after anything that may change it.
    func refresh() async {
        guard phase == .ready, let backend else { return }
        refreshCount += 1
        let count = refreshCount
        revision += 1
        do {
            let (list, undo) = try await backend.background { core in
                (try core.deckList(checked: false), try core.undoLabel())
            }
            guard count == refreshCount else { return }
            undoLabel = undo
            if !list.needsCheck || deckList.rows.isEmpty {
                deckList = list
            } else {
                deckList = keepingChecked(list)
            }
            if list.needsCheck {
                let checked = try await backend.background { try $0.deckList(checked: true) }
                guard count == refreshCount else { return }
                deckList = checked
            }
        } catch {
            show(error)
        }
    }

    /// Until the list is checked, decks that were found to be done stay that
    /// way, rather than showing minutes for a moment.
    private func keepingChecked(_ list: DeckList) -> DeckList {
        var list = list
        let old = Dictionary(deckList.rows.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        list.rows = list.rows.map { row in
            if let previous = old[row.id], case .budget(_, left: false) = previous.status,
                case .budget = row.status
            {
                return row.with(status: previous.status)
            }
            return row
        }
        return list
    }

    // MARK: Doing things

    func show(_ error: Error) {
        guard !error.isInterrupted, !(error is CancellationError) else { return }
        show(error.localizedDescription)
    }

    func show(_ text: String) {
        let close = Dialog.Action(title: backend?.tr.actionsClose() ?? "OK", answer: ())
        Task { await Dialog.ask(text, [close]) }
    }

    /// Asks whether to go on.
    func confirms(_ text: String, action: String, destructive: Bool = false) async -> Bool {
        await Dialog.ask(
            text,
            [
                .init(title: action, style: destructive ? .destructive : .default, answer: true),
                .init(title: tr.actionsCancel(), style: .cancel, answer: false),
            ]) ?? false
    }

    func confirm(
        _ text: String, action: String, destructive: Bool = false,
        run: @escaping @MainActor () -> Void
    ) {
        Task {
            if await confirms(text, action: action, destructive: destructive) { run() }
        }
    }

    /// Changes the collection, then updates the deck list. Returns nil if it
    /// failed, once that was shown.
    @discardableResult
    func change<Output: Sendable>(
        _ work: @escaping @Sendable (Backend) throws -> Output
    ) async -> Output? {
        do {
            let output = try await core.background(work)
            Task { await refresh() }
            return output
        } catch {
            show(error)
            return nil
        }
    }

    /// Runs something that takes long, showing how far it is.
    func withProgress<Output: Sendable>(
        _ title: String, canCancel: Bool = true,
        _ work: @escaping @Sendable (Backend) throws -> Output
    ) async throws -> Output {
        cancelled = false
        progress = TaskProgress(title: title, canCancel: canCancel)
        UIApplication.shared.isIdleTimerDisabled = true
        var id = UIBackgroundTaskIdentifier.invalid
        id = UIApplication.shared.beginBackgroundTask {
            UIApplication.shared.endBackgroundTask(id)
            id = .invalid
        }
        let backend = core
        let updates = Task {
            while !Task.isCancelled {
                try await Task.sleep(for: .milliseconds(150))
                let details = try await backend.background { $0.currentProgress() }
                if let details, !Task.isCancelled {
                    progress?.details = details
                }
            }
        }
        defer {
            updates.cancel()
            progress = nil
            UIApplication.shared.isIdleTimerDisabled = false
            if id != .invalid {
                UIApplication.shared.endBackgroundTask(id)
            }
        }
        return try await backend.background(work)
    }

    func cancelTask() {
        progress?.canCancel = false
        let backend = core
        Task {
            try? await backend.background { core in
                try core.abortSync()
                try core.setWantsAbort()
            }
        }
    }

    func undo() async {
        let action = await change { core in try core.undo().operation }
        if let action, !action.isEmpty {
            // what it was is shown where it was undone
            undoLabel = nil
        }
    }

    // MARK: Questions asked on start

    private func askWhatIsNeeded() async {
        guard phase == .ready else { return }
        do {
            if try await core.background({ try $0.needsOnboarding() }) {
                showsOnboarding = true
            } else {
                try await askToOptimize()
            }
        } catch {
            show(error)
        }
    }

    func finishOnboarding(_ answers: Onboarding.Answers) async {
        do {
            // may work out the memory state of all cards
            try await withProgress(tr.actionsProcessing(), canCancel: false) { try $0.apply(answers) }
            showsOnboarding = false
        } catch {
            showsOnboarding = false
            show(error)
        }
        await refresh()
    }

    /// Once per start, as long as it is not answered for this month.
    private func askToOptimize() async throws {
        guard !askedToOptimize, try await core.background({ try $0.isOptimizationDue() }) else {
            return
        }
        askedToOptimize = true
        let optimizes = await Dialog.ask(
            title: tr.qtMiscMonthlyOptimizeTitle(), tr.qtMiscMonthlyOptimizeMessage(),
            [
                .init(title: tr.qtMiscMonthlyOptimizeOptimize(), answer: true),
                .init(title: tr.qtMiscMonthlyOptimizeSnooze(), style: .cancel, answer: false),
            ])
        switch optimizes {
        case true?: await optimize()
        case false?: await change { try $0.snoozeOptimization() }
        case nil: break
        }
    }

    private func optimize() async {
        do {
            try await withProgress(tr.qtMiscMonthlyOptimizeTitle()) { try $0.optimizeAllPresets() }
            show(tr.qtMiscMonthlyOptimizeDone())
        } catch {
            show(error)
        }
        await refresh()
    }

    // MARK: Syncing

    func logIn(username: String, password: String, server: String?) async throws {
        let account = try await core.background {
            try $0.logIn(username: username, password: password, server: server)
        }
        settings.account = account
    }

    func logOut() {
        settings.account = nil
    }

    func sync() async {
        guard let account = settings.account, progress == nil else { return }
        do {
            let result = try await withProgress(tr.syncSyncing()) { try $0.sync(account) }
            settings.account = result.account
            lastSync = Date()
            await refresh()
            switch result.next {
            case .done:
                if !result.serverMessage.isEmpty {
                    show(result.serverMessage)
                }
                await watchMedia()
            case .confirm(let direction):
                await confirmFullSync(direction, result)
            case .choose:
                await chooseFullSync(result)
            }
        } catch {
            syncFailed(error)
        }
    }

    private func syncFailed(_ error: Error) {
        if (error as? BackendError)?.isSyncAuthError == true {
            logOut()
        }
        show(error)
    }

    private func confirmFullSync(_ direction: SyncDirection, _ result: SyncResult) async {
        let download = direction == .download
        if await confirms(
            download ? tr.syncConfirmEmptyDownload() : tr.syncConfirmEmptyUpload(),
            action: download ? tr.syncDownloadFromAnkiweb() : tr.syncUploadToAnkiweb())
        {
            await fullSync(direction, result)
        }
    }

    private func chooseFullSync(_ result: SyncResult) async {
        let direction: SyncDirection?? = await Dialog.ask(
            title: tr.qtMiscSync(), tr.syncConflictExplanation2().withoutMarkdown,
            [
                .init(
                    title: tr.syncDownloadFromAnkiweb(), style: .destructive, answer: .download),
                .init(title: tr.syncUploadToAnkiweb(), style: .destructive, answer: .upload),
                .init(title: tr.syncCancelButton(), style: .cancel, answer: nil),
            ])
        if case .some(.some(let direction)) = direction {
            await fullSync(direction, result)
        }
    }

    private func fullSync(_ direction: SyncDirection, _ result: SyncResult) async {
        let title =
            direction == .download
            ? tr.syncDownloadingFromAnkiweb() : tr.syncUploadingToAnkiweb()
        let folder = folder
        do {
            try await withProgress(title) { try $0.fullSync(direction, after: result, folder: folder) }
        } catch {
            syncFailed(error)
        }
        deckList = DeckList()
        await refresh()
        await watchMedia()
    }

    /// Media are synced in the background; this only shows that they are.
    private func watchMedia() async {
        guard !mediaSyncing else { return }
        mediaSyncing = true
        let backend = core
        Task {
            defer { mediaSyncing = false }
            do {
                while try await backend.background({ try $0.mediaSyncStatus().active }) {
                    try await Task.sleep(for: .milliseconds(500))
                }
            } catch {
                show(error)
            }
        }
    }
}

extension String {
    /// Alerts show markup as it is.
    var withoutMarkdown: String {
        (try? AttributedString(
            markdown: self, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))
        ).map { String($0.characters) } ?? self
    }
}
