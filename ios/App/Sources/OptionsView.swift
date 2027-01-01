// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI

/// The options that aren't about a deck.
struct OptionsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    private struct Values: Equatable, Sendable {
        var usesFSRS: Bool
        var endless: Bool
        var endlessCaps: EndlessCaps
        var showsRecall: Bool
        var showsCounts: Bool
        var showsIntervals: Bool
    }

    @State private var values: Values?
    @State private var showsOnboarding = false
    @State private var showsLogin = false

    var body: some View {
        @Bindable var settings = model.settings
        let tr = model.tr
        NavigationStack {
            Form {
                Section(tr.iosAccount()) {
                    if let account = model.settings.account {
                        Text(tr.iosSyncsAs(username: account.username).withoutIsolation)
                        Button(tr.syncLogOutButton(), role: .destructive) { model.logOut() }
                    } else {
                        Button(tr.syncLogInButton()) { showsLogin = true }
                    }
                }
                if values != nil {
                    Section(tr.iosStudying()) {
                        Picker(tr.qtMiscRwkvDueCards(), selection: value(\.usesFSRS)) {
                            Text(tr.qtMiscRwkvDueCardsRwkv()).tag(false)
                            Text(tr.qtMiscRwkvDueCardsFsrs()).tag(true)
                        }
                        Toggle(tr.qtMiscRwkvShowRetrievability(), isOn: value(\.showsRecall))
                        Toggle(tr.iosTwoButtons(), isOn: $settings.twoButtons)
                            .accessibilityIdentifier("two-buttons")
                        Toggle(
                            tr.preferencesShowNextReviewTimeAboveAnswer(), isOn: value(\.showsIntervals))
                        Toggle(tr.preferencesShowRemainingCardCount(), isOn: value(\.showsCounts))
                            .accessibilityIdentifier("show-counts")
                    }
                    Section(tr.qtMiscRwkvAdvancedOptions()) {
                        Toggle(tr.qtMiscRwkvEndlessMode(), isOn: value(\.endless))
                        // faded while they don't apply, but they can still be set
                        Group {
                            EndlessCapRow(
                                prefix: tr.qtMiscRwkvEndlessCap(),
                                suffix: tr.qtMiscRwkvEndlessCapFirstDay(),
                                cap: value(\.endlessCaps.firstDay))
                            EndlessCapRow(
                                prefix: tr.qtMiscRwkvEndlessCap(),
                                suffix: tr.qtMiscRwkvEndlessCapLaterDays(),
                                cap: value(\.endlessCaps.laterDays))
                        }
                        .padding(.leading, 20)
                        .opacity(values?.endless == true ? 1 : 0.5)
                        Button(tr.qtMiscOnboardingRedo()) { showsOnboarding = true }
                    }
                }
                Section {
                    NavigationLink(tr.iosAbout()) { AboutView() }
                }
            }
            .navigationTitle(tr.qtMiscRwkvOptionsTitle())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(tr.actionsClose()) { dismiss() }
                }
            }
        }
        .task { await load() }
        .fullScreenCover(isPresented: $showsOnboarding, onDismiss: { Task { await load() } }) {
            OnboardingView(canCancel: true)
        }
        .sheet(isPresented: $showsLogin) {
            LoginView {
                dismiss()
                Task { await model.sync() }
            }
        }
    }

    /// A value that is saved as it is changed.
    private func value<Value>(_ key: WritableKeyPath<Values, Value>) -> Binding<Value> {
        Binding(
            get: { values![keyPath: key] },
            set: { new in
                values![keyPath: key] = new
                save()
            })
    }

    private func load() async {
        do {
            values = try await model.core.background { core in
                let reviewer = try core.reviewerOptions()
                return Values(
                    usesFSRS: try !core.rwkvOptions().allDecks, endless: try core.endlessMode(),
                    endlessCaps: try core.endlessCaps(),
                    showsRecall: try core.showsRetrievability(),
                    showsCounts: reviewer.showsCounts, showsIntervals: reviewer.showsIntervals)
            }
        } catch {
            model.show(error)
        }
    }

    private func save() {
        guard let values else { return }
        Task {
            await model.change { core in
                var options = try core.rwkvOptions()
                if options.allDecks == values.usesFSRS {
                    options.allDecks = !values.usesFSRS
                    try core.save(options)
                }
                try core.setEndlessMode(values.endless)
                try core.save(values.endlessCaps)
                try core.setShowsRetrievability(values.showsRecall)
                try core.setReviewerOptions(
                    showsCounts: values.showsCounts, showsIntervals: values.showsIntervals)
            }
        }
    }
}

/// "In ∞ mode, cap cards at [  ] reviews on …". The field shows ∞ while it is
/// empty, which is no cap.
private struct EndlessCapRow: View {
    let prefix: String
    let suffix: String
    @Binding var cap: Int

    @Environment(AppModel.self) private var model
    @State private var isInvalid = false

    private var number: Binding<Int?> {
        Binding(
            get: { cap >= EndlessCaps.noCap ? nil : cap },
            set: { new in
                // what can't be used is not saved
                isInvalid = new.map { !EndlessCaps.range.contains($0) } ?? false
                if !isInvalid { cap = new ?? EndlessCaps.noCap }
            })
    }

    var body: some View {
        VStack(alignment: .leading) {
            HStack {
                Text(prefix)
                TextField(
                    "\(prefix) … \(suffix)", value: number, format: .number.grouping(.never),
                    prompt: Text(verbatim: "∞").foregroundStyle(.primary)
                )
                .keyboardType(.numberPad)
                .multilineTextAlignment(.center)
                .textFieldStyle(.roundedBorder)
                .frame(width: 60)
            }
            Text(suffix)
            if isInvalid {
                Text(model.tr.qtMiscRwkvEndlessCapInvalid(max: String(EndlessCaps.range.upperBound)))
                    .foregroundStyle(.red)
            }
        }
    }
}

struct AboutView: View {
    @Environment(AppModel.self) private var model

    private var version: String {
        let info = Bundle.main.infoDictionary ?? [:]
        let version = info["CFBundleShortVersionString"] as? String ?? ""
        let build = info["CFBundleVersion"] as? String ?? ""
        return "\(version) (\(build))"
    }

    /// The source this copy was built from, which the license asks for.
    private var source: URL {
        let repository = "https://github.com/SagaSkoyer/simple-SRS"
        let commit = Bundle.main.infoDictionary?["SourceCommit"] as? String ?? ""
        return URL(string: commit.isEmpty ? repository : "\(repository)/tree/\(commit)")!
    }

    var body: some View {
        let tr = model.tr
        Form {
            Section {
                Text(tr.aboutVersion(val: version).withoutIsolation)
                Text(tr.iosAboutLicense())
                Text(tr.iosAboutNotAffiliated())
            }
            Section {
                Link(tr.iosSourceCode(), destination: source)
                Link(
                    tr.iosLicense(),
                    destination: URL(string: "https://www.gnu.org/licenses/agpl-3.0.html")!)
            }
        }
        .navigationTitle(tr.iosAbout())
    }
}
