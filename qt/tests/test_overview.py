# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

from __future__ import annotations

from types import SimpleNamespace
from typing import Any

from anki.collection import OpChanges
from aqt.overview import Overview


def _overview() -> tuple[Any, list[int]]:
    overview: Any = Overview.__new__(Overview)
    overview.mw = SimpleNamespace(reviewer=object())
    overview._refresh_needed = False
    refreshed: list[int] = []
    overview.refresh = lambda: refreshed.append(1)
    return overview, refreshed


def test_answer_that_ends_the_session_does_not_refresh_again() -> None:
    # show() already refreshes; a second refresh would reload the congrats
    # page while it is fetching its info
    overview, refreshed = _overview()
    changes = OpChanges(study_queues=True)
    assert not overview.op_executed(changes, overview.mw.reviewer, focused=True)
    assert refreshed == []


def test_other_changes_still_refresh() -> None:
    overview, refreshed = _overview()
    changes = OpChanges(study_queues=True)
    assert overview.op_executed(changes, None, focused=True)
    assert refreshed == [1]
