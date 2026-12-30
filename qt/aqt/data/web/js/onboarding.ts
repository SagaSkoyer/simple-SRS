/* Copyright: Anki Software, LLC and contributors
 * License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html */

// The first-use questions; see qt/aqt/onboarding.py.

interface OnboardingDeck {
    id: string;
    name: string;
    enabled: boolean;
    minutes: number;
    // set when the deck has a time for each weekday instead
    week: string | null;
}

// Desired retentions are in percent.
interface OnboardingRetention {
    id: string;
    name: string;
    // how many decks it is inside of; subdecks are listed after their parent
    level: number;
    // null uses the one of the preset
    own: number | null;
    preset: number;
    // changed along with the parent's, until it is changed itself
    follows: boolean;
}

interface OnboardingState {
    usedAnki: boolean | null;
    // only asked of someone who has used Anki
    useFsrs: boolean;
    // only asked if the neural net was chosen as well
    learningSteps: boolean;
    timeBased: boolean;
    // unset where the add-on isn't available, and then not asked about
    ankiconnect?: boolean;
    defaultMinutes: number;
    maxMinutes: number;
    decks: OnboardingDeck[];
    // these are only asked if the neural net was chosen without a study time
    oncePerDay: boolean;
    retentions: OnboardingRetention[];
    // shown if there are no decks
    defaultRetention: OnboardingRetention;
    minRetention: number;
    maxRetention: number;
}

interface OnboardingOption {
    value: boolean;
    title: string;
    help?: string;
    recommended?: boolean;
}

const MINUTES_STEP = 5;

function element<K extends keyof HTMLElementTagNameMap>(
    tag: K,
    props: Partial<HTMLElementTagNameMap[K]> = {},
    ...children: (Node | string)[]
): HTMLElementTagNameMap[K] {
    const node = Object.assign(document.createElement(tag), props);
    node.append(...children);
    return node;
}

