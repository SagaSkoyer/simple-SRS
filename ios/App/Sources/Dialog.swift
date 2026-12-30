// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import UIKit

/// Messages that are shown on top of everything, including sheets, which
/// alerts of a SwiftUI view underneath them are not.
@MainActor
enum Dialog {
    struct Action<Answer> {
        let title: String
        var style = UIAlertAction.Style.default
        let answer: Answer
    }

    /// Shows a message, and waits for one of the answers. Nil if there is no
    /// window to show it in.
    static func ask<Answer>(
        title: String? = nil, _ text: String, _ actions: [Action<Answer>]
    ) async -> Answer? {
        guard let presenter = await presenter() else { return nil }
        return await withCheckedContinuation { continuation in
            let alert = UIAlertController(title: title, message: text, preferredStyle: .alert)
            for action in actions {
                alert.addAction(
                    UIAlertAction(title: action.title, style: action.style) { _ in
                        continuation.resume(returning: action.answer)
                    })
            }
            presenter.present(alert, animated: true)
        }
    }

    /// The topmost screen, once it is done appearing, and any other message is
    /// out of the way.
    private static func presenter() async -> UIViewController? {
        for _ in 0..<600 {
            var controller = UIApplication.shared.connectedScenes
                .compactMap { ($0 as? UIWindowScene)?.keyWindow }
                .first?.rootViewController
            while let next = controller?.presentedViewController { controller = next }
            if let controller, !controller.isBeingPresented, !controller.isBeingDismissed,
                !(controller is UIAlertController)
            {
                return controller
            }
            try? await Task.sleep(for: .milliseconds(100))
        }
        return nil
    }
}
