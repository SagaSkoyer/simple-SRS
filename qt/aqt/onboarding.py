# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""The questions asked the first time Simple SRS is used.

They are shown one at a time, and can be answered again from the Tools menu.
Nothing is saved until the last one is answered. The page itself is in
data/web/js/onboarding.ts; this module fills it in and applies the answers.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

import aqt
from anki.collection import Collection
from anki.decks import DeckId, UpdateDeckConfigs
from aqt import ankiconnect
from aqt.operations import QueryOp
from aqt.qt import *
from aqt.rwkv_options import CONFIG_KEY as RWKV_OPTIONS_KEY
from aqt.rwkv_options import PULLED_TODAY_KEY, RwkvOptions, load_options, save_options
from aqt.time_budget import CONFIG_KEY as TIME_BUDGET_KEY
from aqt.time_budget import (
    DEFAULT_MINUTES,
    MAX_MINUTES,
    STUDY_SETUP_KEY,
    DeckBudget,
    TimeBudgetSettings,
    load_settings,
    load_setup,
    save_settings,
    save_setup,
    top_level_decks,
)
from aqt.utils import disable_help_button, restoreGeom, saveGeom, tr
from aqt.webview import AnkiWebView, AnkiWebViewKind

if TYPE_CHECKING:
    import aqt.main

# in the profile, so closing the questions unanswered is remembered as well
SEEN_KEY = "onboardingSeen"

# percent, as in the deck options
MIN_RETENTION = 70
MAX_RETENTION = 99


@dataclass
class DeckAnswer:
    enabled: bool
    minutes: int


@dataclass
class Answers:
    used_anki: bool
    use_fsrs: bool
    time_based: bool
    ankiconnect: bool = True
    # only asked if RWKV was chosen: it picks the day's cards, but they are
    # ordered as Anki does, with its learning steps
    learning_steps: bool = False
    # time for each deck without a time of its own
    default_minutes: int = DEFAULT_MINUTES
    # only for someone who has used Anki before, and has decks
    decks: dict[DeckId, DeckAnswer] = field(default_factory=dict)
    # these are only asked if RWKV was chosen without a study time
    once_per_day: bool = False
    # desired retention of decks and subdecks in percent; None uses the preset's
    retentions: dict[DeckId, int | None] = field(default_factory=dict)
    # for someone who has no decks; None leaves it alone
    default_retention: int | None = None

    @property
    def pulls_due_cards(self) -> bool:
        "Whether RWKV picks the due cards, with no study time."
        return not self.use_fsrs and not self.time_based

    @classmethod
    def from_json(cls, data: dict[str, Any]) -> Answers:
        return cls(
            used_anki=bool(data["usedAnki"]),
            use_fsrs=bool(data["useFsrs"]),
            time_based=bool(data["timeBased"]),
            ankiconnect=bool(data["ankiconnect"]),
            learning_steps=bool(data["learningSteps"]),
            default_minutes=int(data["defaultMinutes"]),
            decks={
                DeckId(int(deck["id"])): DeckAnswer(
                    enabled=bool(deck["enabled"]),
                    minutes=int(deck["minutes"]),
                )
                for deck in data["decks"]
            },
            once_per_day=bool(data["oncePerDay"]),
            retentions={
                DeckId(int(deck["id"])): deck["own"] for deck in data["retentions"]
            },
            default_retention=data["defaultRetention"]["own"],
        )


def should_show(col: Collection, profile: dict[str, Any]) -> bool:
    """Whether this is the first use: not if the questions were shown before,
    or the collection was already set up, here or on a synced device."""
    return not profile.get(SEEN_KEY) and not any(
        col.get_config(key, None)
        for key in (STUDY_SETUP_KEY, TIME_BUDGET_KEY, RWKV_OPTIONS_KEY)
    )


def _any_deck_enabled(settings: TimeBudgetSettings) -> bool:
    return any(deck.enabled for deck in settings.decks.values())


def _own_retention(col: Collection, did: DeckId) -> int | None:
    """The deck's own desired retention in percent, or None if it uses its
    preset's."""
    deck = col.decks.get(did, default=False)
    return deck.get("desiredRetention") if deck else None


