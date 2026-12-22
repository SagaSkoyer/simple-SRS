# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""A monthly reminder to optimize the FSRS parameters of all presets.

The state lives in the collection config, so it syncs to the user's other devices:

- lastFsrsOptimize is written by the backend whenever all presets are optimized,
  whether from here, the deck options, or another client. It is a day number,
  counted from the creation of the collection.
- fsrsOptimizeSnoozedMonth is the month ("2026-12") the user last snoozed in.
"""

from __future__ import annotations

from datetime import datetime, timedelta
from typing import TYPE_CHECKING

import aqt
from anki.collection import Collection
from anki.decks import (
    DEFAULT_DECK_ID,
    UpdateDeckConfigs,
    UpdateDeckConfigsMode,
)
from aqt.operations.deck import on_update_deck_configs_progress, update_deck_configs
from aqt.qt import *
from aqt.utils import ask_user_dialog, tooltip, tr

if TYPE_CHECKING:
    import aqt.main

LAST_OPTIMIZE_KEY = "lastFsrsOptimize"
SNOOZED_MONTH_KEY = "fsrsOptimizeSnoozedMonth"

CHECK_INTERVAL_MS = 10 * 60 * 1000
# leave time for the main window to settle after a profile is opened
STARTUP_DELAY_MS = 2000


def current_month(col: Collection, days_ago: int = 0) -> str:
    "The month of the current study day, or of one in the past, as YYYY-MM."
    # the cutoff is the end of the study day
    today = datetime.fromtimestamp(col.sched.day_cutoff) - timedelta(days=1)
    return (today - timedelta(days=days_ago)).strftime("%Y-%m")


def optimized_this_month(col: Collection) -> bool:
    last_optimize = col.get_config(LAST_OPTIMIZE_KEY, 0)
    if not last_optimize:
        return False
    days_ago = col.sched.today - last_optimize
    return current_month(col, days_ago) == current_month(col)


def snoozed_this_month(col: Collection) -> bool:
    return col.get_config(SNOOZED_MONTH_KEY, None) == current_month(col)


def snooze_until_next_month(col: Collection) -> None:
    col.set_config(SNOOZED_MONTH_KEY, current_month(col))


def optimization_due(col: Collection) -> bool:
    return bool(
        col.get_config("fsrs", False)
        and not optimized_this_month(col)
        and not snoozed_this_month(col)
        # there is nothing to optimize without reviews
        and col.db.scalar("select exists(select 1 from revlog)")
    )


def optimize_all_request(col: Collection) -> UpdateDeckConfigs:
    """A request that optimizes all presets, leaving everything else as it is.

    The backend saves the options of a deck at the same time, so we pass it the
    current ones of the default deck, which always exists.
    """
    current = col.decks.get_deck_configs_for_update(DEFAULT_DECK_ID)
    limits = current.current_deck.limits
    # limits set for a past day would otherwise be applied to today
    if not limits.new_today_active:
        limits.ClearField("new_today")
    if not limits.review_today_active:
        limits.ClearField("review_today")
    return UpdateDeckConfigs(
        target_deck_id=DEFAULT_DECK_ID,
        # the backend adds the other presets
        configs=[
            extra.config
            for extra in current.all_config
            if extra.config.id == current.current_deck.config_id
        ],
        mode=UpdateDeckConfigsMode.UPDATE_DECK_CONFIGS_MODE_COMPUTE_ALL_PARAMS,
        card_state_customizer=current.card_state_customizer,
        limits=limits,
        new_cards_ignore_review_limit=current.new_cards_ignore_review_limit,
        apply_all_parent_limits=current.apply_all_parent_limits,
        fsrs=current.fsrs,
        fsrs_reschedule=False,
        fsrs_health_check=current.fsrs_health_check,
    )


class MonthlyOptimizeReminder:
    def __init__(self, mw: aqt.main.AnkiQt) -> None:
        self.mw = mw
        # set once the startup sync is done, so we know about other devices
        self._ready = False
        # if the user closes the window or cancels, don't nag until a restart
        self._asked_month: str | None = None
        mw.progress.timer(CHECK_INTERVAL_MS, self.maybe_ask, True, parent=mw)

    def on_profile_ready(self) -> None:
        "Call after a profile was opened, and synced if enabled."
        self._ready = True
        self.mw.progress.single_shot(STARTUP_DELAY_MS, self.maybe_ask)

    def on_profile_will_close(self) -> None:
        self._ready = False
        self._asked_month = None

    def maybe_ask(self) -> None:
        if not self._ready or not self._can_interrupt():
            return
        col = self.mw.col
        month = current_month(col)
        if self._asked_month == month or not optimization_due(col):
            return
        self._asked_month = month
        ask_user_dialog(
            tr.qt_misc_monthly_optimize_message(),
            callback=self._on_answer,
            buttons=[
                (
                    tr.qt_misc_monthly_optimize_optimize(),
                    QMessageBox.ButtonRole.AcceptRole,
                ),
                (
                    tr.qt_misc_monthly_optimize_snooze(),
                    QMessageBox.ButtonRole.RejectRole,
                ),
            ],
            default_button=0,
            parent=self.mw,
            title=tr.qt_misc_monthly_optimize_title(),
        )

    def _can_interrupt(self) -> bool:
        "False while the user is studying, or busy in another window."
        return (
            not self.mw.safeMode
            and not self.mw.restoring_backup
            and self.mw.state in ("deckBrowser", "overview")
            and self.mw.app.activeModalWidget() is None
            and self.mw.app.activeWindow() in (None, self.mw)
        )

    def _on_answer(self, button: int) -> None:
        if not self.mw.col:
            return
        if button == 0:
            self._optimize()
        else:
            snooze_until_next_month(self.mw.col)

    def _optimize(self) -> None:
        # the backend stores the date if this succeeds
        update_deck_configs(
            parent=self.mw, input=optimize_all_request(self.mw.col)
        ).success(
            lambda _: tooltip(tr.qt_misc_monthly_optimize_done(), parent=self.mw)
        ).with_backend_progress(on_update_deck_configs_progress).run_in_background()