function onboarding(data: { tr: Record<string, string>; state: OnboardingState }): void {
    const { tr, state } = data;
    const form = document.getElementById("onboarding") as HTMLFormElement;
    let step = 0;
    // decks whose subdecks are shown, by ID
    const expanded = new Set<string>();

    // The state with RWKV in place of the answers to questions that are not
    // asked. Kept apart, so going back brings back the earlier answers.
    function answers(): OnboardingState {
        // a newcomer has no reason to prefer anything else
        const useFsrs = !!state.usedAnki && state.useFsrs;
        const learningSteps = !!state.usedAnki && !useFsrs && state.learningSteps;
        return { ...state, useFsrs, learningSteps };
    }

    function questions(): (() => [string, HTMLElement[]])[] {
        return [
            usedAnki,
            ...(state.usedAnki ? [prediction] : []),
            ...(state.usedAnki && !state.useFsrs ? [ordering] : []),
            ...(state.ankiconnect === undefined ? [] : [ankiconnect]),
            target,
            ...(state.timeBased ? [minutes] : []),
            ...(!state.timeBased && !answers().useFsrs ? [pull, retention] : []),
        ];
    }

    function choice(
        key:
            | "usedAnki"
            | "useFsrs"
            | "learningSteps"
            | "timeBased"
            | "ankiconnect"
            | "oncePerDay",
        options: OnboardingOption[],
    ): HTMLElement {
        const group = element("div", { className: "options" });
        group.setAttribute("role", "radiogroup");
        group.setAttribute("aria-labelledby", "question");
        const update = () => {
            group.classList.toggle("answered", state[key] !== null);
            for (const label of Array.from(group.children)) {
                label.classList.toggle("selected", label.querySelector("input").checked);
            }
        };
        for (const option of options) {
            const input = element("input", {
                type: "radio",
                name: key,
                checked: state[key] === option.value,
                onchange: () => {
                    state[key] = option.value;
                    update();
                    updateProgress();
                },
            });
            const label = element("label", {}, input, element("b", {}, option.title));
            if (option.help) {
                label.append(element("small", {}, option.help));
            }
            if (option.recommended !== undefined) {
                label.append(
                    element(
                        "em",
                        { className: option.recommended ? "good" : "bad" },
                        option.recommended ? tr.recommended : tr.notRecommended,
                    ),
                );
            }
            group.append(label);
        }
        update();
        return group;
    }

    function minutesInput(value: number, label: string, onChange: (value: number) => void) {
        const input = element("input", {
            type: "number",
            min: "1",
            max: String(state.maxMinutes),
            required: true,
            value: String(value),
            oninput: () => {
                if (input.validity.valid) {
                    onChange(input.valueAsNumber);
                }
            },
        });
        input.setAttribute("aria-label", label);
        return input;
    }

    function deckMinutes(): HTMLElement[] {
        const total = element("p", { className: "hint" });
        const updateTotal = () => {
            // a week of times has no single number to add
            const decks = state.decks.filter((deck) => deck.enabled);
            const minutes = decks.reduce((sum, deck) => sum + deck.minutes, 0);
            total.hidden = decks.some((deck) => deck.week);
            total.textContent = decks.length
                ? tr.total.replace("%m", String(minutes))
                : tr.noDecksSelected;
        };
        const list = element("ul");
        for (const deck of state.decks) {
            const time = element("span", { className: "time" });
            const row = element("li");
            const update = () => {
                row.classList.toggle("off", !deck.enabled);
                for (const input of Array.from(time.querySelectorAll("input"))) {
                    input.disabled = !deck.enabled;
                }
                updateTotal();
            };
            time.append(
                deck.week ?? minutesInput(deck.minutes, deck.name, (value) => {
                    deck.minutes = value;
                    updateTotal();
                }),
                element("span", {}, tr.minutesPerDay),
            );
            const enabled = element("input", {
                type: "checkbox",
                checked: deck.enabled,
                onchange: () => {
                    deck.enabled = enabled.checked;
                    update();
                },
            });
            row.append(element("label", {}, enabled, element("span", {}, deck.name)), time);
            list.append(row);
            update();
        }
        return [list, total];
    }

    function defaultMinutes(): HTMLElement[] {
        const input = minutesInput(state.defaultMinutes, tr.minutesEachDeck, (value) => {
            state.defaultMinutes = value;
        });
        const button = (text: string, direction: number) =>
            element("button", {
                type: "button",
                onclick: () => {
                    // to the next multiple, so 32 goes to 35 or 30
                    const steps = state.defaultMinutes / MINUTES_STEP;
                    const next = direction > 0 ? Math.floor(steps) + 1 : Math.ceil(steps) - 1;
                    state.defaultMinutes = Math.min(
                        state.maxMinutes,
                        Math.max(1, next * MINUTES_STEP),
                    );
                    input.value = String(state.defaultMinutes);
                },
            }, text);
        const makesDeck = state.usedAnki === false && !state.decks.length;
        return [
            element("div", { className: "stepper" }, button("−", -1), input, button("+", 1)),
            element("p", { className: "hint" }, element("b", {}, tr.minutesEachDeck)),
            element("p", { className: "hint" }, makesDeck ? tr.placeholderHelp : tr.defaultHelp),
        ];
    }

    function usedAnki(): [string, HTMLElement[]] {
        return [tr.usedAnki, [
            choice("usedAnki", [
                { value: true, title: tr.yes },
                { value: false, title: tr.no },
            ]),
        ]];
    }

    function prediction(): [string, HTMLElement[]] {
        return [tr.prediction, [
            choice("useFsrs", [
                {
                    value: false,
                    title: tr.neuralNet,
                    help: tr.neuralNetHelp,
                    recommended: true,
                },
                { value: true, title: tr.fsrs, help: tr.fsrsHelp },
            ]),
        ]];
    }

    function ordering(): [string, HTMLElement[]] {
        return [tr.ordering, [
            choice("learningSteps", [
                { value: false, title: tr.neuralNet, recommended: true },
                { value: true, title: tr.orderingSteps },
            ]),
        ]];
    }

    function target(): [string, HTMLElement[]] {
        return [tr.target, [
            choice("timeBased", [
                {
                    value: true,
                    title: tr.timeBased,
                    help: tr.timeBasedHelp,
                    recommended: true,
                },
                {
                    value: false,
                    title: tr.dueCounts,
                    help: tr.dueCountsHelp,
                    // only the neural net depends on a set study time
                    recommended: answers().useFsrs ? undefined : false,
                },
            ]),
        ]];
    }

    function ankiconnect(): [string, HTMLElement[]] {
        return [tr.ankiconnect, [
            element("p", { className: "hint intro" }, tr.ankiconnectHelp),
            choice("ankiconnect", [
                {
                    value: true,
                    title: tr.yes,
                    help: tr.ankiconnectYesHelp,
                    recommended: true,
                },
                { value: false, title: tr.no, help: tr.ankiconnectNoHelp },
            ]),
            element("p", { className: "hint later" }, tr.ankiconnectLater),
        ]];
    }

    function minutes(): [string, HTMLElement[]] {
        const later = element("p", { className: "hint" }, tr.minutesLater);
        return state.usedAnki && state.decks.length
            ? [tr.deckMinutes, [...deckMinutes(), later]]
            : [tr.defaultMinutes, [...defaultMinutes(), later]];
    }

    function pull(): [string, HTMLElement[]] {
        return [tr.pull, [
            choice("oncePerDay", [
                { value: true, title: tr.pullOnce, help: tr.pullOnceHelp },
                { value: false, title: tr.pullLive, help: tr.pullLiveHelp },
            ]),
        ]];
    }

    function retentionList(decks: OnboardingRetention[]): HTMLElement {
        const hasSubdecks = decks.some((deck) => deck.level > 0);
        const parents: number[] = [];
        const rows = decks.map((deck, index) => {
            parents.length = deck.level;
            const parent = parents[deck.level - 1];
            parents[deck.level] = index;
            const toggle = element("button", {
                type: "button",
                className: "toggle",
                onclick: () => {
                    if (!expanded.delete(deck.id)) {
                        expanded.add(deck.id);
                    }
                    updateShown();
                },
            });
            const input = element("input", {
                type: "number",
                id: `retention-${index}`,
                min: String(state.minRetention),
                max: String(state.maxRetention),
                oninput: () => {
                    if (input.validity.valid) {
                        // emptied, it goes back to the preset's
                        deck.own = input.value ? input.valueAsNumber : null;
                        deck.follows = false;
                        updateFollowers(index);
                    }
                    input.classList.toggle("preset", !input.value);
                },
                onchange: () => {
                    if (input.validity.valid) {
                        rows[index].updateValue();
                    }
                },
                // it can't be pointed out while it is hidden
                oninvalid: () => {
                    for (let i = parent; i !== undefined; i = rows[i].parent) {
                        expanded.add(decks[i].id);
                    }
                    updateShown();
                },
            });
            const updateValue = () => {
                input.value = String(deck.own ?? deck.preset);
                input.classList.toggle("preset", deck.own === null);
            };
            updateValue();
            const node = element(
                "li",
                {},
                ...(hasSubdecks ? [toggle] : []),
                element("label", { htmlFor: input.id }, deck.name),
                element("span", { className: "time" }, input, "%"),
            );
            node.style.setProperty("--level", String(deck.level));
            return { node, toggle, parent, updateValue };
        });

        function updateFollowers(changed: number): void {
            decks.forEach((deck, index) => {
                if (deck.follows && rows[index].parent === changed) {
                    deck.own = decks[changed].own;
                    rows[index].updateValue();
                    updateFollowers(index);
                }
            });
        }

        function updateShown(): void {
            rows.forEach(({ node, toggle, parent }, index) => {
                node.hidden = parent !== undefined
                    && (!!rows[parent].node.hidden || !expanded.has(decks[parent].id));
                const open = expanded.has(decks[index].id);
                toggle.classList.toggle("none", !rows.some((row) => row.parent === index));
                toggle.setAttribute("aria-expanded", String(open));
                toggle.setAttribute(
                    "aria-label",
                    `${open ? tr.collapse : tr.expand}: ${decks[index].name}`,
                );
            });
        }

        updateShown();
        return element("ul", {}, ...rows.map((row) => row.node));
    }

    function retention(): [string, HTMLElement[]] {
        const decks = state.retentions.length ? state.retentions : [state.defaultRetention];
        const help = state.oncePerDay ? tr.retentionOnceHelp : tr.retentionLiveHelp;
        return [tr.retention, [
            retentionList(decks),
            element("p", { className: "hint" }, help),
            element("p", { className: "hint" }, tr.retentionPresetHelp),
        ]];
    }

    const progress = element("div", { className: "progress" });
    const main = element("main");
    const back = element("button", {
        type: "button",
        onclick: () => {
            step--;
            draw();
        },
    }, tr.back);
    const next = element("button", { className: "primary" });

    // apart from draw(), so picking an answer does not redraw the question
    function updateProgress(): void {
        const count = questions().length;
        const text = tr.step.replace("%c", String(step + 1)).replace("%t", String(count));
        progress.replaceChildren(element("span", {}, text));
        for (let i = 0; i < count; i++) {
            progress.append(element("i", { className: i <= step ? "done" : "" }));
        }
        back.hidden = step === 0;
        next.textContent = step === count - 1 ? tr.finish : tr.continue;
        next.disabled = state.usedAnki === null;
    }

    function draw(): void {
        const [title, content] = questions()[step]();
        main.replaceChildren(element("h1", { id: "question" }, title), ...content);
        updateProgress();
        (main.querySelector<HTMLElement>("input:checked") ?? main.querySelector("input"))?.focus();
    }

    form.append(progress, main, element("footer", {}, back, next));
    form.onsubmit = (event) => {
        event.preventDefault();
        if (step < questions().length - 1) {
            step++;
            draw();
        } else {
            next.disabled = true;
            pycmd(`finish:${JSON.stringify(answers())}`);
        }
    };
    draw();
}

// called by the page
Object.assign(window, { onboarding });
