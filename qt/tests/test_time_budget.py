# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import os
import tempfile

import pytest

from anki.collection import Collection
from anki.decks import DeckId
from aqt.time_budget import (
    DeckBudget,
    DeckNewLimit,
    DeckOverrides,
    TimeBudgetSettings,
    capping_parent,
    format_remaining,
    load_settings,
    new_card_limits,
    remaining_for_deck,
    save_deck_limits,
    save_settings,
)


def _collection() -> Collection:
    (fd, path) = tempfile.mkstemp(suffix=".anki2")
    os.close(fd)
    os.unlink(path)
    return Collection(path)


def test_settings_round_trip_with_shared_limits() -> None:
    col = _collection()
    try:
        assert load_settings(col) == TimeBudgetSettings()
        parent = DeckId(col.decks.id("Languages"))
        save_settings(
            col, TimeBudgetSettings(decks={parent: DeckBudget(minutes=65)}, min_dr=70)
        )
        assert load_settings(col) == TimeBudgetSettings(
            decks={parent: DeckBudget(enabled=True, minutes=65)},
            max_passes_per_card=9999,
            max_total_reviews_per_card=9999,
            min_dr=70,
            max_dr=95,
        )
        assert col.get_config("rwkvTimeBudget") == {
            "decks": {str(parent): {"enabled": True, "minutes": 65}},
            "dailyPassLimit": 9999,
            "dailyReviewLimit": 9999,
            "minDr": 70,
            "maxDr": 95,
            "idealMin": 80,
            "idealMax": 90,
            "order": ["new", "firstReview", "reReview"],
            "orderWithPassed": ["new", "firstReview", "reReview", "rePassed"],
            "newThenByRecall": False,
        }
    finally:
        col.close()


def test_review_limits_saved_by_older_versions_are_reset() -> None:
    old = {"maxReviewsPerCard": 3, "maxPassesPerCard": 1, "limitNewCards": False}
    col = _collection()
    try:
        parent = DeckId(col.decks.id("Languages"))
        col.set_config(
            "rwkvTimeBudget",
            {
                "decks": {
                    str(parent): {"enabled": True, "minutes": 5, "overrides": old}
                },
                **old,
                "maxTotalReviewsPerCard": 4,
                "minDr": 70,
            },
        )
        settings = load_settings(col)
        assert settings == TimeBudgetSettings(
            decks={parent: DeckBudget(enabled=True, minutes=5)}, min_dr=70
        )
        assert not settings.decks[parent].overrides.to_json()
    finally:
        col.close()


def test_deck_overrides_round_trip() -> None:
    col = _collection()
    try:
        parent = DeckId(col.decks.id("Languages"))
        # a deck that overrides nothing does not grow an overrides key
        save_settings(col, TimeBudgetSettings(decks={parent: DeckBudget()}))
        assert "overrides" not in col.get_config("rwkvTimeBudget")["decks"][str(parent)]
        assert load_settings(col).decks[parent].overrides == DeckOverrides()

        overrides = DeckOverrides(
            min_dr=50,
            ideal_max=85,
            order=["new", "reReview", "firstReview", "rePassed"],
            weekdays=[True, False, True, True, True, False, False],
        )
        save_settings(
            col, TimeBudgetSettings(decks={parent: DeckBudget(overrides=overrides)})
        )
        # only the settings that are set are written
        assert col.get_config("rwkvTimeBudget")["decks"][str(parent)]["overrides"] == {
            "minDr": 50,
            "idealMax": 85,
            "order": ["new", "reReview", "firstReview"],
            "orderWithPassed": ["new", "reReview", "firstReview", "rePassed"],
            "weekdayMinutes": [30, 0, 30, 30, 30, 0, 0],
        }
        stored = load_settings(col).decks[parent].overrides
        assert stored == overrides
        # a partial order is filled out with the groups it leaves out
        assert DeckOverrides.from_json({"order": ["reReview"]}).order == [
            "reReview",
            "rePassed",
            "new",
            "firstReview",
        ]

        # per-deck keys of the older format are not overrides
        col.set_config(
            "rwkvTimeBudget",
            {"decks": {str(parent): {"enabled": True, "minutes": 30, "minDr": 10}}},
        )
        assert load_settings(col).decks[parent].overrides == DeckOverrides()
    finally:
        col.close()


