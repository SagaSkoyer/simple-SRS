// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import SwiftUI

@main
struct SimpleSRSApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                #if DEBUG
                    .preferredColorScheme(SampleData.isDark ? .dark : nil)
                #endif
                .environment(model)
                .task { await model.start() }
                .onChange(of: scenePhase) { _, phase in
                    switch phase {
                    case .background: model.enteredBackground()
                    case .active: model.becameActive()
                    default: break
                    }
                }
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        Group {
            switch model.phase {
            case .starting:
                ProgressView()
            case .failed(let message):
                FailureView(message: message)
            case .welcome:
                WelcomeView()
            case .ready:
                DeckListView()
            }
        }
        .fullScreenCover(isPresented: $model.showsOnboarding) {
            OnboardingView()
        }
        .overlay {
            if let progress = model.progress {
                ProgressOverlay(progress: progress, cancel: model.cancelTask)
            }
        }
    }
}

extension Binding where Value == Bool {
    /// Whether there is a value; setting it to false removes it.
    init<Item: Sendable>(presenting item: Binding<Item?>) {
        self.init(
            get: { item.wrappedValue != nil },
            set: { if !$0 { item.wrappedValue = nil } })
    }
}

/// Shown when the collection can't be opened.
struct FailureView: View {
    @Environment(AppModel.self) private var model
    let message: String

    var body: some View {
        ContentUnavailableView {
            Label(
                model.backend?.tr.iosCouldNotOpen() ?? "", systemImage: "exclamationmark.triangle")
        } description: {
            Text(message)
        } actions: {
            Button(model.backend?.tr.iosTryAgain() ?? "↻") {
                Task { await model.start() }
            }
        }
    }
}

/// Covers the screen while something runs that can't share the collection.
struct ProgressOverlay: View {
    @Environment(AppModel.self) private var model
    let progress: AppModel.TaskProgress
    let cancel: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea()
            VStack(spacing: 16) {
                Text(progress.title).font(.headline)
                if let fraction = progress.details.fraction {
                    ProgressView(value: min(max(fraction, 0), 1))
                } else {
                    ProgressView()
                }
                if !progress.details.text.isEmpty {
                    Text(progress.details.text)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .monospacedDigit()
                }
                if progress.canCancel, let tr = model.backend?.tr {
                    Button(tr.actionsCancel(), role: .cancel, action: cancel)
                }
            }
            .padding(24)
            .frame(maxWidth: 320)
            .background(.regularMaterial, in: .rect(cornerRadius: 20))
            .padding()
        }
        .accessibilityAddTraits(.isModal)
    }
}
