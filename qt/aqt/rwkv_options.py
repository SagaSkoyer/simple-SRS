# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""The Simple SRS Options dialog, and the RWKV settings in it that apply
outside of time budgets.

With "Due cards" set to RWKV, the cards due in a deck that no time budget
covers are those with a predicted recall below the deck's desired retention,
within its usual daily limits. With FSRS, they are due by date. The scheduling
itself is in rslib/src/scheduler/rwkv_options.rs; this module only holds the
settings dialog.
"""

from __future__ import annotations

from dataclasses import dataclass, replace
from typing import TYPE_CHECKING, Any

import aqt
from anki.collection import Collection
from aqt.qt import *
from aqt.utils import disable_help_button, tr

if TYPE_CHECKING:
    import aqt.main

CONFIG_KEY = "rwkvOptions"
# the cards picked today, if they are only picked once per day
PULLED_TODAY_KEY = "rwkvPulledToday"
# whether the reviewer shows each card's predicted recall; kept apart from
# RwkvOptions, as it doesn't affect scheduling and the onboarding replaces those
SHOW_RETRIEVABILITY_KEY = "showRetrievability"
# a switch that overrides how every deck is studied while it is on; see
# rslib/src/scheduler/time_budget
ENDLESS_MODE_KEY = "endlessMode"
ENDLESS_CAPS_KEY = "endlessReviewCaps"
MAX_ENDLESS_CAP = 99


@dataclass
class RwkvOptions:
    """Keep the format in step with RwkvOptions in rslib."""

    # pick every deck's due cards by predicted recall, not only budget decks
    all_decks: bool = False
    # pick them once, at the day's first session, instead of as cards are
    # answered; asked in the onboarding
    once_per_day: bool = False

    @classmethod
    def from_json(cls, data: dict[str, Any]) -> RwkvOptions:
        default = cls()
        return cls(
            all_decks=bool(data.get("allDecks", default.all_decks)),
            once_per_day=bool(data.get("oncePerDay", default.once_per_day)),
        )

    def to_json(self) -> dict[str, Any]:
        return {"allDecks": self.all_decks, "oncePerDay": self.once_per_day}


def load_options(col: Collection) -> RwkvOptions:
    return RwkvOptions.from_json(col.get_config(CONFIG_KEY, {}) or {})


def save_options(col: Collection, options: RwkvOptions) -> None:
    col.set_config(CONFIG_KEY, options.to_json())


def show_retrievability(col: Collection) -> bool:
    return bool(col.get_config(SHOW_RETRIEVABILITY_KEY, False))


def set_show_retrievability(col: Collection, show: bool) -> None:
    col.set_config(SHOW_RETRIEVABILITY_KEY, show)


def endless_mode(col: Collection) -> bool:
    return bool(col.get_config(ENDLESS_MODE_KEY, False))


def set_endless_mode(col: Collection, on: bool) -> None:
    col.set_config(ENDLESS_MODE_KEY, on)


@dataclass
class EndlessCaps:
    """How many times a card may be answered per day in the endless mode; 0 is
    no limit. Keep the format in step with EndlessCaps in rslib."""

    # the day the card was introduced
    first_day: int = 0
    # every day after that
    later_days: int = 0


def endless_caps(col: Collection) -> EndlessCaps:
    data = col.get_config(ENDLESS_CAPS_KEY, {}) or {}
    return EndlessCaps(
        first_day=int(data.get("firstDay", 0)),
        later_days=int(data.get("laterDays", 0)),
    )


def set_endless_caps(col: Collection, caps: EndlessCaps) -> None:
    col.set_config(
        ENDLESS_CAPS_KEY, {"firstDay": caps.first_day, "laterDays": caps.later_days}
    )


def format_recall(recall: float) -> str:
    return f"{recall * 100:.0f}%"


class RwkvOptionsDialog(QDialog):
    DISABLED_OPACITY = 0.5

    def __init__(self, mw: aqt.main.AnkiQt) -> None:
        super().__init__(mw)
        self.mw = mw
        self.setWindowTitle(tr.qt_misc_rwkv_options_title())
        disable_help_button(self)
        self.setWindowModality(Qt.WindowModality.ApplicationModal)

        col = mw.col
        assert col is not None
        self.options = load_options(col)

        layout = QVBoxLayout(self)
        # the data of each entry is the value of RwkvOptions.all_decks
        self.due_cards = QComboBox(self)
        self.due_cards.addItem(tr.qt_misc_rwkv_due_cards_rwkv(), True)
        self.due_cards.addItem(tr.qt_misc_rwkv_due_cards_fsrs(), False)
        self.due_cards.setCurrentIndex(self.due_cards.findData(self.options.all_decks))
        due_cards_label = QLabel(tr.qt_misc_rwkv_due_cards(), self)
        due_cards_label.setBuddy(self.due_cards)
        row = QHBoxLayout()
        row.addWidget(due_cards_label)
        row.addWidget(self.due_cards)
        row.addStretch()
        layout.addLayout(row)

        redo_onboarding = QLabel(
            f'<a href="onboarding">{tr.qt_misc_onboarding_redo()}</a>', self
        )
        # reachable with the keyboard as well
        redo_onboarding.setTextInteractionFlags(
            Qt.TextInteractionFlag.LinksAccessibleByMouse
            | Qt.TextInteractionFlag.LinksAccessibleByKeyboard
        )
        qconnect(redo_onboarding.linkActivated, self.on_redo_onboarding)
        layout.addWidget(redo_onboarding, alignment=Qt.AlignmentFlag.AlignLeft)

        self.advanced_toggle = QToolButton(self)
        self.advanced_toggle.setText(tr.qt_misc_rwkv_advanced_options())
        self.advanced_toggle.setCheckable(True)
        self.advanced_toggle.setToolButtonStyle(
            Qt.ToolButtonStyle.ToolButtonTextBesideIcon
        )
        self.advanced_toggle.setAutoRaise(True)
        qconnect(self.advanced_toggle.toggled, self._set_advanced_visible)
        layout.addWidget(self.advanced_toggle)

        self.advanced = QWidget(self)
        advanced_layout = QVBoxLayout(self.advanced)
        advanced_layout.setContentsMargins(20, 0, 0, 0)
        self.show_retrievability = QCheckBox(
            tr.qt_misc_rwkv_show_retrievability(), self.advanced
        )
        self.show_retrievability.setChecked(show_retrievability(col))
        advanced_layout.addWidget(self.show_retrievability)
        self.endless_mode = QCheckBox(tr.qt_misc_rwkv_endless_mode(), self.advanced)
        self.endless_mode.setChecked(endless_mode(col))
        advanced_layout.addWidget(self.endless_mode)
        caps = endless_caps(col)
        self.cap_rows: list[QWidget] = []
        self.first_day_cap = self._add_cap_row(
            advanced_layout, tr.qt_misc_rwkv_endless_cap_first_day(), caps.first_day
        )
        self.later_days_cap = self._add_cap_row(
            advanced_layout, tr.qt_misc_rwkv_endless_cap_later_days(), caps.later_days
        )
        qconnect(self.endless_mode.toggled, self._update_cap_rows)
        self._update_cap_rows(self.endless_mode.isChecked())
        layout.addWidget(self.advanced)
        self._set_advanced_visible(False)

        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel
        )
        qconnect(buttons.accepted, self.accept)
        qconnect(buttons.rejected, self.reject)
        layout.addWidget(buttons)

        self.setMinimumWidth(420)
        self.show()

    def _add_cap_row(self, layout: QVBoxLayout, suffix: str, cap: int) -> QSpinBox:
        prefix = tr.qt_misc_rwkv_endless_cap()
        spin = QSpinBox(self.advanced)
        spin.setRange(0, MAX_ENDLESS_CAP)
        # shown for 0
        spin.setSpecialValueText("∞")
        spin.setValue(cap)
        spin.setAccessibleName(f"{prefix} … {suffix}")
        row = QWidget(self.advanced)
        row_layout = QHBoxLayout(row)
        row_layout.setContentsMargins(20, 0, 0, 0)
        row_layout.addWidget(QLabel(prefix, row))
        row_layout.addWidget(spin)
        row_layout.addWidget(QLabel(suffix, row))
        row_layout.addStretch()
        layout.addWidget(row)
        self.cap_rows.append(row)
        return spin

    def _update_cap_rows(self, endless: bool) -> None:
        """The caps are faded while they don't apply, but can still be set."""
        for row in self.cap_rows:
            effect = QGraphicsOpacityEffect(row)
            effect.setOpacity(1.0 if endless else self.DISABLED_OPACITY)
            row.setGraphicsEffect(effect)

    def _set_advanced_visible(self, visible: bool) -> None:
        self.advanced.setVisible(visible)
        self.advanced_toggle.setArrowType(
            Qt.ArrowType.DownArrow if visible else Qt.ArrowType.RightArrow
        )
        self.adjustSize()

    def options_from_dialog(self) -> RwkvOptions:
        return replace(self.options, all_decks=self.due_cards.currentData())

    def on_redo_onboarding(self, _link: str) -> None:
        # closed first, as the answers replace the settings shown here
        self.reject()
        self.mw.on_onboarding()

    def accept(self) -> None:
        assert self.mw.col is not None
        save_options(self.mw.col, self.options_from_dialog())
        set_show_retrievability(self.mw.col, self.show_retrievability.isChecked())
        set_endless_mode(self.mw.col, self.endless_mode.isChecked())
        set_endless_caps(
            self.mw.col,
            EndlessCaps(
                first_day=self.first_day_cap.value(),
                later_days=self.later_days_cap.value(),
            ),
        )
        super().accept()
        self.mw.reset()


def open_rwkv_options_dialog(mw: aqt.main.AnkiQt) -> RwkvOptionsDialog:
    return RwkvOptionsDialog(mw)