def test_unknown_override_keys_survive_a_save() -> None:
    """A newer version of the fork is where new settings land first, so
    saving here must not drop the ones this version does not know."""
    col = _collection()
    try:
        parent = DeckId(col.decks.id("Languages"))
        col.set_config(
            "rwkvTimeBudget",
            {
                "decks": {
                    str(parent): {
                        "enabled": True,
                        "minutes": 30,
                        "overrides": {"minDr": 50, "somethingNewer": 7},
                    }
                },
                "anUnknownSharedSetting": True,
            },
        )
        loaded = load_settings(col)
        overrides = loaded.decks[parent].overrides
        assert overrides.min_dr == 50
        assert overrides.unknown == {"somethingNewer": 7}
        # the settings this version knows about are written as usual, and the
        # unknown per-deck key comes along
        save_settings(col, loaded)
        assert col.get_config("rwkvTimeBudget")["decks"][str(parent)]["overrides"] == {
            "minDr": 50,
            "somethingNewer": 7,
        }

        # an unknown key alone is still written, so the overrides object is not dropped
        only_unknown = DeckOverrides.from_json({"somethingNewer": 7})
        assert only_unknown.to_json() == {"somethingNewer": 7}
        save_settings(
            col, TimeBudgetSettings(decks={parent: DeckBudget(overrides=only_unknown)})
        )
        assert col.get_config("rwkvTimeBudget")["decks"][str(parent)]["overrides"] == {
            "somethingNewer": 7
        }
    finally:
        col.close()


def test_ideal_band_round_trip() -> None:
    col = _collection()
    try:
        parent = DeckId(col.decks.id("Languages"))
        # the defaults, which sit inside the default target band
        assert (load_settings(col).ideal_min, load_settings(col).ideal_max) == (80, 90)
        save_settings(
            col,
            TimeBudgetSettings(
                decks={parent: DeckBudget(overrides=DeckOverrides(ideal_min=75))},
                ideal_min=70,
                ideal_max=85,
            ),
        )
        stored = load_settings(col)
        assert (stored.ideal_min, stored.ideal_max) == (70, 85)
        assert stored.decks[parent].overrides.ideal_min == 75
        assert stored.decks[parent].overrides.ideal_max is None
    finally:
        col.close()


def test_remaining_time_covers_subdecks() -> None:
    col = _collection()
    try:
        parent = DeckId(col.decks.id("Languages"))
        child = DeckId(col.decks.id("Languages::Spanish"))
        other = DeckId(col.decks.id("Other"))
        save_settings(col, TimeBudgetSettings(decks={parent: DeckBudget(minutes=65)}))

        status = col.sched.time_budget_status()
        assert [(d.deck_id, d.budget_secs, d.remaining_secs) for d in status] == [
            (parent, 65 * 60, 65 * 60)
        ]
        assert remaining_for_deck(col, parent) == 65 * 60
        assert remaining_for_deck(col, child) == 65 * 60
        assert remaining_for_deck(col, other) is None

        # a disabled budget no longer applies
        save_settings(
            col, TimeBudgetSettings(decks={parent: DeckBudget(enabled=False)})
        )
        assert remaining_for_deck(col, child) is None
    finally:
        col.close()


