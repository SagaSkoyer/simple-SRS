// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI
import WebKit

/// A web view connected to the core, showing one of the core's own pages, or
/// one made here.
@MainActor
final class WebPage: NSObject {
    static let scheme = "anki"
    static let origin = "anki://app"
    /// The background of the core's own pages (--canvas).
    static let canvas = UIColor {
        UIColor(white: $0.userInterfaceStyle == .dark ? 0x2c / 255 : 0xf5 / 255, alpha: 1)
    }

    let view: WKWebView
    private let backend: Backend
    private let access: WebAPI.Access
    private let files: FileServer

    /// Gets the commands of the page.
    var onCommand: (String) -> Void = { _ in }
    /// Handles the requests in `WebAPI.appMethods`. Nil leaves them to the page
    /// itself to deal with.
    var onAppRequest: (String, Data) async throws -> Data? = { _, _ in nil }

    /// - Parameter pages: pages made here, by name
    init(model: AppModel, access: WebAPI.Access, pages: [String: String] = [:]) {
        backend = model.core
        self.access = access
        files = FileServer(
            files: WebFiles(
                assets: Bundle.main.resourceURL!.appendingPathComponent("web"),
                media: model.folder.media),
            pages: pages)
        let configuration = WKWebViewConfiguration()
        configuration.setURLSchemeHandler(files, forURLScheme: Self.scheme)
        configuration.allowsInlineMediaPlayback = true
        configuration.mediaTypesRequiringUserActionForPlayback = []
        // frames may hold pages from anywhere, so they don't get it
        configuration.userContentController.addUserScript(
            WKUserScript(
                source: WebAPI.connectScript, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        view = WKWebView(frame: .zero, configuration: configuration)
        super.init()
        for name in ["ankiCommand", "ankiPost"] {
            configuration.userContentController.addScriptMessageHandler(
                WeakHandler(page: self), contentWorld: .page, name: name)
        }
        view.navigationDelegate = self
        view.uiDelegate = self
        view.isOpaque = false
        // shows below the end of the page
        let background = access == .trusted ? Self.canvas : .systemBackground
        view.backgroundColor = background
        view.scrollView.backgroundColor = background
        view.allowsLinkPreview = false
        #if DEBUG
            view.isInspectable = true
        #endif
    }

    func load(_ path: String) {
        view.load(URLRequest(url: URL(string: Self.origin + path)!))
    }

    /// Runs code in the page, without waiting for it.
    func run(_ code: String) {
        // the value would have to be of a type that can be converted
        view.evaluateJavaScript(code + ";null") { _, error in
            if let error { print("script failed: \(error)") }
        }
    }

    func call(_ function: String, _ arguments: JSONValue...) {
        run("\(function)(\(arguments.map(\.javaScript).joined(separator: ", ")))")
    }

    fileprivate func handle(_ message: WKScriptMessage) async throws -> Any? {
        guard message.frameInfo.isMainFrame else { return nil }
        if message.name == "ankiCommand" {
            if let command = message.body as? String { onCommand(command) }
            return nil
        }
        guard let request = message.body as? [String], request.count == 2,
            let body = Data(base64Encoded: request[1])
        else { return nil }
        do {
            let data = try await respond(to: request[0], body)
            return [data.isEmpty ? 204 : 200, data.base64EncodedString()] as [Any]
        } catch {
            // the pages leave out this one
            let text = error.isInterrupted ? "500: Interrupted" : error.localizedDescription
            return [500, Data(text.utf8).base64EncodedString()] as [Any]
        }
    }

    private func respond(to method: String, _ body: Data) async throws -> Data {
        guard WebAPI.isAllowed(method, access) else {
            throw BackendError(kind: .invalidInput, message: "\(method) is not available")
        }
        if WebAPI.appMethods.contains(method) {
            return try await onAppRequest(method, body) ?? Data()
        }
        let index = Backend.methodsByName[method]!
        return try await backend.background {
            try $0.runRaw(service: index.service, method: index.method, body)
        }
    }
}

/// The configuration of a web view keeps its handlers, so they can't keep the
/// view in turn.
private final class WeakHandler: NSObject, WKScriptMessageHandlerWithReply {
    private weak var page: WebPage?

    init(page: WebPage) {
        self.page = page
    }

    func userContentController(
        _ controller: WKUserContentController, didReceive message: WKScriptMessage
    ) async -> (Any?, String?) {
        do {
            return (try await page?.handle(message) ?? NSNull(), nil)
        } catch {
            return (nil, error.localizedDescription)
        }
    }
}

extension WebPage: WKNavigationDelegate {
    func webView(
        _ webView: WKWebView, decidePolicyFor action: WKNavigationAction
    ) async -> WKNavigationActionPolicy {
        guard let url = action.request.url else { return .cancel }
        // cards may have frames with pages of other sites
        if let frame = action.targetFrame, !frame.isMainFrame { return .allow }
        if url.scheme == Self.scheme || url.scheme == "about" {
            // links to other files of the collection would replace the page
            return action.navigationType == .linkActivated && url.fragment == nil ? .cancel : .allow
        }
        if action.navigationType == .linkActivated {
            await UIApplication.shared.open(url)
        }
        return .cancel
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        // the system does this when it is short of memory
        webView.reload()
    }
}

extension WebPage: WKUIDelegate {
    func webView(
        _ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
        initiatedByFrame frame: WKFrameInfo
    ) async {
        _ = await ask(message, cancellable: false)
    }

    func webView(
        _ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
        initiatedByFrame frame: WKFrameInfo
    ) async -> Bool {
        await ask(message, cancellable: true)
    }

    private func ask(_ message: String, cancellable: Bool) async -> Bool {
        var actions = [Dialog.Action(title: backend.tr.studyingContinue(), answer: true)]
        if cancellable {
            actions.append(
                .init(title: backend.tr.actionsCancel(), style: .cancel, answer: false))
        }
        return await Dialog.ask(message, actions) ?? false
    }

    func webView(
        _ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
        for action: WKNavigationAction, windowFeatures: WKWindowFeatures
    ) -> WKWebView? {
        // links that ask for a new window
        if let url = action.request.url, ["http", "https"].contains(url.scheme) {
            UIApplication.shared.open(url)
        }
        return nil
    }
}

/// Serves the files the pages are made of, and the collection's media.
@MainActor
private final class FileServer: NSObject, WKURLSchemeHandler {
    private let files: WebFiles
    private let pages: [String: String]
    /// Those that were not stopped. Answering any other raises an exception.
    private var active: Set<ObjectIdentifier> = []

    init(files: WebFiles, pages: [String: String]) {
        self.files = files
        self.pages = pages
    }

    private struct Reply: Sendable {
        var status = 200
        var headers: [String: String]
        var body: Data
    }

    func webView(_ webView: WKWebView, start task: any WKURLSchemeTask) {
        let id = ObjectIdentifier(task)
        active.insert(id)
        let request = task.request
        guard let url = request.url else { return }
        let path = url.path(percentEncoded: false)
        let range = request.value(forHTTPHeaderField: "Range")
        let page = pages[path]
        let files = files
        Task {
            let reply = await Task.detached(priority: .userInitiated) {
                Self.reply(path: path, page: page, range: range, files: files)
            }.value
            guard active.remove(id) != nil else { return }
            let response = HTTPURLResponse(
                url: url, statusCode: reply.status, httpVersion: "HTTP/1.1",
                headerFields: reply.headers)!
            task.didReceive(response)
            task.didReceive(reply.body)
            task.didFinish()
        }
    }

    func webView(_ webView: WKWebView, stop task: any WKURLSchemeTask) {
        active.remove(ObjectIdentifier(task))
    }

    nonisolated private static func reply(
        path: String, page: String?, range: String?, files: WebFiles
    ) -> Reply {
        let source = page.map(WebFiles.Source.page) ?? files.resolve(path: path)
        switch source {
        case .page(let html):
            return Reply(
                headers: ["Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store"],
                body: Data(html.utf8))
        case .file(let url):
            guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { break }
            var headers = [
                "Content-Type": WebFiles.mimeType(of: url), "Accept-Ranges": "bytes",
                "Cache-Control": "no-cache",
            ]
            if let part = WebFiles.range(header: range, size: data.count) {
                headers["Content-Range"] =
                    "bytes \(part.lowerBound)-\(part.upperBound - 1)/\(data.count)"
                headers["Content-Length"] = String(part.count)
                return Reply(status: 206, headers: headers, body: data.subdata(in: part))
            }
            headers["Content-Length"] = String(data.count)
            return Reply(headers: headers, body: data)
        case nil:
            break
        }
        return Reply(status: 404, headers: ["Content-Type": "text/plain"], body: Data())
    }
}

/// Puts a page on the screen.
struct WebPageView: UIViewRepresentable {
    let page: WebPage

    func makeUIView(context: Context) -> WKWebView { page.view }
    func updateUIView(_ view: WKWebView, context: Context) {}
}