def _preset_retention(col: Collection, did: DeckId) -> int:
    return round(col.decks.config_dict_for_deck_id(did)["desiredRetention"] * 100)


def _set_retention(col: Collection, did: DeckId, percent: int | None) -> None:
    # the preset may be used by other decks, so it is left alone
    deck = col.decks.get(did, default=False)
    if deck and deck.get("desiredRetention") != percent:
        deck["desiredRetention"] = percent
        col.decks.update_dict(deck)


def _retentions(col: Collection) -> list[dict[str, Any]]:
    """Every deck, with subdecks after their parent. A subdeck with the same
    desired retention as its parent follows it when that is changed."""
    decks: list[dict[str, Any]] = []
    # the last deck seen on each level
    parents: list[dict[str, Any]] = []
    for deck in col.decks.all_names_and_ids(
        skip_empty_default=True, include_filtered=False
    ):
        did = DeckId(deck.id)
        level = deck.name.count("::")
        entry = {
            "id": str(did),
            "name": deck.name.rsplit("::", 1)[-1],
            "level": level,
            "own": _own_retention(col, did),
            "preset": _preset_retention(col, did),
        }
        parent = parents[level - 1] if 0 < level <= len(parents) else None
        entry["follows"] = parent is not None and all(
            entry[key] == parent[key] for key in ("own", "preset")
        )
        parents[level:] = [entry]
        decks.append(entry)
    return decks


def page_state(col: Collection) -> dict[str, Any]:
    """What the page starts with: the current settings, or the recommended
    ones if the questions were not answered before."""
    answered = col.get_config(STUDY_SETUP_KEY, None) is not None
    setup = load_setup(col)
    settings = load_settings(col)
    # with no time set anywhere, suggest one for every deck
    suggest_all = setup.default_minutes is None and not _any_deck_enabled(settings)
    default_minutes = setup.default_minutes or DEFAULT_MINUTES
    decks = []
    for did, name in top_level_decks(col):
        deck = settings.decks.get(did)
        span = deck.overrides.minutes_range() if deck else None
        decks.append(
            {
                "id": str(did),
                "name": name,
                "enabled": suggest_all
                or (deck.enabled if deck else setup.default_minutes is not None),
                "minutes": deck.minutes if deck else default_minutes,
                # a week of times, which is set elsewhere
                "week": tr.qt_misc_time_budget_minutes_range(
                    min=str(span[0]), max=str(span[1])
                )
                if span
                else None,
            }
        )
    return {
        "usedAnki": setup.used_anki,
        "useFsrs": setup.use_fsrs,
        "learningSteps": setup.learning_steps,
        "timeBased": not (answered and suggest_all),
        "defaultMinutes": default_minutes,
        "maxMinutes": MAX_MINUTES,
        "decks": decks,
        "oncePerDay": load_options(col).once_per_day,
        "retentions": _retentions(col),
        "defaultRetention": {
            "id": "",
            "name": tr.qt_misc_onboarding_retention_new_decks(),
            "level": 0,
            "own": None,
            "preset": _preset_retention(col, DeckId(1)),
            "follows": False,
        },
        "minRetention": MIN_RETENTION,
        "maxRetention": MAX_RETENTION,
    }


def _update_fsrs_memory(col: Collection) -> None:
    """FSRS is always on, but a card only gets its memory state when it is
    answered. Saving the deck options works it out for every card, if that has
    not been done yet. Due dates are left as they are."""
    did = col.decks.get_current_id()
    if col.decks.is_filtered(did):
        did = DeckId(1)
    current = col.decks.get_deck_configs_for_update(did)
    config = next(
        entry.config
        for entry in current.all_config
        if entry.config.id == current.current_deck.config_id
    )
    col.decks.update_deck_configs(
        UpdateDeckConfigs(
            target_deck_id=did,
            configs=[config],
            card_state_customizer=current.card_state_customizer,
            limits=current.current_deck.limits,
            new_cards_ignore_review_limit=current.new_cards_ignore_review_limit,
            fsrs=True,
            apply_all_parent_limits=current.apply_all_parent_limits,
            fsrs_health_check=current.fsrs_health_check,
        )
    )