def test_a_day_with_zero_minutes_still_has_a_budget() -> None:
    from aqt.time_budget import format_status

    col = _collection()
    try:
        deck = DeckId(col.decks.id("Skipped"))
        budget = DeckBudget(minutes=25, overrides=DeckOverrides(weekdays=[False] * 7))
        save_settings(col, TimeBudgetSettings(decks={deck: budget}))
        # listed with 0 min, rather than falling back to the due counts
        [status] = col.sched.time_budget_status()
        assert (status.deck_id, status.remaining_secs) == (deck, 0)
        assert _plain(format_status(status)) == "0 min"
        assert remaining_for_deck(col, deck) == 0
    finally:
        col.close()


def _plain(text: str) -> str:
    # strip Fluent's bidi isolation marks
    return text.replace("\u2068", "").replace("\u2069", "")


def test_format_remaining_rounds_up_and_clamps() -> None:
    assert _plain(format_remaining(65 * 60)) == "65 min"
    assert _plain(format_remaining(61)) == "2 min"
    assert _plain(format_remaining(-30)) == "0 min"


def test_done_decks_show_no_time_left() -> None:
    from anki.scheduler.base import TimeBudgetDeck
    from aqt.time_budget import format_status

    assert (
        _plain(format_status(TimeBudgetDeck(remaining_secs=6 * 60, done=True)))
        == "0 min"
    )
    assert (
        _plain(format_status(TimeBudgetDeck(remaining_secs=6 * 60, done=False)))
        == "6 min"
    )


def test_endless_mode_shows_the_lowest_recall() -> None:
    from anki.scheduler.base import TimeBudgetDeck
    from aqt.time_budget import format_status, has_status

    known = TimeBudgetDeck(endless=True, lowest_recall=0.434)
    assert (format_status(known), has_status(known)) == ("43%", True)
    unknown = TimeBudgetDeck(endless=True)
    assert (format_status(unknown), has_status(unknown)) == ("–", False)


def test_card_order_is_completed_and_kept() -> None:
    from aqt.time_budget import complete_order

    assert complete_order([]) == ["new", "firstReview", "reReview", "rePassed"]
    assert complete_order(["reReview", "bogus", "reReview"]) == [
        "reReview",
        "rePassed",
        "new",
        "firstReview",
    ]
    col = _collection()
    try:
        order = ["rePassed", "new", "firstReview", "reReview"]
        save_settings(col, TimeBudgetSettings(order=order))
        assert load_settings(col).order == order
        # an older version reads "order" alone, and may change it
        stored = col.get_config("rwkvTimeBudget")
        assert stored["order"] == ["new", "firstReview", "reReview"]
        stored["order"] = ["firstReview", "new", "reReview"]
        col.set_config("rwkvTimeBudget", stored)
        assert load_settings(col).order == [
            "firstReview",
            "new",
            "reReview",
            "rePassed",
        ]
    finally:
        col.close()


def test_done_is_only_worked_out_when_asked() -> None:
    col = _collection()
    try:
        deck = DeckId(col.decks.id("Empty"))
        save_settings(col, TimeBudgetSettings(decks={deck: DeckBudget(minutes=10)}))
        # the quick status leaves `done` alone; the full one sees no cards left
        assert not col.sched.time_budget_status()[0].done
        assert col.sched.time_budget_status(check_done=True)[0].done
    finally:
        col.close()


def test_new_card_limits_use_the_preset_until_overridden() -> None:
    col = _collection()
    try:
        child = DeckId(col.decks.id("Languages::Spanish"))

        def limits() -> dict[str, DeckNewLimit]:
            return {deck.name: deck for deck in new_card_limits(col)}

        # each parent comes directly before its subdecks
        assert list(limits()) == ["Languages", "Languages::Spanish"]
        assert limits()["Languages::Spanish"].override is None
        assert limits()["Languages::Spanish"].limit == 100

        # 0 is a limit too
        spanish = limits()["Languages::Spanish"]
        spanish.override = 0
        save_deck_limits(col, spanish)
        assert limits()["Languages::Spanish"].limit == 0
        assert limits()["Languages"].override is None

        spanish.override = None
        save_deck_limits(col, spanish)
        assert limits()["Languages::Spanish"].override is None

        deck = col.decks.get(child)
        assert deck is not None
        deck["newLimitToday"] = {"limit": 3, "today": col.sched.today}
        col.decks.update_dict(deck)
        assert limits()["Languages::Spanish"].today == 3
        # yesterday's no longer counts
        deck["newLimitToday"] = {"limit": 3, "today": col.sched.today - 1}
        col.decks.update_dict(deck)
        assert limits()["Languages::Spanish"].today is None
    finally:
        col.close()


