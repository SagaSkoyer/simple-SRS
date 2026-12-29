// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import AnkiProto
import SwiftUI

/// A page of the core with nothing for the app to do, such as the stats.
struct CorePage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    let path: String
    @State private var page: WebPage?

    var body: some View {
        ZStack {
            if let page { WebPageView(page: page).ignoresSafeArea(edges: .bottom) }
        }
        .onAppear {
            guard page == nil else { return }
            let page = WebPage(model: model, access: .trusted)
            let core = model.core
            page.onAppRequest = { method, body in
                try await core.background { try $0.answerSettingsRequest(method, body) }
            }
            page.load(path + (colorScheme == .dark ? "#night" : ""))
            self.page = page
        }
    }
}

extension Backend {
    /// Pages that read the settings expect null for what is not set.
    func answerSettingsRequest(_ method: String, _ body: Data) throws -> Data? {
        guard ["getConfigJson", "getProfileConfigJson", "getMetaJson"].contains(method) else {
            return nil
        }
        // the desktop has settings of its own, of which there are none here
        let value =
            try method == "getConfigJson"
            ? config(Anki_Generic_String(serializedBytes: body).val) ?? .null : .null
        let reply = try Anki_Generic_Json.with { $0.json = try value.data() }
        return try reply.serializedData()
    }
}

struct StatsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            CorePage(path: "/graphs")
                .navigationTitle(model.tr.statisticsTitle())
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(model.tr.actionsClose()) { dismiss() }
                    }
                }
        }
    }
}

struct CardInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let card: Int64

    var body: some View {
        NavigationStack {
            CorePage(path: "/card-info/\(card)")
                .navigationTitle(model.tr.actionsCardInfo())
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(model.tr.actionsClose()) { dismiss() }
                    }
                }
        }
    }
}

struct DeckOptionsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss
    let deck: Int64
    let name: String
    @State private var page: WebPage?
    @State private var ready = false

    var body: some View {
        NavigationStack {
            ZStack {
                if let page { WebPageView(page: page).ignoresSafeArea(edges: .bottom) }
                if !ready { ProgressView() }
                // saving and optimizing cover this screen too
                if let progress = model.progress {
                    ProgressOverlay(progress: progress, cancel: model.cancelTask)
                }
            }
            .navigationTitle(model.tr.actionsOptionsFor(val: name).withoutIsolation)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(model.tr.actionsClose()) {
                        // the page asks what to do with changes that aren't saved
                        if ready { page?.run("anki.deckOptionsPendingChanges()") } else { dismiss() }
                    }
                }
            }
        }
        .interactiveDismissDisabled()
        .onAppear(perform: load)
    }

    private func load() {
        guard page == nil else { return }
        let page = WebPage(model: model, access: .trusted)
        page.onAppRequest = { method, body in
            switch method {
            case "deckOptionsReady":
                ready = true
            case "deckOptionsRequireClose":
                dismiss()
            case "updateDeckConfigs":
                let request = try Anki_DeckConfig_UpdateDeckConfigsRequest(serializedBytes: body)
                // the page doesn't wait for this
                Task { await save(request) }
            default:
                return try await model.core.background { try $0.answerSettingsRequest(method, body) }
            }
            return nil
        }
        page.load("/deck-options/\(deck)" + (colorScheme == .dark ? "#night" : ""))
        self.page = page
    }

    private func save(_ request: Anki_DeckConfig_UpdateDeckConfigsRequest) async {
        do {
            _ = try await model.withProgress(model.tr.actionsProcessing()) {
                try $0.updateDeckConfigs(request)
            }
            await model.refresh()
            // the page stays open to show the new parameters
            if request.mode == .computeAllParams {
                page?.view.reload()
            } else {
                dismiss()
            }
        } catch {
            if !error.isInterrupted {
                page?.run("alert(\(JSONValue.string(error.localizedDescription).javaScript))")
            }
        }
    }
}
