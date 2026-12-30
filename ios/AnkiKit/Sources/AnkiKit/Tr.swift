// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import Foundation

public protocol TrArgument {
    var trValue: Anki_I18n_TranslateArgValue { get }
}

extension Int: TrArgument {
    public var trValue: Anki_I18n_TranslateArgValue { .with { $0.number = Double(self) } }
}

extension Double: TrArgument {
    public var trValue: Anki_I18n_TranslateArgValue { .with { $0.number = self } }
}

extension String: TrArgument {
    public var trValue: Anki_I18n_TranslateArgValue { .with { $0.str = self } }
}

/// The translations. There is a method for each string in ftl/, written by
/// ios/codegen.
public struct Tr: Sendable {
    let backend: Backend

    func translate(_ module: UInt32, _ message: UInt32, _ args: [String: any TrArgument]) -> String {
        var request = Anki_I18n_TranslateStringRequest()
        request.moduleIndex = module
        request.messageIndex = message
        request.args = args.mapValues(\.trValue)
        return (try? backend.translateString(request).val) ?? ""
    }
}

extension String {
    /// Without the invisible marks Fluent puts around the values it inserts.
    public var withoutIsolation: String {
        String(unicodeScalars.filter { $0 != "\u{2068}" && $0 != "\u{2069}" })
    }
}