def test_the_lowest_limit_above_a_deck_caps_it() -> None:
    decks = {
        name: DeckNewLimit(DeckId(0), name, preset=100, override=override)
        for name, override in (("A", 30), ("A::B", 10), ("A::B::C", 20), ("D", None))
    }
    assert capping_parent(decks["A::B::C"], decks) is decks["A::B"]
    assert capping_parent(decks["A::B"], decks) is None
    assert capping_parent(decks["A"], decks) is None


@pytest.fixture
def dialog(qapp, mw, monkeypatch):
    """The dialog on a collection with a parent, its subdeck and another deck."""
    from aqt import time_budget
    from aqt.qt import QWidget

    class Window(QWidget):
        def reset(self) -> None:
            pass

    window = Window()
    window.col = _collection()
    window.col.decks.id("Languages::Spanish")
    window.col.decks.id("Other")
    monkeypatch.setattr(time_budget, "restoreGeom", lambda *_args: None)
    monkeypatch.setattr(time_budget, "saveGeom", lambda *_args: None)
    dialog = time_budget.TimeBudgetDialog(
        window, time_budget.DialogData.load(window.col)
    )
    yield dialog
    dialog.close()
    window.col.close()


def _row_of(dialog, name: str) -> int:
    return [deck.name for deck in dialog.limits].index(name)


def test_subdecks_are_shown_when_their_parent_is_expanded(dialog) -> None:
    child = _row_of(dialog, "Languages::Spanish")
    assert dialog.table.isRowHidden(child)
    dialog.arrows["Languages"].click()
    assert not dialog.table.isRowHidden(child)
    dialog.arrows["Languages"].click()
    assert dialog.table.isRowHidden(child)
    # only top-level decks have a time
    assert [row.name for row in dialog.rows] == ["Languages", "Other"]


def _saved(dialog) -> dict[str, DeckNewLimit]:
    return {deck.name: deck for deck in new_card_limits(dialog.mw.col)}


def test_the_arrows_change_a_number_without_highlighting_it(dialog) -> None:
    from PyQt6.QtTest import QTest

    from aqt.qt import QStyle, QStyleOptionSpinBox, Qt

    row = _row_of(dialog, "Other")
    dialog.rows[1].method.set_by_time(True)
    minutes = dialog.rows[1].minutes
    limit = dialog.limit_cells[row].spin
    for spin in (minutes, limit):
        option = QStyleOptionSpinBox()
        spin.initStyleOption(option)
        arrow = spin.style().subControlRect(
            QStyle.ComplexControl.CC_SpinBox,
            option,
            QStyle.SubControl.SC_SpinBoxUp,
            spin,
        )
        before = spin.value()
        QTest.mouseClick(spin, Qt.MouseButton.LeftButton, pos=arrow.center())
        assert spin.value() == before + 1
        assert not spin.lineEdit().hasSelectedText()

    dialog.rows[1].method.set_by_time(False)
    retention = dialog.retentions[row].spin
    retention.stepBy(-1)
    assert not retention.lineEdit().hasSelectedText()