def apply_answers(col: Collection, answers: Answers) -> None:
    has_decks = bool(top_level_decks(col))
    if not has_decks and not answers.used_anki:
        did = col.decks.id(tr.qt_misc_onboarding_placeholder_deck())
        assert did is not None
        col.decks.set_current(DeckId(did))

    setup = load_setup(col)
    setup.used_anki = answers.used_anki
    setup.use_fsrs = answers.use_fsrs
    setup.learning_steps = answers.learning_steps and not answers.use_fsrs
    settings = load_settings(col)
    if not answers.time_based:
        # the times are kept, in case the answer changes
        setup.default_minutes = None
        for deck in settings.decks.values():
            deck.enabled = False
    elif answers.used_anki and has_decks:
        for did, answer in answers.decks.items():
            deck = settings.decks.setdefault(did, DeckBudget())
            deck.enabled = answer.enabled
            deck.minutes = answer.minutes
    else:
        if setup.default_minutes is None and not _any_deck_enabled(settings):
            # back from due card counts
            for deck in settings.decks.values():
                deck.enabled = True
        setup.default_minutes = answers.default_minutes

    if answers.use_fsrs:
        _update_fsrs_memory(col)
    if answers.pulls_due_cards:
        if has_decks:
            for did, retention in answers.retentions.items():
                _set_retention(col, did, retention)
        elif answers.default_retention is not None:
            # the preset new decks start with
            config = col.decks.config_dict_for_deck_id(DeckId(1))
            config["desiredRetention"] = answers.default_retention / 100
            col.decks.update_config(config)
    save_options(
        col,
        RwkvOptions(all_decks=not answers.use_fsrs, once_per_day=answers.once_per_day),
    )
    # the new answers apply from now on, not from tomorrow
    col.remove_config(PULLED_TODAY_KEY)
    save_settings(col, settings)
    save_setup(col, setup)


def _strings() -> dict[str, str]:
    return {
        "usedAnki": tr.qt_misc_onboarding_used_anki(),
        "yes": tr.qt_misc_onboarding_yes(),
        "no": tr.qt_misc_onboarding_no(),
        "prediction": tr.qt_misc_onboarding_prediction(),
        "neuralNet": tr.qt_misc_onboarding_neural_net(),
        "neuralNetHelp": tr.qt_misc_onboarding_neural_net_help(),
        "fsrs": tr.qt_misc_onboarding_fsrs(),
        "fsrsHelp": tr.qt_misc_onboarding_fsrs_help(),
        "ordering": tr.qt_misc_onboarding_ordering(),
        "orderingSteps": tr.qt_misc_onboarding_ordering_steps(),
        "target": tr.qt_misc_onboarding_target(),
        "timeBased": tr.qt_misc_onboarding_time_based(),
        "timeBasedHelp": tr.qt_misc_onboarding_time_based_help(),
        "dueCounts": tr.qt_misc_onboarding_due_counts(),
        "dueCountsHelp": tr.qt_misc_onboarding_due_counts_help(),
        "recommended": tr.qt_misc_onboarding_recommended(),
        "notRecommended": tr.qt_misc_onboarding_not_recommended(),
        "ankiconnect": tr.qt_misc_onboarding_ankiconnect(),
        "ankiconnectHelp": tr.qt_misc_onboarding_ankiconnect_help(),
        "ankiconnectYesHelp": tr.qt_misc_onboarding_ankiconnect_yes_help(),
        "ankiconnectNoHelp": tr.qt_misc_onboarding_ankiconnect_no_help(),
        "ankiconnectLater": tr.qt_misc_onboarding_ankiconnect_later(),
        "deckMinutes": tr.qt_misc_onboarding_deck_minutes(),
        "defaultMinutes": tr.qt_misc_onboarding_default_minutes(),
        "minutesEachDeck": tr.qt_misc_onboarding_minutes_each_deck(),
        "minutesPerDay": tr.qt_misc_onboarding_minutes_per_day(),
        "placeholderHelp": tr.qt_misc_onboarding_placeholder_help(),
        "defaultHelp": tr.qt_misc_onboarding_default_help(),
        "minutesLater": tr.qt_misc_onboarding_minutes_later(),
        "pull": tr.qt_misc_onboarding_pull(),
        "pullOnce": tr.qt_misc_onboarding_pull_once(),
        "pullOnceHelp": tr.qt_misc_onboarding_pull_once_help(),
        "pullLive": tr.qt_misc_onboarding_pull_live(),
        "pullLiveHelp": tr.qt_misc_onboarding_pull_live_help(),
        "retention": tr.qt_misc_onboarding_retention(),
        "retentionPresetHelp": tr.qt_misc_onboarding_retention_preset_help(),
        "expand": tr.browsing_sidebar_expand(),
        "collapse": tr.browsing_sidebar_collapse(),
        "retentionOnceHelp": tr.qt_misc_onboarding_retention_once_help(),
        "retentionLiveHelp": tr.qt_misc_onboarding_retention_live_help(),
        # filled in by the page as the times change
        "total": tr.qt_misc_onboarding_total(minutes="%m"),
        "noDecksSelected": tr.qt_misc_onboarding_no_decks_selected(),
        "step": tr.qt_misc_onboarding_step(current="%c", last="%t"),
        "back": tr.qt_misc_onboarding_back(),
        "continue": tr.qt_misc_onboarding_continue(),
        "finish": tr.qt_misc_onboarding_finish(),
    }


