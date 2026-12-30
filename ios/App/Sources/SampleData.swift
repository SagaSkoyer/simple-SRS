// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

#if DEBUG
    import AnkiKit
    import AnkiProto
    import Foundation

    /// A small collection for the UI tests, so that they don't depend on what
    /// is on the device.
    enum SampleData {
        private static var arguments: [String] { ProcessInfo.processInfo.arguments }
        static var isWanted: Bool { arguments.contains("-sample-data") }
        /// Setting the appearance of the simulator doesn't always work.
        static var isDark: Bool { arguments.contains("-dark") }
        /// As if the app was just installed.
        private static var isEmpty: Bool { arguments.contains("-sample-empty") }

        static func makeFolder() -> CollectionFolder {
            UserDefaults.standard.removeObject(forKey: "twoButtonReviews")
            return CollectionFolder(
                url: FileManager.default.temporaryDirectory
                    .appendingPathComponent("Sample-\(UUID().uuidString)", isDirectory: true))
        }

        static func fill(_ core: Backend, folder: CollectionFolder) throws {
            guard !isEmpty else { return }
            let languages = try core.addDeck(named: "Languages")
            let dutch = try core.addDeck(named: "Languages::Dutch")
            let geography = try core.addDeck(named: "Geography")
            let typing = try core.addDeck(named: "Typing")
            try core.setCollapsed(false, deck: languages)

            try writeTone(to: folder.media.appendingPathComponent("tone.wav"))
            let types = Dictionary(
                uniqueKeysWithValues: try core.notetypes().map { ($0.name, $0.id) })
            func add(_ type: String, _ deck: Int64, _ fields: String...) throws {
                var draft = try core.newDraft(notetype: types[type]!, deck: deck)
                for (index, field) in fields.enumerated() { draft.fields[index].html = field }
                draft.tags = ["sample"]
                try core.save(draft)
            }
            try add("Basic", dutch, "de fiets [sound:tone.wav]", "the bicycle")
            try add("Basic", dutch, "het huis", "the house")
            try add("Basic", dutch, "de boom", "the tree")
            try add("Cloze", geography, "The capital of {{c1::Norway}} is {{c2::Oslo}}.")
            try add("Basic", geography, "Area of a circle", "\\(\\pi r^2\\)")
            try add("Basic (type in the answer)", typing, "2 + 2", "four")

            var settings = TimeBudgetSettings()
            settings.decks[languages] = DeckBudget(minutes: 20)
            try core.save(settings)
            var options = RwkvOptions()
            options.allDecks = true
            try core.save(options)
        }

        /// A quarter of a second of a tone.
        private static func writeTone(to url: URL) throws {
            let rate = 8000
            let samples = (0..<rate / 4).map { index in
                UInt8(128 + 60 * sin(Double(index) * 2 * .pi * 440 / Double(rate)))
            }
            func bytes<Value: FixedWidthInteger>(_ value: Value) -> Data {
                withUnsafeBytes(of: value.littleEndian) { Data($0) }
            }
            var data = Data("RIFF".utf8) + bytes(UInt32(36 + samples.count)) + Data("WAVEfmt ".utf8)
            data += bytes(UInt32(16)) + bytes(UInt16(1)) + bytes(UInt16(1))
            data += bytes(UInt32(rate)) + bytes(UInt32(rate)) + bytes(UInt16(1)) + bytes(UInt16(8))
            data += Data("data".utf8) + bytes(UInt32(samples.count)) + Data(samples)
            try data.write(to: url)
        }
    }
#endif