def test_enter_keeps_the_dialog_open_with_the_typed_number(dialog) -> None:
    from PyQt6.QtTest import QTest

    from aqt.qt import Qt

    dialog.rows[1].method.set_by_time(True)
    for key, spin in (
        (Qt.Key.Key_Return, dialog.rows[1].minutes),
        (Qt.Key.Key_Enter, dialog.limit_cells[_row_of(dialog, "Other")].spin),
        (Qt.Key.Key_Return, dialog.retentions[_row_of(dialog, "Languages")].spin),
    ):
        spin.lineEdit().selectAll()
        QTest.keyClicks(spin, "75")
        QTest.keyClick(spin, key)
        assert spin.value() == 75
        assert not spin.lineEdit().hasSelectedText()
        assert dialog.isVisible()
    assert _saved(dialog)["Other"].override is None


def test_limits_are_only_saved_with_the_dialog(dialog) -> None:
    dialog.arrows["Languages"].click()
    parent = dialog.limit_cells[_row_of(dialog, "Languages")]
    child = dialog.limit_cells[_row_of(dialog, "Languages::Spanish")]
    other = dialog.limit_cells[_row_of(dialog, "Other")]
    # no click needed first
    child.spin.stepUp()
    child.spin.setValue(150)
    assert "100" in _plain(child.note.text())
    # moving on keeps the number
    parent.spin.setValue(40)
    assert child.spin.value() == 150
    assert "40" in _plain(child.note.text())
    # changed back: the deck keeps following its preset
    other.spin.stepUp()
    other.spin.stepDown()
    assert all(deck.override is None for deck in _saved(dialog).values())

    dialog.accept()
    saved = _saved(dialog)
    assert saved["Languages"].override == 40
    assert saved["Languages::Spanish"].override == 150
    assert saved["Other"].override is None


def test_cancelling_drops_changed_limits(dialog) -> None:
    before = _saved(dialog)
    row = _row_of(dialog, "Other")
    dialog.limit_cells[row].spin.setValue(40)
    dialog.rows[1].method.set_by_time(False)
    dialog.retentions[row].spin.setValue(80)
    dialog.reject()
    assert _saved(dialog) == before


def test_a_number_can_go_back_to_the_presets(dialog) -> None:
    row = _row_of(dialog, "Other")
    for cell, own in (
        (dialog.limit_cells[row], lambda: dialog.limits[row].override),
        (dialog.retentions[row], lambda: dialog.limits[row].own_retention),
    ):
        preset = cell.spin.value()
        cell.spin.stepDown()
        assert own() == preset - 1
        cell.spin.stepUp()
        assert own() is None
    # also if the deck had a number of its own
    dialog.retentions[row].spin.setValue(80)
    dialog.limit_cells[row].spin.setValue(40)
    mw = dialog.mw
    dialog.accept()
    assert _saved(dialog)["Other"].own_retention == 80

    from aqt import time_budget

    second = time_budget.TimeBudgetDialog(mw, time_budget.DialogData.load(mw.col))
    second.retentions[row].spin.setValue(90)
    second.limit_cells[row].spin.setValue(100)
    second.accept()
    saved = _saved(dialog)["Other"]
    assert saved.own_retention is None and saved.override is None


def test_subdecks_follow_the_desired_retention_above_them(dialog) -> None:
    parent_row = _row_of(dialog, "Languages")
    child_row = _row_of(dialog, "Languages::Spanish")
    parent, child = (dialog.retentions[row] for row in (parent_row, child_row))
    dialog.rows[0].method.set_by_time(False)
    parent.spin.setValue(80)
    assert child.spin.value() == 80

    dialog.arrows["Languages"].click()
    child.spin.setValue(85)
    assert parent.spin.value() == 80
    # passing the subdeck's number does not take it along
    for _ in range(7):
        parent.spin.stepUp()
    assert (parent.spin.value(), child.spin.value()) == (87, 85)
    assert not parent.spin.isHidden() and parent.range.isHidden()

    # with its subdecks hidden, the deck shows what they cover
    dialog.arrows["Languages"].click()
    assert parent.spin.isHidden()
    assert _plain(parent.range.text()) == "85-87% DR"

    dialog.accept()
    saved = _saved(dialog)
    assert saved["Languages"].own_retention == 87
    assert saved["Languages::Spanish"].own_retention == 85
    assert saved["Other"].own_retention is None


