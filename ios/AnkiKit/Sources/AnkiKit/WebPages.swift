// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import Foundation

public struct PageTheme: Equatable, Sendable {
    public var night: Bool

    public init(night: Bool) {
        self.night = night
    }

    var htmlAttributes: String { night ? "class=night-mode data-bs-theme=dark" : "" }
    /// The classes card styling and the core's styles go by.
    public var bodyClasses: String { night ? "nightMode night_mode" : "" }
}

/// A page made of the core's older scripts and styles, which has no file of
/// its own.
public enum StandardPage {
    /// The desktop adds the font of the system as well.
    static let fontStyle = "<style>html { font-family: -apple-system, sans-serif; }</style>"

    static func html(
        body: String, css: [String], js: [String], bodyClasses: String = "", theme: PageTheme
    ) -> String {
        let styles = (["css/webview.css"] + css).map {
            "<link rel=stylesheet href=\"/_anki/\($0)\">"
        }
        let scripts = js.map { "<script src=\"/_anki/\($0)\"></script>" }
        return """
            <!doctype html>
            <html dir=ltr \(theme.htmlAttributes)>
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
            \(styles.joined(separator: "\n"))
            \(fontStyle)
            </head>
            <body class="ios \(theme.bodyClasses) \(bodyClasses)">
            \(scripts.joined(separator: "\n"))
            \(body)
            </body>
            </html>
            """
    }

    /// The page cards are shown in.
    public static func reviewer(theme: PageTheme) -> String {
        html(
            body: """
                <div id="_mark" hidden>&#x2605;</div>
                <div id="_flag" hidden>&#x2691;</div>
                <div id="qa" dir="auto"></div>
                """,
            css: ["css/reviewer.css"], js: ["js/reviewer.js"], bodyClasses: "card", theme: theme)
    }

    /// The page the fields of a note are edited in; see ios/App/Resources/web.
    public static func editor(theme: PageTheme) -> String {
        html(
            body: "<div id=fields></div>", css: ["ios/editor.css"], js: ["ios/editor.js"],
            theme: theme)
    }
}

/// Turns the paths the web views ask for into files.
public struct WebFiles: Sendable {
    /// What ios/build-core.sh put together.
    let assets: URL
    let media: URL

    public init(assets: URL, media: URL) {
        self.assets = assets
        self.media = media
    }

    public enum Source: Equatable, Sendable {
        case file(URL)
        case page(String)
    }

    /// - Parameter path: decoded, starting with a slash
    public func resolve(path: String) -> Source? {
        let path = String(path.drop { $0 == "/" })
        let first = path.split(separator: "/").first.map(String.init) ?? ""
        switch first {
        case "graphs", "congrats", "deck-options", "card-info":
            return appPage()
        case "_app":
            return file(path, in: assets.appendingPathComponent("sveltekit"))
        case "_anki":
            return file(String(path.dropFirst("_anki/".count)), in: assets)
        default:
            return file(path, in: media)
        }
    }

    /// The page all of the newer screens share; it goes by its address.
    private func appPage() -> Source? {
        let url = assets.appendingPathComponent("sveltekit/index.html")
        guard let html = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        // the policy doesn't allow for the script that connects it to the app
        return .page(
            html.replacing(
                /<meta http-equiv="content-security-policy"[^>]*>/, with: StandardPage.fontStyle))
    }

    private func file(_ path: String, in folder: URL) -> Source? {
        guard !path.isEmpty, !path.contains("\0") else { return nil }
        let folder = folder.resolvingSymlinksInPath().standardizedFileURL
        let url = folder.appendingPathComponent(path).resolvingSymlinksInPath().standardizedFileURL
        var isFolder: ObjCBool = false
        guard url.path.hasPrefix(folder.path + "/"),
            FileManager.default.fileExists(atPath: url.path, isDirectory: &isFolder), !isFolder.boolValue
        else { return nil }
        return .file(url)
    }

    public static func mimeType(of url: URL) -> String {
        switch url.pathExtension.lowercased() {
        case "html", "htm": "text/html"
        case "js", "mjs": "text/javascript"
        case "css": "text/css"
        case "json": "application/json"
        case "svg": "image/svg+xml"
        case "png": "image/png"
        case "jpg", "jpeg", "jfif": "image/jpeg"
        case "gif": "image/gif"
        case "webp": "image/webp"
        case "avif": "image/avif"
        case "ico": "image/x-icon"
        case "bmp": "image/bmp"
        case "tif", "tiff": "image/tiff"
        case "woff": "font/woff"
        case "woff2": "font/woff2"
        case "ttf": "font/ttf"
        case "otf": "font/otf"
        case "mp3": "audio/mpeg"
        case "m4a": "audio/mp4"
        case "wav": "audio/wav"
        case "flac": "audio/flac"
        case "ogg", "oga", "opus": "audio/ogg"
        case "mp4", "m4v": "video/mp4"
        case "mov": "video/quicktime"
        case "webm": "video/webm"
        case "pdf": "application/pdf"
        case "txt": "text/plain"
        default: "application/octet-stream"
        }
    }

