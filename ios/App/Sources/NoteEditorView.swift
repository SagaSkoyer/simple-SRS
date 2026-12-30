// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiKit
import SwiftUI

/// Adds notes, or edits one.
struct NoteEditorView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss
    /// The note to edit. Nil adds new ones.
    let note: Int64?
    var onSave: () -> Void = {}

    @State private var draft: NoteDraft?
    @State private var page: WebPage?
    @State private var notetypes: [Backend.NotetypeName] = []
    @State private var decks: [Backend.DeckName] = []
    @State private var tagText = ""
    @State private var suggestions: [String] = []
    @State private var changed = false
    @State private var added = 0
    @State private var busy = false

    var body: some View {
        let tr = model.tr
        NavigationStack {
            VStack(spacing: 0) {
                if draft != nil {
                    if note == nil { pickers }
                    if let page { WebPageView(page: page) }
                    tags
                } else {
                    ProgressView()
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) { formatBar }
            .navigationTitle(note == nil ? tr.actionsAddNote() : tr.iosEditNote())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(note == nil ? tr.actionsClose() : tr.actionsCancel(), action: close)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(note == nil ? tr.actionsAdd() : tr.actionsSave()) { Task { await save() } }
                        .disabled(draft == nil || busy)
                        .accessibilityIdentifier("save-note")
                }
            }
        }
        .interactiveDismissDisabled(changed)
        .task { await load() }
        .sensoryFeedback(.success, trigger: added)
    }

    // MARK: Parts

    @ViewBuilder private var pickers: some View {
        let tr = model.tr
        VStack(spacing: 0) {
            LabeledContent(tr.iosNoteType()) {
                Picker(tr.iosNoteType(), selection: notetype) {
                    ForEach(notetypes) { Text($0.name).tag($0.id) }
                }
                .accessibilityIdentifier("notetype")
            }
            LabeledContent(tr.decksDeck()) {
                Picker(tr.decksDeck(), selection: deck) {
                    ForEach(decks) { Text($0.name).tag($0.id) }
                }
                .accessibilityIdentifier("deck")
            }
            Divider()
        }
        .padding(.horizontal, 16)
    }

    private var notetype: Binding<Int64> {
        Binding(
            get: { draft?.notetype.id ?? 0 },
            set: { id in Task { await replaceDraft { try $0.newDraft(notetype: id, deck: $1.deckID ?? 1, keeping: $1) } } })
    }

    private var deck: Binding<Int64> {
        Binding(get: { draft?.deckID ?? 1 }, set: { draft?.deckID = $0 })
    }

    @ViewBuilder private var tags: some View {
        VStack(alignment: .leading, spacing: 6) {
            Divider()
            if !suggestions.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach(suggestions, id: \.self) { tag in
                            Button(tag) { complete(with: tag) }
                                .buttonStyle(.bordered)
                                .buttonBorderShape(.capsule)
                                .controlSize(.small)
                        }
                    }
                }
            }
            HStack {
                Image(systemName: "tag").foregroundStyle(.secondary).accessibilityHidden(true)
                TextField(model.tr.editingTags(), text: $tagText)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("tags")
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .onChange(of: tagText) { old, text in
            guard text != draft?.tags.joined(separator: " ") else { return }
            changed = true
            Task { await suggestTags() }
        }
    }

    @ViewBuilder private var formatBar: some View {
        let tr = model.tr
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 4) {
                format("bold", tr.editingBoldText(), "bold")
                format("italic", tr.editingItalicText(), "italic")
                format("underline", tr.editingUnderlineText(), "underline")
                format("superscript", tr.editingSuperscript(), "textformat.superscript")
                format("subscript", tr.editingSubscript(), "textformat.subscript")
                format("insertUnorderedList", tr.editingUnorderedList(), "list.bullet")
                format("insertOrderedList", tr.editingOrderedList(), "list.number")
                format("removeFormat", tr.editingRemoveFormatting(), "eraser")
                if draft?.isCloze == true {
                    tool("[…]", tr.editingClozeDeletion()) { page?.run("editor.cloze(true)") }
                        .accessibilityIdentifier("cloze")
                    tool("[=]", tr.editingClozeDeletionRepeat()) { page?.run("editor.cloze(false)") }
                }
            }
            .padding(.horizontal, 12)
        }
        .frame(height: 48)
        .background(.bar)
        .disabled(page == nil)
    }

    private func format(_ command: String, _ label: String, _ image: String) -> some View {
        Button {
            page?.run("editor.format('\(command)')")
        } label: {
            Image(systemName: image).frame(width: 44, height: 44)
        }
        .accessibilityLabel(label)
    }

    private func tool(_ text: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(text).font(.body.monospaced()).frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel(label)
    }

    // MARK: Actions

    private func load() async {
        guard draft == nil else { return }
        let id = note
        do {
            let (draft, notetypes, decks) = try await model.core.background { core in
                (
                    try id.map { try core.draft(editing: $0) } ?? core.newDraft(),
                    try core.notetypes(), try core.normalDecks(includingEmptyDefault: true)
                )
            }
            self.notetypes = notetypes
            // an empty default deck is only of use if there is no other
            self.decks = decks.count > 1 && draft.deckID != 1 ? decks.filter { $0.id != 1 } : decks
            let theme = PageTheme(night: colorScheme == .dark)
            let page = WebPage(
                model: model, access: .card,
                pages: ["/editor.html": StandardPage.editor(theme: theme)])
            page.onCommand = handle
            self.page = page
            show(draft)
            page.load("/editor.html")
        } catch {
            model.show(error)
            dismiss()
        }
    }

    private func show(_ draft: NoteDraft) {
        self.draft = draft
        tagText = draft.tags.joined(separator: " ")
        suggestions = []
        sendFields()
    }

    private func sendFields() {
        guard let draft, let page else { return }
        let fields = draft.fields.map { field in
            JSONValue.object([
                "name": .string(field.name), "hint": .string(field.hint),
                "html": .string(field.html), "font": .string(field.font),
                "fontSize": JSONValue(field.fontSize), "rtl": .bool(field.rtl),
            ])
        }
        // before the page is loaded, it asks for them itself
        page.run("window.editor?.setFields(\(JSONValue.array(fields).javaScript))")
    }

    private func handle(_ command: String) {
        if command == "ready" { return sendFields() }
        let parts = command.split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0] == "input", let index = Int(parts[1]),
            draft?.fields.indices.contains(index) == true
        else { return }
        draft?.fields[index].html = String(parts[2])
        changed = true
    }

    private func replaceDraft(
        _ work: @escaping @Sendable (Backend, NoteDraft) throws -> NoteDraft
    ) async {
        guard var current = draft else { return }
        current.tags = NoteDraft.splitTags(tagText)
        let previous = current
        do {
            show(try await model.core.background { try work($0, previous) })
        } catch {
            model.show(error)
        }
    }

    private func suggestTags() async {
        let text = tagText
        guard let last = text.split(separator: " ", omittingEmptySubsequences: false).last,
            !last.isEmpty
        else {
            suggestions = []
            return
        }
        let found = try? await model.core.background { try $0.tags(completing: String(last)) }
        guard text == tagText else { return }
        let used = Set(NoteDraft.splitTags(text))
        suggestions = (found ?? []).filter { !used.contains($0) }
    }

    private func complete(with tag: String) {
        let parts = tagText.split(separator: " ", omittingEmptySubsequences: false)
        tagText = (parts.dropLast().map(String.init) + [tag, ""]).joined(separator: " ")
        suggestions = []
    }

    private func save() async {
        guard var draft, !busy else { return }
        busy = true
        defer { busy = false }
        draft.tags = NoteDraft.splitTags(tagText)
        let saved = draft
        do {
            switch try await model.core.background({ try $0.check(saved) }) {
            case .error(let text):
                return model.show(text)
            case .warning(let text):
                let title = note == nil ? model.tr.iosAddAnyway() : model.tr.actionsSave()
                guard await model.confirms(text, action: title) else { return }
            case nil:
                break
            }
            try await model.core.background { _ = try $0.save(saved) }
            changed = false
            if note != nil {
                onSave()
                return dismiss()
            }
            added += 1
            // tags are kept for the next one
            let next = try await model.core.background { core in
                var next = try core.newDraft(
                    notetype: saved.notetype.id, deck: saved.deckID ?? 1)
                next.tags = saved.tags
                return next
            }
            show(next)
        } catch {
            model.show(error)
        }
    }

    private func close() {
        guard changed else { return dismiss() }
        model.confirm(
            model.tr.addingDiscardCurrentInput(), action: model.tr.actionsDiscard(), destructive: true
        ) {
            dismiss()
        }
    }
}
