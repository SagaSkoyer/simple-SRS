/* Copyright: Anki Software, LLC and contributors
 * License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html */

// The fields of the note editor. The app calls the functions of `editor`, and
// is told about changes by "input:<index>:<html>".
const editor = (() => {
    let current = null;

    function elements() {
        return Array.from(document.querySelectorAll(".field"));
    }

    function updateEmpty(field) {
        const empty = !field.textContent && !field.querySelector("img, hr, table, li");
        field.classList.toggle("empty", empty);
    }

    function changed(field) {
        updateEmpty(field);
        window.bridgeCommand(`input:${field.dataset.index}:${field.innerHTML}`);
    }

    function setFields(fields) {
        document.getElementById("fields").replaceChildren(...fields.flatMap((field, index) => {
            const label = document.createElement("label");
            label.textContent = field.name;
            const input = document.createElement("div");
            input.className = "field";
            input.contentEditable = "true";
            input.dataset.index = index;
            input.dataset.hint = field.hint;
            input.dir = field.rtl ? "rtl" : "auto";
            input.style.fontFamily = field.font;
            input.style.fontSize = `${Math.min(Math.max(field.fontSize, 16), 28)}px`;
            input.setAttribute("role", "textbox");
            input.setAttribute("aria-multiline", "true");
            input.setAttribute("aria-label", field.name);
            input.innerHTML = field.html;
            input.onfocus = () => {
                current = input;
            };
            input.oninput = () => changed(input);
            // without the styles of where it was copied from
            input.onpaste = (event) => {
                event.preventDefault();
                const text = event.clipboardData.getData("text/plain");
                document.execCommand("insertText", false, text);
            };
            updateEmpty(input);
            return [label, input];
        }));
        current = elements()[0] ?? null;
    }

    function format(command) {
        current?.focus();
        document.execCommand(command);
    }

    // the number a new cloze deletion gets, or that of the last one
    function clozeNumber(isNew) {
        const text = elements().map((field) => field.innerHTML).join(" ");
        const numbers = Array.from(text.matchAll(/\{\{c(\d+)::/g), (match) => Number(match[1]));
        const highest = Math.max(0, ...numbers);
        return Math.max(1, isNew ? highest + 1 : highest);
    }

    function cloze(isNew) {
        if (!current) {
            return;
        }
        current.focus();
        const selection = window.getSelection();
        if (!selection.rangeCount) {
            return;
        }
        const range = selection.getRangeAt(0);
        const content = document.createElement("div");
        content.append(range.cloneContents());
        const wasEmpty = range.collapsed;
        document.execCommand(
            "insertHTML",
            false,
            `{{c${clozeNumber(isNew)}::${content.innerHTML}}}`,
        );
        if (wasEmpty) {
            // to between the colons and the braces
            selection.modify("move", "backward", "character");
            selection.modify("move", "backward", "character");
        }
    }

    return { setFields, format, cloze };
})();

window.editor = editor;
window.bridgeCommand("ready");