    /// The part of a file a Range header asks for, or nil to send all of it.
    public static func range(header: String?, size: Int) -> Range<Int>? {
        guard size > 0, let header,
            let match = header.wholeMatch(of: /bytes=(\d*)-(\d*)/)
        else { return nil }
        switch (Int(match.1), Int(match.2)) {
        case (let start?, let end) where start < size:
            let end = min(end ?? size - 1, size - 1)
            return start <= end ? start..<(end + 1) : nil
        case (nil, let count?) where count > 0:
            return max(0, size - count)..<size
        default:
            return nil
        }
    }
}

/// The calls web pages make to the core.
public enum WebAPI {
    /// Which calls a page may make. Cards can contain scripts from anywhere, so
    /// their page gets as little as possible.
    public enum Access: Sendable {
        case card, trusted
    }

    static let cardMethods: Set<String> = [
        "getSchedulingStatesWithContext", "setSchedulingStates", "i18nResources",
    ]

    static let trustedMethods: Set<String> = [
        "i18nResources", "latestProgress", "setWantsAbort",
        "getDeckNames", "getDeck",
        "getNotetype", "getNotetypeNames",
        "cardStats", "getReviewLogs", "graphs", "getGraphPreferences", "setGraphPreferences",
        "completeTag",
        "congratsInfo",
        "computeFsrsParams", "computeOptimalRetention", "evaluateParamsLegacy",
        "getOptimalRetentionParameters", "simulateFsrsReview", "simulateFsrsWorkload",
        "getDeckConfigsForUpdate", "getIgnoredBeforeCount", "getRetentionWorkload",
        "setConfigJson", "getConfigBool",
    ]

    /// Whether the app has to handle the call itself.
    public static let appMethods: Set<String> = [
        "getSchedulingStatesWithContext", "setSchedulingStates",
        "updateDeckConfigs", "deckOptionsReady", "deckOptionsRequireClose",
        "getConfigJson", "searchInBrowser",
        "getProfileConfigJson", "setProfileConfigJson", "getMetaJson", "setMetaJson",
    ]

    public static func isAllowed(_ method: String, _ access: Access) -> Bool {
        switch access {
        case .card: cardMethods.contains(method)
        case .trusted: trustedMethods.contains(method) || appMethods.contains(method)
        }
    }

    /// Makes the page's requests to the core go through `ankiPost`, and gives
    /// it a way to send commands to the app. Custom schemes lose the body of
    /// requests, so these can't be served like files.
    ///
    /// `ankiPost` replies with [status, base64].
    public static let connectScript = """
        (() => {
            const handlers = window.webkit.messageHandlers;
            window.bridgeCommand = window.pycmd = (command, callback) => {
                handlers.ankiCommand.postMessage(String(command)).then((value) => {
                    if (callback) { callback(value); }
                });
                return false;
            };
            const toBase64 = (bytes) => {
                let text = "";
                for (let i = 0; i < bytes.length; i += 0x8000) {
                    text += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
                }
                return btoa(text);
            };
            const realFetch = window.fetch.bind(window);
            window.fetch = async (input, init) => {
                const url = typeof input === "string" ? input : input.url ?? String(input);
                const match = /^(?:anki:\\/\\/app)?\\/_anki\\/(\\w+)$/.exec(url);
                if (!match || init?.method !== "POST") {
                    return realFetch(input, init);
                }
                const signal = init.signal;
                signal?.throwIfAborted();
                const body = new Uint8Array(await new Response(init.body).arrayBuffer());
                const aborted = new Promise((_, reject) => {
                    signal?.addEventListener("abort", () => reject(signal.reason));
                });
                const [status, data] = await Promise.race([
                    handlers.ankiPost.postMessage([match[1], toBase64(body)]),
                    aborted,
                ]);
                const bytes = Uint8Array.from(atob(data), (c) => c.charCodeAt(0));
                // one without content must not be given any, even if empty
                return new Response(status === 204 ? null : bytes, { status });
            };
        })();
        """
}