def test_a_presets_retention_is_greyed_out(dialog) -> None:
    cell = dialog.retentions[_row_of(dialog, "Other")]
    assert "color" in cell.spin.styleSheet()
    cell.spin.stepDown()
    assert not cell.spin.styleSheet()
    cell.spin.stepUp()
    assert "color" in cell.spin.styleSheet()


def test_a_retention_followed_from_the_deck_above_is_greyed_out(dialog) -> None:
    parent, child = (
        dialog.retentions[_row_of(dialog, name)]
        for name in ("Languages", "Languages::Spanish")
    )
    dialog.arrows["Languages"].click()
    parent.spin.setValue(80)
    assert child.spin.value() == 80
    assert not parent.spin.styleSheet() and "color" in child.spin.styleSheet()
    child.spin.setValue(85)
    assert not child.spin.styleSheet()
    child.spin.setValue(80)
    assert "color" in child.spin.styleSheet()


def test_the_configuration_shows_the_time_or_the_desired_retention(dialog) -> None:
    parent = dialog.rows[0]
    child = _row_of(dialog, "Languages::Spanish")
    dialog.arrows["Languages"].click()
    retentions = dialog.retentions
    parent.method.set_by_time(False)
    assert not parent.minutes.isVisible()
    assert not retentions[0].isHidden() and not retentions[child].isHidden()
    assert retentions[0].spin.text() == "90% DR"

    # a deck that never had a time is not stored
    assert parent.deck_id not in dialog.settings_from_dialog().decks
    parent.method.set_by_time(True)
    assert dialog.settings_from_dialog().decks[parent.deck_id].enabled
    parent.minutes.setValue(5)
    assert parent.minutes.isVisible() and parent.minutes.text() == "5 mins"
    parent.minutes.setValue(1)
    assert parent.minutes.text() == "1 min"
    assert retentions[0].isHidden() and retentions[child].isHidden()


def test_a_deck_is_studied_on_the_ticked_days(dialog) -> None:
    row = dialog.rows[0]
    row.method.set_by_time(True)
    row.minutes.setValue(15)
    dialog._show_overrides(0)
    page = dialog.stack.currentWidget()
    # every day, unless changed
    assert page.overrides_from_page().weekdays is None
    page.weekdays[0].click()
    page.weekdays[6].click()
    dialog._close_overrides(0)
    # the time can still be changed in the list
    assert row.minutes.isVisible()
    row.minutes.setValue(20)
    col = dialog.mw.col
    dialog.accept()
    stored = col.get_config("rwkvTimeBudget")["decks"][str(row.deck_id)]
    assert stored["overrides"] == {"weekdayMinutes": [0, 20, 20, 20, 20, 20, 0]}


@pytest.mark.parametrize(
    ("week", "minutes", "weekdays"),
    [
        ([0, 15, 0, 15, 0, 0, 15], 15, [False, True, False, True, False, False, True]),
        ([13, 20, 20, 20, 20, 30, 30], 30, None),
        ([0] * 7, 25, [False] * 7),
        ([0], 25, [False] + [True] * 6),
        ("x", 25, None),
    ],
)
def test_times_for_each_weekday_become_days(week, minutes, weekdays) -> None:
    budget = DeckBudget.from_json(
        {"enabled": True, "minutes": 25, "overrides": {"weekdayMinutes": week}}
    )
    assert (budget.minutes, budget.overrides.weekdays) == (minutes, weekdays)


