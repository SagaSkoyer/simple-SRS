# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import os
import tempfile
from collections.abc import Iterator
from unittest.mock import MagicMock

import pytest

import anki.lang
from anki.collection import Collection
from aqt.qt import QLabel, QWidget
from aqt.rwkv_options import (
    NO_ENDLESS_CAP,
    EndlessCaps,
    RwkvOptions,
    RwkvOptionsDialog,
    endless_caps,
    endless_mode,
    load_options,
    save_options,
    set_show_retrievability,
    show_retrievability,
)


def _collection() -> Collection:
    (fd, path) = tempfile.mkstemp(suffix=".anki2")
    os.close(fd)
    os.unlink(path)
    return Collection(path)


def test_options_round_trip() -> None:
    col = _collection()
    try:
        assert load_options(col) == RwkvOptions(all_decks=False)
        save_options(col, RwkvOptions(all_decks=True))
        assert load_options(col) == RwkvOptions(all_decks=True)
        assert col.get_config("rwkvOptions") == {"allDecks": True, "oncePerDay": False}
        save_options(col, RwkvOptions())
        assert not load_options(col).all_decks
    finally:
        col.close()


@pytest.fixture
def dialog_mw(qapp) -> Iterator[QWidget]:
    anki.lang.set_lang("en_US")
    # the dialog needs a real widget as its parent
    mw = QWidget()
    mw.col = _collection()  # type: ignore[attr-defined]
    mw.reset = MagicMock()  # type: ignore[attr-defined]
    mw.on_onboarding = MagicMock()  # type: ignore[attr-defined]
    yield mw
    mw.col.close()  # type: ignore[attr-defined]


@pytest.mark.parametrize("all_decks,shown", [(True, "RWKV"), (False, "FSRS")])
def test_dropdown_starts_on_the_current_choice(
    dialog_mw, all_decks: bool, shown: str
) -> None:
    # what is only asked in the onboarding is kept
    options = RwkvOptions(all_decks=all_decks, once_per_day=True)
    save_options(dialog_mw.col, options)
    dialog = RwkvOptionsDialog(dialog_mw)
    assert dialog.due_cards.currentText() == shown
    dialog.accept()
    assert load_options(dialog_mw.col) == options


@pytest.mark.parametrize("all_decks,other", [(True, "FSRS"), (False, "RWKV")])
def test_dropdown_choice_is_saved_only_with_ok(
    dialog_mw, all_decks: bool, other: str
) -> None:
    save_options(dialog_mw.col, RwkvOptions(all_decks=all_decks))
    dialog = RwkvOptionsDialog(dialog_mw)
    dialog.due_cards.setCurrentText(other)
    dialog.reject()
    assert load_options(dialog_mw.col).all_decks == all_decks

    dialog = RwkvOptionsDialog(dialog_mw)
    dialog.due_cards.setCurrentText(other)
    dialog.accept()
    assert load_options(dialog_mw.col).all_decks != all_decks
    dialog_mw.reset.assert_called_once()


@pytest.mark.parametrize("shown", [True, False])
def test_show_retrievability_is_saved_only_with_ok(dialog_mw, shown: bool) -> None:
    assert not show_retrievability(dialog_mw.col)
    set_show_retrievability(dialog_mw.col, shown)
    dialog = RwkvOptionsDialog(dialog_mw)
    assert dialog.show_retrievability.isChecked() == shown
    dialog.show_retrievability.click()
    dialog.reject()
    assert show_retrievability(dialog_mw.col) == shown

    dialog = RwkvOptionsDialog(dialog_mw)
    dialog.show_retrievability.click()
    dialog.accept()
    assert show_retrievability(dialog_mw.col) != shown


def test_advanced_options_are_collapsed_until_opened(dialog_mw) -> None:
    dialog = RwkvOptionsDialog(dialog_mw)
    boxes = (dialog.show_retrievability, dialog.endless_mode)
    assert not any(box.isVisible() for box in boxes)
    dialog.advanced_toggle.click()
    assert all(box.isVisible() for box in boxes)
    dialog.advanced_toggle.click()
    assert not any(box.isVisible() for box in boxes)


def test_endless_mode_can_be_switched_on_and_off(dialog_mw) -> None:
    options = RwkvOptions(all_decks=False, once_per_day=True)
    save_options(dialog_mw.col, options)
    for on in (True, False):
        dialog = RwkvOptionsDialog(dialog_mw)
        assert dialog.endless_mode.isChecked() != on
        dialog.endless_mode.click()
        dialog.accept()
        assert endless_mode(dialog_mw.col) == on
        # the settings it overrides are kept
        assert load_options(dialog_mw.col) == options


def test_endless_caps_default_to_infinity_and_are_saved(dialog_mw) -> None:
    dialog = RwkvOptionsDialog(dialog_mw)
    for field in (dialog.first_day_cap, dialog.later_days_cap):
        assert field.text() == ""
        assert field.placeholderText() == "∞"
    dialog.first_day_cap.setText("3")
    dialog.later_days_cap.setText("1")
    dialog.reject()
    assert endless_caps(dialog_mw.col) == EndlessCaps()

    dialog = RwkvOptionsDialog(dialog_mw)
    dialog.first_day_cap.setText("3")
    dialog.accept()
    assert dialog_mw.col.get_config("endlessReviewCaps") == {
        "firstDay": 3,
        "laterDays": 99999,
    }
    dialog = RwkvOptionsDialog(dialog_mw)
    assert dialog.first_day_cap.text() == "3"
    assert dialog.later_days_cap.text() == ""


def test_endless_caps_of_zero_from_older_versions_are_no_limit(dialog_mw) -> None:
    dialog_mw.col.set_config("endlessReviewCaps", {"firstDay": 0, "laterDays": 2})
    assert endless_caps(dialog_mw.col) == EndlessCaps(
        first_day=NO_ENDLESS_CAP, later_days=2
    )


@pytest.mark.parametrize("text", ["0", "00", "-1", "x"])
def test_invalid_endless_cap_is_an_error_and_saves_nothing(
    dialog_mw, monkeypatch, text
) -> None:
    warning = MagicMock()
    monkeypatch.setattr("aqt.rwkv_options.showWarning", warning)
    dialog = RwkvOptionsDialog(dialog_mw)
    dialog.endless_mode.click()
    dialog.later_days_cap.setText(text)
    dialog.accept()
    warning.assert_called_once()
    assert dialog.isVisible() and dialog.later_days_cap.isVisible()
    assert not endless_mode(dialog_mw.col)
    assert endless_caps(dialog_mw.col) == EndlessCaps()

    dialog.later_days_cap.setText("")
    dialog.accept()
    assert endless_mode(dialog_mw.col)


def test_endless_caps_are_faded_unless_the_mode_is_on(dialog_mw) -> None:
    dialog = RwkvOptionsDialog(dialog_mw)

    def opacities() -> list[float]:
        return [row.graphicsEffect().opacity() for row in dialog.cap_rows]

    assert opacities() == [0.5, 0.5]
    dialog.endless_mode.click()
    assert opacities() == [1.0, 1.0]
    dialog.endless_mode.click()
    assert opacities() == [0.5, 0.5]


def test_redo_link_opens_the_onboarding(dialog_mw) -> None:
    dialog = RwkvOptionsDialog(dialog_mw)
    link = next(
        label for label in dialog.findChildren(QLabel) if "href" in label.text()
    )
    link.linkActivated.emit("onboarding")
    assert not dialog.isVisible()
    dialog_mw.on_onboarding.assert_called_once()
