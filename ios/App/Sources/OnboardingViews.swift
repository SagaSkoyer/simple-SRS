// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI

/// Shown on the first start: most people have decks to sync.
struct WelcomeView: View {
    @Environment(AppModel.self) private var model
    @State private var showsLogin = false

    var body: some View {
        VStack(spacing: 20) {
            Spacer()
            Image(systemName: "rectangle.on.rectangle.angled")
                .font(.system(size: 64))
                .foregroundStyle(.tint)
                .accessibilityHidden(true)
            Text(model.tr.qtMiscOnboardingTitle())
                .font(.largeTitle.bold())
                .multilineTextAlignment(.center)
            Text(model.tr.iosWelcomeSignInHelp())
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Spacer()
            Button {
                showsLogin = true
            } label: {
                Text(model.tr.iosWelcomeSignIn()).frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            Button(model.tr.iosWelcomeStart()) {
                Task { await model.finishWelcome() }
            }
        }
        .controlSize(.large)
        .padding(24)
        .frame(maxWidth: 480)
        .sheet(isPresented: $showsLogin) {
            LoginView { Task { await model.finishWelcome() } }
        }
    }
}

struct LoginView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let onSuccess: () -> Void
    @State private var username = ""
    @State private var password = ""
    @State private var server = ""
    @State private var busy = false
    @State private var error: String?

    private var signUp: URL { URL(string: "https://ankiweb.net/account/signup")! }

    var body: some View {
        let tr = model.tr
        NavigationStack {
            Form {
                Section {
                    TextField(tr.syncAnkiwebIdLabel(), text: $username)
                        .textContentType(.username)
                        .keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("username")
                    SecureField(tr.syncPasswordLabel(), text: $password)
                        .textContentType(.password)
                        .onSubmit(logIn)
                        .accessibilityIdentifier("password")
                } footer: {
                    if let error {
                        Text(error).foregroundStyle(.red)
                    } else {
                        Link("ankiweb.net", destination: signUp)
                    }
                }
                Section {
                    TextField("https://", text: $server)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("server")
                } header: {
                    Text(tr.preferencesCustomSyncUrl())
                } footer: {
                    Text(tr.preferencesCustomSyncUrlDisclaimer())
                }
            }
            .navigationTitle(tr.syncSignIn())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(tr.actionsCancel()) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if busy {
                        ProgressView()
                    } else {
                        Button(tr.syncLogInButton(), action: logIn)
                            .disabled(username.isEmpty || password.isEmpty)
                    }
                }
            }
            .disabled(busy)
        }
    }

    private func logIn() {
        guard !username.isEmpty, !password.isEmpty, !busy else { return }
        busy = true
        error = nil
        let custom = server.trimmingCharacters(in: .whitespaces)
        Task {
            defer { busy = false }
            do {
                try await model.logIn(
                    username: username.trimmingCharacters(in: .whitespaces), password: password,
                    server: custom.isEmpty ? nil : custom)
                dismiss()
                onSuccess()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}

/// The questions asked on first use, or again from the options.
struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss
    /// Whether it may be left without answering.
    var canCancel = false
    @State private var page: WebPage?

    var body: some View {
        NavigationStack {
            ZStack {
                if let page { WebPageView(page: page).ignoresSafeArea(edges: .bottom) }
                if let progress = model.progress {
                    ProgressOverlay(progress: progress, cancel: model.cancelTask)
                }
            }
            .navigationTitle(model.tr.qtMiscOnboardingTitle())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if canCancel {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(model.tr.actionsCancel()) { dismiss() }
                    }
                }
            }
        }
        .interactiveDismissDisabled()
        .task {
            guard page == nil else { return }
            let theme = PageTheme(night: colorScheme == .dark)
            do {
                let html = try await model.core.background { try $0.onboardingPage(theme: theme) }
                let page = WebPage(model: model, access: .trusted, pages: ["/onboarding.html": html])
                page.onCommand = finish
                page.load("/onboarding.html")
                self.page = page
            } catch {
                model.show(error)
            }
        }
    }

    private func finish(_ command: String) {
        guard command.hasPrefix("finish:"),
            let answers = Onboarding.Answers(json: String(command.dropFirst("finish:".count)))
        else { return }
        Task {
            await model.finishOnboarding(answers)
            if canCancel { dismiss() }
        }
    }
}
