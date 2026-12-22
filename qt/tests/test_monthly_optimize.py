# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

from __future__ import annotations

import os
import tempfile
from collections.abc import Iterator
from datetime import datetime, timedelta
from types import SimpleNamespace
from typing import Any
from unittest.mock import MagicMock

import pytest

import aqt.monthly_optimize
from anki.collection import Collection
from anki.decks import DeckId
from aqt.monthly_optimize import (
    LAST_OPTIMIZE_KEY,
    SNOOZED_MONTH_KEY,
    MonthlyOptimizeReminder,
    current_month,
    optimization_due,
    optimize_all_request,
    optimized_this_month,
    snooze_until_next_month,
    snoozed_this_month,
)

DAY_MS = 86_400_000
CARDS = 60


@pytest.fixture
def col() -> Iterator[Collection]:
    (fd, path) = tempfile.mkstemp(suffix=".anki2")
    os.close(fd)
    os.unlink(path)
    col = Collection(path)
    # an established collection, so that day numbers reach into past months
    col.db.execute("update col set crt = crt - 400 * 86400")
    col.close()
    col = Collection(path)
    col.set_config("fsrs", True)
    yield col
    col.close()


def _add_reviewed_cards(col: Collection, deck_id: DeckId) -> None:
    notetype = col.models.current()
    now = col.sched.day_cutoff * 1000 - DAY_MS // 2
    for idx in range(CARDS):
        note = col.new_note(notetype)
        note.fields[0] = str(idx)
        col.add_note(note, deck_id)
        cid = note.card_ids()[0]
        ago = 200
        for step, gap in enumerate((0, 1, 3, 8, 20, 50)):
            ago -= gap
            ease = 1 if step and (idx + step) % 4 == 0 else 3
            col.db.execute(
                "insert or ignore into revlog values (?,?,-1,?,?,?,2500,5000,?)",
                now - ago * DAY_MS + deck_id % 1000 * 1000 + idx,
                cid,
                ease,
                gap or 1,
                gap or 1,
                1 if step else 0,
            )
        col.db.execute(
            "update cards set type=2, queue=2, ivl=50, due=?, factor=2500, reps=6 where id=?",
            col.sched.today + idx - 20,
            cid,
        )


def test_optimized_this_month(col: Collection) -> None:
    assert not optimized_this_month(col)
    study_day = datetime.fromtimestamp(col.sched.day_cutoff) - timedelta(days=1)
    first_of_month = col.sched.today - (study_day.day - 1)
    col.set_config(LAST_OPTIMIZE_KEY, col.sched.today)
    assert optimized_this_month(col)
    col.set_config(LAST_OPTIMIZE_KEY, first_of_month)
    assert optimized_this_month(col)
    col.set_config(LAST_OPTIMIZE_KEY, first_of_month - 1)
    assert not optimized_this_month(col)
    # the same month of last year doesn't count
    col.set_config(LAST_OPTIMIZE_KEY, col.sched.today - 365)
    assert not optimized_this_month(col)


def test_due_conditions(col: Collection) -> None:
    # no reviews
    assert not optimization_due(col)
    _add_reviewed_cards(col, DeckId(1))
    assert optimization_due(col)
    col.set_config("fsrs", False)
    assert not optimization_due(col)
    col.set_config("fsrs", True)

    snooze_until_next_month(col)
    assert snoozed_this_month(col)
    assert not optimization_due(col)
    # a snooze of last month has run out
    col.set_config(SNOOZED_MONTH_KEY, current_month(col, days_ago=31))
    assert optimization_due(col)


def test_optimizes_all_presets_without_rescheduling(col: Collection) -> None:
    other = DeckId(col.decks.id("Other"))
    preset = col.decks.add_config("Second")
    deck = col.decks.get(other)
    deck["conf"] = preset["id"]
    col.decks.save(deck)
    # limits of the default deck must survive
    default = col.decks.get(DeckId(1))
    default["newLimit"] = 7
    default["reviewLimitToday"] = {"limit": 9, "today": col.sched.today - 1}
    col.decks.save(default)
    for did in (DeckId(1), other):
        _add_reviewed_cards(col, did)

    def schedule() -> list[Any]:
        return col.db.all(
            "select id, did, type, queue, due, ivl from cards order by id"
        )

    before = schedule()
    configs_before = {c["id"]: c for c in col.decks.all_config()}
    default_before = col.decks.get(DeckId(1))

    request = optimize_all_request(col)
    assert not request.fsrs_reschedule
    col.decks.update_deck_configs(request)

    assert schedule() == before
    # nothing but the parameters changed
    configs = col.decks.all_config()
    assert len(configs) == 2
    for config in configs:
        old = configs_before[config["id"]]
        assert config["fsrsParams6"]
        changed = {k for k in config if config[k] != old.get(k)}
        assert changed <= {"fsrsParams6", "mod", "usn"}
    default_after = col.decks.get(DeckId(1))
    for key in ("conf", "newLimit", "reviewLimit", "reviewLimitToday"):
        assert default_after.get(key) == default_before.get(key)
    # and the backend has recorded the date
    assert col.get_config(LAST_OPTIMIZE_KEY) == col.sched.today
    assert optimized_this_month(col)
    assert not optimization_due(col)


def test_asks_once_and_only_when_idle(
    col: Collection, monkeypatch: pytest.MonkeyPatch
) -> None:
    _add_reviewed_cards(col, DeckId(1))
    asked: list[Any] = []
    # the translations are not loaded outside of the app
    monkeypatch.setattr(aqt.monthly_optimize, "tr", MagicMock())
    monkeypatch.setattr(
        aqt.monthly_optimize,
        "ask_user_dialog",
        lambda text, callback, **kwargs: asked.append(callback),
    )
    mw: Any = SimpleNamespace(
        col=col,
        state="review",
        safeMode=False,
        restoring_backup=False,
        app=SimpleNamespace(activeModalWidget=lambda: None, activeWindow=lambda: None),
        progress=SimpleNamespace(
            timer=lambda *args, **kwargs: None, single_shot=lambda *args: None
        ),
    )
    reminder = MonthlyOptimizeReminder(mw)
    mw.state = "deckBrowser"
    # still syncing
    reminder.maybe_ask()
    assert not asked
    reminder.on_profile_ready()
    mw.state = "review"
    reminder.maybe_ask()
    assert not asked
    mw.state = "deckBrowser"
    reminder.maybe_ask()
    reminder.maybe_ask()
    assert len(asked) == 1

    # snoozing carries over to the next time the profile is opened
    asked[0](1)
    reminder.on_profile_will_close()
    reminder.on_profile_ready()
    reminder.maybe_ask()
    assert len(asked) == 1
