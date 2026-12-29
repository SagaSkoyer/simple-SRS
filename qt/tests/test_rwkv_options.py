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
    RwkvOptions,
    RwkvOptionsDialog,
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


def test_redo_link_opens_the_onboarding(dialog_mw) -> None:
    dialog = RwkvOptionsDialog(dialog_mw)
    link = next(
        label for label in dialog.findChildren(QLabel) if "href" in label.text()
    )
    link.linkActivated.emit("onboarding")
    assert not dialog.isVisible()
    dialog_mw.on_onboarding.assert_called_once()
