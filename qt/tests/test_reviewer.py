# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

from __future__ import annotations

from types import SimpleNamespace
from typing import Any
from unittest.mock import MagicMock

import pytest

import anki.lang
import aqt
from anki.consts import CARD_TYPE_NEW, CARD_TYPE_REV
from aqt.ankiconnect.vendor.gui import Gui
from aqt.profiles import ProfileManager
from aqt.reviewer import Reviewer


def _reviewer(state: str) -> tuple[Any, list[int], list[int]]:
    """A reviewer with just enough on it for the global shortcuts."""
    reviewer: Any = Reviewer.__new__(Reviewer)
    reviewer.mw = SimpleNamespace(state="review")
    reviewer.card = SimpleNamespace(id=1)
    reviewer.state = state
    graded: list[int] = []
    flipped: list[int] = []
    reviewer._answerCard = graded.append
    reviewer._getTypedAnswer = lambda: flipped.append(1)
    return reviewer, graded, flipped


def test_global_grade_needs_the_answer_side() -> None:
    reviewer, graded, flipped = _reviewer("question")
    # the front of the card can't be graded, and isn't flipped to grade it
    reviewer.answer_card_from_global_shortcut(3)
    assert graded == []
    assert flipped == []
    # nor can a card on its way out
    reviewer.state = "transition"
    reviewer.answer_card_from_global_shortcut(3)
    assert graded == []
    # the back of the card can
    reviewer.state = "answer"
    reviewer.answer_card_from_global_shortcut(3)
    assert graded == [3]


def test_global_grade_ignores_a_bad_ease_and_an_idle_window() -> None:
    reviewer, graded, _flipped = _reviewer("answer")
    reviewer.answer_card_from_global_shortcut(0)
    reviewer.answer_card_from_global_shortcut(5)
    assert graded == []
    reviewer.mw.state = "deckBrowser"
    reviewer.answer_card_from_global_shortcut(3)
    assert graded == []


def test_global_flip_only_from_the_question_side() -> None:
    reviewer, _graded, flipped = _reviewer("answer")
    reviewer.flip_card_from_global_shortcut()
    assert flipped == []
    reviewer.state = "question"
    reviewer.flip_card_from_global_shortcut()
    assert flipped == [1]


def _reviewer_with_buttons(meta: dict[str, Any]) -> Any:
    reviewer, _graded, _flipped = _reviewer("answer")
    pm = ProfileManager.__new__(ProfileManager)
    pm.meta = meta
    reviewer.mw.pm = pm
    reviewer.mw.col = SimpleNamespace(
        sched=SimpleNamespace(answerButtons=lambda _card: 4)
    )
    return reviewer


def test_only_fail_and_pass_are_shown_by_default() -> None:
    reviewer = _reviewer_with_buttons({})
    assert reviewer._answerButtonList() == ((1, "Fail"), (3, "Pass"))


def test_all_four_buttons_can_be_shown() -> None:
    reviewer = _reviewer_with_buttons({"two_button_reviews": False})
    assert reviewer._answerButtonList() == (
        (1, "Again"),
        (2, "Hard"),
        (3, "Good"),
        (4, "Easy"),
    )


def test_all_four_answer_keys_work_with_two_buttons(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    reviewer = _reviewer_with_buttons({})
    reviewer.mw = MagicMock(pm=reviewer.mw.pm)
    reviewer.mw.flags.all.return_value = []
    monkeypatch.setattr(aqt, "mw", reviewer.mw)
    graded: list[int] = []
    reviewer._answerCard = graded.append
    shortcuts = dict(reviewer._shortcutKeys())
    for key in "1234":
        shortcuts[key]()
    assert graded == [1, 2, 3, 4]


def test_ankiconnect_offers_all_ratings_with_two_buttons() -> None:
    reviewer = _reviewer_with_buttons({})
    reviewer._v3 = object()
    assert Gui.reviewer_ratings(None, reviewer) == {  # type: ignore[arg-type]
        1: "again",
        2: "hard",
        3: "good",
        4: "easy",
    }


@pytest.mark.parametrize(
    "show,card_type,recall,expected",
    [
        (True, CARD_TYPE_REV, 0.434, "<span id=retrievability>43%</span>"),
        (True, CARD_TYPE_REV, 0.0, "<span id=retrievability>0%</span>"),
        (True, CARD_TYPE_NEW, None, "<span id=retrievability><i>new</i></span>"),
        # no prediction could be made
        (True, CARD_TYPE_REV, None, ""),
        (False, CARD_TYPE_REV, 0.434, ""),
        (False, CARD_TYPE_NEW, None, ""),
    ],
)
def test_retrievability_is_shown_if_enabled_and_known(
    show: bool, card_type: int, recall: float | None, expected: str
) -> None:
    anki.lang.set_lang("en_US")
    reviewer, _graded, _flipped = _reviewer("question")
    reviewer.card.type = card_type
    reviewer.mw.col = SimpleNamespace(
        get_config=lambda _key, _default: show,
        card_retrievability=lambda _card_id: recall,
    )
    assert reviewer._retrievability_html() == expected