def test_the_default_card_order_is_kept_while_overridden(dialog) -> None:
    passed = dialog.order.takeItem(3)
    dialog.order.insertItem(0, passed)
    order = ["rePassed", "new", "firstReview", "reReview"]
    assert dialog.order.isEnabled()
    # both are part of the advanced settings
    assert not dialog.order.isVisible() and not dialog.new_then_by_recall.isVisible()
    dialog.advanced_toggle.click()
    assert dialog.order.isVisible() and dialog.new_then_by_recall.isVisible()

    dialog.new_then_by_recall.click()
    assert not dialog.order.isEnabled()
    dialog.accept()
    settings = load_settings(dialog.mw.col)
    assert (settings.order, settings.new_then_by_recall) == (order, True)


def test_an_invalid_range_opens_its_section(dialog, monkeypatch) -> None:
    from aqt import time_budget

    warnings: list[str] = []
    monkeypatch.setattr(
        time_budget, "showWarning", lambda text, **_kwargs: warnings.append(text)
    )
    dialog.advanced_toggle.click()
    assert dialog.max_reviews.isVisible() and not dialog.min_dr.isVisible()
    dialog.time_ranges_toggle.click()
    assert dialog.min_dr.isVisible() and dialog.ideal_max.isVisible()
    dialog.advanced_toggle.click()
    dialog.time_ranges_toggle.click()

    dialog.min_dr.setValue(97)
    dialog.accept()
    assert len(warnings) == 1
    assert dialog.min_dr.isVisible()


def test_no_limit_on_reviews_is_shown_as_infinity(dialog) -> None:
    def limits() -> tuple[int, int]:
        settings = dialog.settings_from_dialog()
        return (settings.max_passes_per_card, settings.max_total_reviews_per_card)

    assert dialog.max_reviews.text() == dialog.max_total_reviews.text() == "∞"
    assert limits() == (9999, 9999)
    dialog.max_reviews.setValue(2)
    dialog.max_total_reviews.setValue(4)
    assert limits() == (2, 4)


def test_overrides_that_are_not_shown_are_kept(dialog) -> None:
    deck_id = dialog.rows[0].deck_id
    overrides = DeckOverrides(max_passes_per_card=3, min_dr=50, unknown={"newer": 7})
    dialog.overrides[deck_id] = overrides
    dialog._show_overrides(0)
    dialog.stack.currentWidget().weekdays[0].click()
    dialog._close_overrides(0)
    assert dialog.overrides[deck_id] == DeckOverrides(
        max_passes_per_card=3,
        min_dr=50,
        weekdays=[False] + [True] * 6,
        unknown={"newer": 7},
    )


def test_a_decks_own_retention_replaces_its_presets() -> None:
    col = _collection()
    did = col.decks.id("Own")
    col.decks.id("Preset")
    deck = col.decks.get(did)
    deck["desiredRetention"] = 82
    col.decks.update_dict(deck)
    retentions = {deck.name: deck.retention for deck in new_card_limits(col)}
    assert retentions == {"Own": 82, "Preset": 90}
    col.close()


def test_rows_are_only_sized_once_the_dialog_is_shown(dialog, monkeypatch) -> None:
    """Sizing each row as it is added is slow with hundreds of decks."""
    from aqt import time_budget
    from aqt.qt import QTableWidget

    resized: list[int] = []
    monkeypatch.setattr(
        QTableWidget, "resizeRowToContents", lambda _table, row: resized.append(row)
    )
    data = time_budget.DialogData.load(dialog.mw.col)
    second = time_budget.TimeBudgetDialog(dialog.mw, data)
    try:
        assert not resized
        # a shown row still grows for the note below its limit
        row = _row_of(second, "Other")
        second.limits[row].today = 5
        second._show_limits()
        assert row in resized
    finally:
        second.close()


def test_a_subdeck_row_fits_its_note_when_expanded(dialog) -> None:
    child = _row_of(dialog, "Languages::Spanish")
    dialog.limits[child].today = 5
    dialog._show_limits()
    dialog.arrows["Languages"].click()
    cell = dialog.limit_cells[child]
    assert dialog.table.rowHeight(child) >= cell.sizeHint().height()