class OnboardingDialog(QDialog):
    silentlyClose = True
    GEOM_KEY = "onboarding"

    def __init__(self, mw: aqt.main.AnkiQt) -> None:
        super().__init__(mw)
        self.mw = mw
        mw.garbage_collect_on_dialog_finish(self)
        self.setWindowTitle(tr.qt_misc_onboarding_title())
        disable_help_button(self)
        self.setWindowModality(Qt.WindowModality.ApplicationModal)
        self.setMinimumSize(420, 480)
        self.resize(780, 580)
        restoreGeom(self, self.GEOM_KEY)

        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        self.web: AnkiWebView | None = AnkiWebView(
            self, kind=AnkiWebViewKind.ONBOARDING
        )
        self.web.set_bridge_command(self._on_bridge_cmd, self)
        layout.addWidget(self.web)
        qconnect(self.finished, self._on_finished)

        assert mw.col is not None
        state = {
            **page_state(mw.col),
            "ankiconnect": ankiconnect.config.enabled(),
        }
        data = {"tr": _strings(), "state": state}
        # a deck name must not be able to end the script
        payload = json.dumps(data).replace("<", "\\u003c")
        self.web.stdHtml(
            f"<form id=onboarding></form><script>onboarding({payload})</script>",
            css=["css/onboarding.css"],
            js=["js/onboarding.js"],
            context=self,
        )
        self.show()
        self.web.setFocus()

    def _on_bridge_cmd(self, cmd: str) -> bool:
        if cmd.startswith("finish:"):
            answers = Answers.from_json(json.loads(cmd.removeprefix("finish:")))
            mw = self.mw
            self.accept()
            ankiconnect.set_enabled(mw, answers.ankiconnect)

            def on_applied() -> None:
                mw.reset()
                # screens refresh once their window has focus, which nothing
                # in it has had yet on first use
                mw.web.setFocus()

            # choosing FSRS may go through every card
            QueryOp(
                parent=mw,
                op=lambda col: apply_answers(col, answers),
                success=lambda _: on_applied(),
            ).with_progress().run_in_background()
        return False

    def _on_finished(self, _result: int) -> None:
        saveGeom(self, self.GEOM_KEY)
        if self.web:
            self.web.cleanup()
            self.web = None


def open_onboarding(mw: aqt.main.AnkiQt) -> OnboardingDialog:
    return OnboardingDialog(mw)


def maybe_show_onboarding(mw: aqt.main.AnkiQt) -> None:
    """Asks the questions on first use."""
    profile = mw.pm.profile
    if mw.col is None or profile is None or mw.safeMode:
        return
    if should_show(mw.col, profile):
        profile[SEEN_KEY] = True
        open_onboarding(mw)
