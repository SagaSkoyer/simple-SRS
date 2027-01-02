# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""Time budgets, using RWKV-Instant or FSRS.

A deck with a time budget (and its subdecks) is studied by predicted recall
instead of due date; see rslib/src/scheduler/time_budget. This module holds
the settings dialog and the helpers used to show the remaining time.
"""

from __future__ import annotations

import math
from collections.abc import Callable, Sequence
from dataclasses import dataclass, field, replace
from typing import TYPE_CHECKING, Any, ClassVar

import aqt
from anki.cards import Card
from anki.collection import Collection, OpChanges
from anki.decks import DeckId
from anki.scheduler.base import TimeBudgetDeck
from aqt import colors, gui_hooks
from aqt.operations import QueryOp
from aqt.qt import *
from aqt.rwkv_options import format_recall
from aqt.theme import theme_manager
from aqt.utils import disable_help_button, restoreGeom, saveGeom, showWarning, tr

if TYPE_CHECKING:
    import aqt.main

CONFIG_KEY = "rwkvTimeBudget"
# What was chosen in the onboarding, kept apart from the settings above so
# that a version that does not know it leaves it alone; see StudySetup in rslib.
STUDY_SETUP_KEY = "studySetup"

DEFAULT_MINUTES = 30
MAX_MINUTES = 24 * 60
# stored for no limit on the passes or the total reviews of a card, which is
# shown as ∞
NO_REVIEW_CAP = 9999
DEFAULT_MIN_DR = 60
DEFAULT_MAX_DR = 95
DEFAULT_IDEAL_MIN = 80
DEFAULT_IDEAL_MAX = 90

# Groups of cards a session draws from; see CardGroup in
# rslib/src/scheduler/time_budget.
FIRST_REVIEW = "firstReview"
NEW_CARDS = "new"
RE_REVIEW = "reReview"
DEFAULT_ORDER = (FIRST_REVIEW, NEW_CARDS, RE_REVIEW)


def complete_order(order: Sequence[str]) -> list[str]:
    """Each known group once: `order` first, then the rest in default order."""
    out: list[str] = []
    for group in [*order, *DEFAULT_ORDER]:
        if group in DEFAULT_ORDER and group not in out:
            out.append(group)
    return out


def group_label(group: str) -> str:
    return {
        FIRST_REVIEW: tr.qt_misc_time_budget_first_review,
        NEW_CARDS: tr.qt_misc_time_budget_new_cards,
        RE_REVIEW: tr.qt_misc_time_budget_re_review,
    }[group]()


WEEKDAYS = 7


@dataclass
class DeckOverrides:
    """What one deck uses in place of the shared settings.

    An unset (None) field follows the shared setting. Keep the format in
    step with DeckOverrides in rslib.
    """

    # settings of older versions, which are dropped: limits on reviews start
    # from the default again
    OBSOLETE_KEYS: ClassVar[frozenset[str]] = frozenset(
        {"maxReviewsPerCard", "maxPassesPerCard", "limitNewCards"}
    )

    # the keys this version reads; anything else is kept in `unknown`
    KNOWN_KEYS: ClassVar[frozenset[str]] = frozenset(
        {
            "dailyPassLimit",
            "minDr",
            "maxDr",
            "idealMin",
            "idealMax",
            "order",
            "weekdayMinutes",
        }
    )

    max_passes_per_card: int | None = None
    min_dr: int | None = None
    max_dr: int | None = None
    ideal_min: int | None = None
    ideal_max: int | None = None
    # which group of cards this deck shows first
    order: list[str] | None = None
    # study time for each day of the week, Monday first, in place of the
    # deck's single daily time
    weekday_minutes: list[int] | None = None
    # keys a newer version of the fork wrote that this one does not know,
    # kept verbatim so saving here does not drop them
    unknown: dict[str, Any] = field(default_factory=dict)

    def any_set(self) -> bool:
        """Whether the deck replaces any of the shared settings this
        version knows about; drives the cog."""
        return any(
            value is not None
            for value in (
                self.max_passes_per_card,
                self.min_dr,
                self.max_dr,
                self.ideal_min,
                self.ideal_max,
                self.order,
                self.weekday_minutes,
            )
        )

    @classmethod
    def from_json(cls, data: dict[str, Any]) -> DeckOverrides:
        def number(key: str) -> int | None:
            try:
                return None if data.get(key) is None else int(data[key])
            except (TypeError, ValueError):
                return None

        minutes = data.get("weekdayMinutes")
        weekday_minutes = None
        if isinstance(minutes, list):
            try:
                weekday_minutes = [int(value) for value in minutes[:WEEKDAYS]]
            except (TypeError, ValueError):
                weekday_minutes = None
        order = data.get("order")
        return cls(
            max_passes_per_card=number("dailyPassLimit"),
            min_dr=number("minDr"),
            max_dr=number("maxDr"),
            ideal_min=number("idealMin"),
            ideal_max=number("idealMax"),
            order=complete_order(order) if isinstance(order, list) else None,
            weekday_minutes=weekday_minutes,
            unknown={
                key: value
                for key, value in data.items()
                if key not in cls.KNOWN_KEYS | cls.OBSOLETE_KEYS
            },
        )

    def to_json(self) -> dict[str, Any]:
        """Only the settings that are set, so an unset one keeps following
        the shared setting even in an older version. Empty when the deck
        follows every shared setting and kept no unknown keys."""
        out: dict[str, Any] = dict(self.unknown)
        for key, value in (
            ("dailyPassLimit", self.max_passes_per_card),
            ("minDr", self.min_dr),
            ("maxDr", self.max_dr),
            ("idealMin", self.ideal_min),
            ("idealMax", self.ideal_max),
            ("order", self.order),
            ("weekdayMinutes", self.weekday_minutes),
        ):
            if value is not None:
                out[key] = value
        return out

    def minutes_range(self) -> tuple[int, int] | None:
        """The least and most time any day of the week is given."""
        if not self.weekday_minutes:
            return None
        return (min(self.weekday_minutes), max(self.weekday_minutes))


@dataclass
class DeckBudget:
    enabled: bool = True
    minutes: int = DEFAULT_MINUTES
    overrides: DeckOverrides = field(default_factory=DeckOverrides)


@dataclass
class TimeBudgetSettings:
    """The time per deck, and the limits shared by all enabled decks."""

    decks: dict[DeckId, DeckBudget] = field(default_factory=dict)
    # a card passed this often today is not shown again today
    max_passes_per_card: int = NO_REVIEW_CAP
    # as is one answered this often today, whether passed or failed
    max_total_reviews_per_card: int = NO_REVIEW_CAP
    min_dr: int = DEFAULT_MIN_DR
    max_dr: int = DEFAULT_MAX_DR
    # the band inside [min_dr, max_dr] that retention is meant to sit in,
    # shaded on the Retention Over Time graph
    ideal_min: int = DEFAULT_IDEAL_MIN
    ideal_max: int = DEFAULT_IDEAL_MAX
    order: list[str] = field(default_factory=lambda: list(DEFAULT_ORDER))

    @classmethod
    def from_json(cls, data: dict[str, Any]) -> TimeBudgetSettings:
        default = cls()
        decks: dict[DeckId, DeckBudget] = {}
        for deck_id, deck in (data.get("decks") or {}).items():
            try:
                decks[DeckId(int(deck_id))] = DeckBudget(
                    enabled=bool(deck.get("enabled", True)),
                    minutes=int(deck.get("minutes", DEFAULT_MINUTES)),
                    overrides=DeckOverrides.from_json(deck.get("overrides") or {}),
                )
            except (AttributeError, TypeError, ValueError):
                continue
        return cls(
            decks=decks,
            max_passes_per_card=int(
                data.get("dailyPassLimit", default.max_passes_per_card)
            ),
            max_total_reviews_per_card=int(
                data.get("dailyReviewLimit", default.max_total_reviews_per_card)
            ),
            min_dr=int(data.get("minDr", default.min_dr)),
            max_dr=int(data.get("maxDr", default.max_dr)),
            ideal_min=int(data.get("idealMin", default.ideal_min)),
            ideal_max=int(data.get("idealMax", default.ideal_max)),
            order=complete_order(data.get("order") or []),
        )

    def to_json(self) -> dict[str, Any]:
        def deck_json(deck: DeckBudget) -> dict[str, Any]:
            out: dict[str, Any] = {"enabled": deck.enabled, "minutes": deck.minutes}
            # left out entirely when the deck follows every shared setting
            if overrides := deck.overrides.to_json():
                out["overrides"] = overrides
            return out

        return {
            "decks": {str(did): deck_json(deck) for did, deck in self.decks.items()},
            "dailyPassLimit": self.max_passes_per_card,
            "dailyReviewLimit": self.max_total_reviews_per_card,
            "minDr": self.min_dr,
            "maxDr": self.max_dr,
            "idealMin": self.ideal_min,
            "idealMax": self.ideal_max,
            "order": self.order,
        }


def load_settings(col: Collection) -> TimeBudgetSettings:
    return TimeBudgetSettings.from_json(col.get_config(CONFIG_KEY, {}) or {})


def save_settings(col: Collection, settings: TimeBudgetSettings) -> None:
    col.set_config(CONFIG_KEY, settings.to_json())


@dataclass
class StudySetup:
    """What was chosen in the onboarding; see aqt.onboarding."""

    # None until answered
    used_anki: bool | None = None
    # time of each top-level deck without a budget of its own; None gives
    # such decks no budget
    default_minutes: int | None = None

    @classmethod
    def from_json(cls, data: dict[str, Any]) -> StudySetup:
        return cls(
            used_anki=data.get("usedAnki"),
            default_minutes=data.get("defaultMinutes"),
        )

    def to_json(self) -> dict[str, Any]:
        return {
            "usedAnki": self.used_anki,
            "defaultMinutes": self.default_minutes,
        }


def load_setup(col: Collection) -> StudySetup:
    return StudySetup.from_json(col.get_config(STUDY_SETUP_KEY, {}) or {})


def save_setup(col: Collection, setup: StudySetup) -> None:
    col.set_config(STUDY_SETUP_KEY, setup.to_json())


def top_level_decks(col: Collection) -> list[tuple[DeckId, str]]:
    return [
        (DeckId(deck.id), deck.name)
        for deck in col.decks.all_names_and_ids(
            skip_empty_default=True, include_filtered=False
        )
        if "::" not in deck.name
    ]


MAX_NEW_PER_DAY = 9999
# desired retention in percent, as in the deck options
MIN_RETENTION = 70
MAX_RETENTION = 99


@dataclass
class DeckNewLimit:
    """The most new cards a deck may introduce per day, and its desired
    retention."""

    deck_id: DeckId
    name: str
    # the limit of the deck's preset
    preset: int
    # the deck's own limit, used in place of the preset's
    override: int | None = None
    # a limit for today alone, used in place of both
    today: int | None = None
    # the desired retention of the deck's preset in percent
    preset_retention: int = 90
    # the deck's own desired retention, used in place of the preset's
    own_retention: int | None = None

    @property
    def limit(self) -> int:
        """The regular limit: the deck's own, or its preset's."""
        return self.preset if self.override is None else self.override

    @property
    def retention(self) -> int:
        """The desired retention: the deck's own, or its preset's."""
        if self.own_retention is None:
            return self.preset_retention
        return self.own_retention

    @property
    def basename(self) -> str:
        return self.name.rsplit("::", 1)[-1]

    @property
    def parent_names(self) -> list[str]:
        """The names of the decks above this one, outermost first."""
        parts = self.name.split("::")
        return ["::".join(parts[:end]) for end in range(1, len(parts))]


def new_card_limits(col: Collection) -> list[DeckNewLimit]:
    """The new card limit and desired retention of every normal deck, each
    parent directly before its subdecks."""
    presets = {int(preset["id"]): preset for preset in col.decks.all_config()}
    decks = {int(deck["id"]): deck for deck in col.decks.all()}
    day = col.sched.today
    limits = []
    for entry in col.decks.all_names_and_ids(
        skip_empty_default=True, include_filtered=False
    ):
        deck = decks[entry.id]
        # a deck whose preset is missing uses the default one
        preset = presets.get(int(deck["conf"]), presets[1])
        today = deck.get("newLimitToday")
        limits.append(
            DeckNewLimit(
                deck_id=DeckId(entry.id),
                name=entry.name,
                preset=int(preset["new"]["perDay"]),
                override=deck.get("newLimit"),
                today=today["limit"] if today and today["today"] == day else None,
                preset_retention=round(preset["desiredRetention"] * 100),
                own_retention=deck.get("desiredRetention"),
            )
        )
    return limits


def capping_parent(
    deck: DeckNewLimit, by_name: dict[str, DeckNewLimit]
) -> DeckNewLimit | None:
    """The deck above this one that holds it below its own limit, if any."""
    parents = [by_name[name] for name in deck.parent_names if name in by_name]
    lowest = min(parents, key=lambda parent: parent.limit, default=None)
    return lowest if lowest is not None and lowest.limit < deck.limit else None


def save_deck_limits(col: Collection, limits: DeckNewLimit) -> OpChanges:
    """Store the deck's own new card limit and desired retention, where None
    uses its preset's. The preset may be used by other decks, so it is left
    alone."""
    deck = col.decks.get(limits.deck_id, default=False)
    assert deck is not None
    deck["newLimit"] = limits.override
    deck["desiredRetention"] = limits.own_retention
    return col.decks.update_dict(deck)


def remaining_secs_by_deck(status: Sequence[TimeBudgetDeck]) -> dict[DeckId, int]:
    return {DeckId(deck.deck_id): deck.remaining_secs for deck in status}


def status_by_deck(status: Sequence[TimeBudgetDeck]) -> dict[DeckId, TimeBudgetDeck]:
    return {DeckId(deck.deck_id): deck for deck in status}


def has_status(deck: TimeBudgetDeck) -> bool:
    """Whether anything is left to study, as far as is known."""
    if deck.endless:
        return deck.HasField("lowest_recall")
    return not deck.done and deck.remaining_secs > 0


def format_status(deck: TimeBudgetDeck) -> str:
    """The time left, or 0 min once nothing is left to study today. In the
    endless mode, the lowest predicted recall, or a dash if it is not known (yet)
    or no card can be reviewed."""
    if deck.endless:
        return format_recall(deck.lowest_recall) if has_status(deck) else "–"
    return format_remaining(0 if deck.done else deck.remaining_secs)


def format_remaining(remaining_secs: int) -> str:
    minutes = max(0, math.ceil(remaining_secs / 60))
    return tr.qt_misc_time_budget_minutes_left(minutes=str(minutes))


def remaining_for_deck(col: Collection, deck_id: DeckId) -> int | None:
    """Remaining seconds of the budget covering deck_id, if any."""
    remaining = remaining_secs_by_deck(col.sched.time_budget_status())
    if not remaining:
        return None
    deck = col.decks.get(deck_id, default=False)
    if not deck or deck["dyn"]:
        return None
    for did in [
        deck_id,
        *(parent["id"] for parent in reversed(col.decks.parents(deck_id))),
    ]:
        if did in remaining:
            return remaining[did]
    return None


class LimitSpinBox(QSpinBox):
    """A number field in the deck table."""

    clicked = pyqtSignal()

    def focusInEvent(self, event: QFocusEvent | None) -> None:
        super().focusInEvent(event)
        # not when the dialog or the Tab key moves the focus here
        if event is not None and event.reason() == Qt.FocusReason.MouseFocusReason:
            self.clicked.emit()

    def wheelEvent(self, event: QWheelEvent | None) -> None:
        # scrolling the table must not change the limits that pass by
        if self.hasFocus():
            super().wheelEvent(event)
        elif event is not None:
            event.ignore()


class ReviewCapSpinBox(QSpinBox):
    """A limit on a card's reviews per day. Below 1 it shows ∞, which is none."""

    def __init__(self, cap: int) -> None:
        super().__init__()
        self.setRange(0, NO_REVIEW_CAP - 1)
        self.setSpecialValueText("∞")
        self.setValue(cap if 0 < cap < NO_REVIEW_CAP else 0)

    def cap(self) -> int:
        return self.value() or NO_REVIEW_CAP


class MethodComboBox(QComboBox):
    """Whether a deck is studied for a time or by its desired retention."""

    def __init__(self, deck_name: str, by_time: bool) -> None:
        super().__init__()
        self.addItem(tr.qt_misc_time_budget_method_time(), True)
        self.addItem(tr.qt_misc_time_budget_method_retention(), False)
        self.setAccessibleName(f"{tr.qt_misc_time_budget_method()}: {deck_name}")
        self.set_by_time(by_time)

    def by_time(self) -> bool:
        return self.currentData()

    def set_by_time(self, by_time: bool) -> None:
        self.setCurrentIndex(self.findData(by_time))

    def wheelEvent(self, event: QWheelEvent | None) -> None:
        # scrolling the table must not change the decks that pass by
        if event is not None:
            event.ignore()


# lines text up with the number in the fields of the study target column
CONFIGURATION_INDENT = 9


class PresetValueCell(QWidget):
    """A number of a deck that replaces its preset's, with a button to go back
    to the preset's while it is changed."""

    def __init__(
        self,
        label: str,
        minimum: int,
        maximum: int,
        on_edit: Callable[[], None],
        on_change: Callable[[int | None], None],
        on_resize: Callable[[], None],
    ) -> None:
        super().__init__()
        self._on_resize = on_resize
        self._overridden = False
        self.editing = False

        self.spin = LimitSpinBox()
        self.spin.setRange(minimum, maximum)
        # no focus from the scroll wheel
        self.spin.setFocusPolicy(Qt.FocusPolicy.StrongFocus)
        self.spin.setToolTip(label)
        self.spin.setAccessibleName(label)
        self.use_preset = QPushButton()
        # Enter in the dialog should press its Save, not this
        self.use_preset.setAutoDefault(False)
        self.use_preset.hide()
        self.note = QLabel()
        self.note.hide()

        def edit() -> None:
            if not self.editing:
                on_edit()

        def change(value: int) -> None:
            edit()
            on_change(value)

        qconnect(self.spin.clicked, edit)
        qconnect(self.spin.valueChanged, change)
        qconnect(self.use_preset.clicked, lambda _checked=False: on_change(None))

        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 2, 0, 2)
        layout.setSpacing(2)
        layout.addWidget(self.spin)
        layout.addWidget(self.use_preset, alignment=Qt.AlignmentFlag.AlignLeft)
        layout.addWidget(self.note)

    def show_value(
        self, value: int, preset: str, overridden: bool, note: str = ""
    ) -> None:
        # the number being typed is left as it is
        if value != self.spin.value():
            self.spin.blockSignals(True)
            self.spin.setValue(value)
            self.spin.blockSignals(False)
        self._overridden = overridden
        text = tr.qt_misc_time_budget_new_limit_use_preset(limit=preset)
        if text != self.use_preset.text():
            self.use_preset.setText(text)
            # room for the button, so the column stays put when editing starts
            self.setMinimumWidth(self.use_preset.sizeHint().width())
        self.note.setText(note)
        self._refresh()

    def set_editing(self, editing: bool) -> None:
        self.editing = editing
        self._refresh()

    def _refresh(self) -> None:
        resized = False
        for widget, visible in (
            (self.use_preset, self.editing and self._overridden),
            (self.note, bool(self.note.text())),
        ):
            if widget.isHidden() == visible:
                widget.setVisible(visible)
                resized = True
        if resized:
            self._on_resize()


class NewLimitCell(PresetValueCell):
    """A deck's new card limit."""

    FIELD_WIDTH = 80

    def __init__(
        self,
        deck_name: str,
        on_edit: Callable[[], None],
        on_change: Callable[[int | None], None],
        on_resize: Callable[[], None],
    ) -> None:
        super().__init__(
            tr.qt_misc_time_budget_new_limit_edit(deck=deck_name),
            0,
            MAX_NEW_PER_DAY,
            on_edit,
            on_change,
            on_resize,
        )
        self.spin.setFixedWidth(self.FIELD_WIDTH)


def set_greyed(widget: QWidget, greyed: bool) -> None:
    """Show a preset's value in the colour of disabled text, though it can be
    changed."""
    # the app's stylesheet takes precedence over a palette
    style = f"color: {theme_manager.var(colors.FG_DISABLED)};" if greyed else ""
    # styling is slow with hundreds of decks
    if style != widget.styleSheet():
        widget.setStyleSheet(style)


class RetentionCell(PresetValueCell):
    """A deck's desired retention, greyed out if it is the preset's. While the
    deck's subdecks are hidden and differ, the range they cover instead."""

    def __init__(
        self,
        deck: DeckNewLimit,
        on_edit: Callable[[], None],
        on_change: Callable[[int | None], None],
        on_resize: Callable[[], None],
    ) -> None:
        super().__init__(
            tr.qt_misc_time_budget_retention_edit(deck=deck.basename),
            # a value set elsewhere may be outside the usual range
            min(MIN_RETENTION, deck.retention, deck.preset_retention),
            max(MAX_RETENTION, deck.retention, deck.preset_retention),
            on_edit,
            on_change,
            on_resize,
        )
        self.spin.setSuffix(tr.qt_misc_time_budget_configuration_retention_unit())
        self.range = QLabel()
        self.range.setContentsMargins(CONFIGURATION_INDENT, 0, 0, 0)
        self.range.setToolTip(tr.qt_misc_time_budget_retention_range_help())
        self.range.hide()
        layout = self.layout()
        assert layout is not None
        layout.addWidget(self.range)

    def show_retention(
        self, deck: DeckNewLimit, span: tuple[int, int], span_is_preset: bool
    ) -> None:
        self.show_value(
            deck.retention, f"{deck.preset_retention}%", deck.own_retention is not None
        )
        set_greyed(self.spin, deck.own_retention is None)
        low, high = span
        self.range.setText(
            tr.qt_misc_time_budget_configuration_retention_range(
                min=str(low), max=str(high)
            )
        )
        set_greyed(self.range, span_is_preset)
        self.spin.setVisible(low == high)
        self.range.setVisible(low != high)


@dataclass
class DeckRow:
    """The widgets of a top-level deck's row of the deck table."""

    deck_id: DeckId
    name: str
    method: MethodComboBox
    minutes: QSpinBox
    # shown in the minutes column instead when a week of times is set
    minutes_range: QLabel
    cog: QToolButton


@dataclass
class DialogData:
    """What the dialog shows, read before it is opened."""

    settings: TimeBudgetSettings
    setup: StudySetup
    limits: list[DeckNewLimit]

    @classmethod
    def load(cls, col: Collection) -> DialogData:
        return cls(load_settings(col), load_setup(col), new_card_limits(col))


class TimeBudgetDialog(QDialog):
    """Time per top-level deck and new cards per deck, with the shared limits
    behind a toggle and each deck's overrides behind its cog.

    New card limits and desired retentions belong to the decks, not to these
    settings. Like the rest, they are only saved with the dialog."""

    COL_METHOD = 0
    COL_DECK = 1
    COL_MINUTES = 2
    COL_NEW_CARDS = 3
    COL_OVERRIDES = 4
    INDENT = 20
    GEOMETRY_KEY = "timeBudgets2"
    # the cog only stands out for a deck that overrides something
    COG_UNSET_OPACITY = 0.3

    def __init__(self, mw: aqt.main.AnkiQt, data: DialogData) -> None:
        super().__init__(mw)
        self.mw = mw
        self.setWindowTitle(tr.qt_misc_time_budget_title())
        disable_help_button(self)
        self.setWindowModality(Qt.WindowModality.ApplicationModal)

        self.settings = data.settings
        self.setup = data.setup
        # edited in place, and compared with the saved ones on accept
        self.limits = data.limits
        self.saved_limits = [replace(deck) for deck in data.limits]
        self.decks = [
            (deck.deck_id, deck.name) for deck in self.limits if not deck.parent_names
        ]

        # Each deck's overrides are edited on their own page, which takes
        # the place of the deck list until it is closed again.
        self.overrides: dict[DeckId, DeckOverrides] = {
            did: deck.overrides for did, deck in self.settings.decks.items()
        }
        for did, _name in self.decks:
            self.overrides.setdefault(did, DeckOverrides())

        self.stack = QStackedWidget(self)
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.addWidget(self.stack)
        main_page = QWidget(self)
        layout = QVBoxLayout(main_page)
        intro = QLabel(tr.qt_misc_time_budget_intro())
        intro.setWordWrap(True)
        layout.addWidget(intro)

        parent_names = {name for deck in self.limits for name in deck.parent_names}

        top = QFormLayout()
        top.setFieldGrowthPolicy(QFormLayout.FieldGrowthPolicy.FieldsStayAtSizeHint)
        # card order: drag to reorder
        self.order = QListWidget(self)
        self.order.setDragDropMode(QAbstractItemView.DragDropMode.InternalMove)
        self.order.setDefaultDropAction(Qt.DropAction.MoveAction)
        for group in complete_order(self.settings.order):
            item = QListWidgetItem(group_label(group))
            item.setData(Qt.ItemDataRole.UserRole, group)
            self.order.addItem(item)
        self.order.setToolTip(tr.qt_misc_time_budget_order_help())
        row_height = self.order.sizeHintForRow(0)
        self.order.setFixedHeight(row_height * self.order.count() + 6)
        self.order.setFixedWidth(self.order.sizeHintForColumn(0) + 40)
        order_label = QLabel(tr.qt_misc_time_budget_order())
        order_label.setToolTip(tr.qt_misc_time_budget_order_help())
        hint = QLabel(tr.qt_misc_time_budget_order_drag())
        hint.setEnabled(False)
        order_labels = QVBoxLayout()
        order_labels.addWidget(order_label)
        order_labels.addWidget(hint)
        order_labels.addStretch(1)
        order_row = QWidget()
        order_row.setLayout(order_labels)
        order_labels.setContentsMargins(0, 0, 0, 0)
        top.addRow(order_row, self.order)
        layout.addLayout(top)

        self.table = QTableWidget(len(self.limits), 5, self)
        self.table.setHorizontalHeaderLabels(
            [
                tr.qt_misc_time_budget_method(),
                tr.qt_misc_time_budget_deck(),
                tr.qt_misc_time_budget_configuration(),
                tr.qt_misc_time_budget_new_limit(),
                "",
            ]
        )
        vertical = self.table.verticalHeader()
        if vertical is not None:
            vertical.setVisible(False)
            # a row grows with the note or the button below its numbers
            vertical.setSectionResizeMode(QHeaderView.ResizeMode.ResizeToContents)
        header = self.table.horizontalHeader()
        if header is not None:
            header.setSectionResizeMode(QHeaderView.ResizeMode.ResizeToContents)
            header.setSectionResizeMode(self.COL_DECK, QHeaderView.ResizeMode.Stretch)
        self.rows: list[DeckRow] = []
        # per table row, unlike `rows`, which has the top-level decks only
        # shown in the minutes column while the deck has no time
        self.retentions: list[RetentionCell] = []
        self.limit_cells: list[NewLimitCell] = []
        # the one being changed, if any
        self.edited_cell: PresetValueCell | None = None
        # the decks whose desired retention changes along with the edited one
        self.retention_group: list[DeckNewLimit] = []
        self.arrows: dict[str, QToolButton] = {}
        self.expanded: set[str] = set()
        for table_row, deck in enumerate(self.limits):
            self._populate_name(table_row, deck, has_subdecks=deck.name in parent_names)
            self._populate_retention(table_row, deck)
            if not deck.parent_names:
                self._populate_row(
                    table_row, deck.deck_id, deck.name, self._budget_of(deck.deck_id)
                )
            else:
                self.table.setCellWidget(
                    table_row,
                    self.COL_MINUTES,
                    self._container(self.retentions[table_row]),
                )
            self._populate_limit(table_row, deck)
        for row in range(len(self.rows)):
            self._update_row(row)
        self._show_limits()
        self._set_expanded(set())
        layout.addWidget(self.table, 1)

        self.advanced_toggle = QToolButton(self)
        self.advanced_toggle.setCheckable(True)
        self.advanced_toggle.setToolButtonStyle(
            Qt.ToolButtonStyle.ToolButtonTextBesideIcon
        )
        self.advanced_toggle.setAutoRaise(True)
        qconnect(self.advanced_toggle.toggled, self._set_advanced_visible)
        layout.addWidget(self.advanced_toggle)

        self.advanced = QWidget(self)
        form = QFormLayout(self.advanced)
        form.setFieldGrowthPolicy(QFormLayout.FieldGrowthPolicy.FieldsStayAtSizeHint)
        # these two apply to every deck, whatever its method
        self.max_reviews = ReviewCapSpinBox(self.settings.max_passes_per_card)
        self.max_total_reviews = ReviewCapSpinBox(
            self.settings.max_total_reviews_per_card
        )
        for text, cap, tip in (
            (
                tr.qt_misc_time_budget_max_reviews(),
                self.max_reviews,
                tr.qt_misc_time_budget_help_max_reviews(),
            ),
            (
                tr.qt_misc_time_budget_max_total_reviews(),
                self.max_total_reviews,
                tr.qt_misc_time_budget_help_max_total_reviews(),
            ),
        ):
            cap_label = QLabel(text)
            for widget in (cap_label, cap):
                widget.setToolTip(tip)
            form.addRow(cap_label, cap)
        note = QLabel(tr.qt_misc_time_budget_advanced_intro())
        note.setWordWrap(True)
        form.addRow(note)
        self.min_dr = self._spin(1, 99, self.settings.min_dr, "%")
        self.max_dr = self._spin(1, 100, self.settings.max_dr, "%")
        self.ideal_min = self._spin(1, 99, self.settings.ideal_min, "%")
        self.ideal_max = self._spin(1, 100, self.settings.ideal_max, "%")
        for label, spin, tip in (
            (
                tr.qt_misc_time_budget_min_dr(),
                self.min_dr,
                tr.qt_misc_time_budget_help_min_dr(),
            ),
            (
                tr.qt_misc_time_budget_max_dr(),
                self.max_dr,
                tr.qt_misc_time_budget_help_max_dr(),
            ),
            (
                tr.qt_misc_time_budget_ideal_min(),
                self.ideal_min,
                tr.qt_misc_time_budget_help_ideal_min(),
            ),
            (
                tr.qt_misc_time_budget_ideal_max(),
                self.ideal_max,
                tr.qt_misc_time_budget_help_ideal_max(),
            ),
        ):
            spin.setToolTip(tip)
            form.addRow(label, spin)
        layout.addWidget(self.advanced)
        self._set_advanced_visible(False)

        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Save
            | QDialogButtonBox.StandardButton.Cancel
        )
        qconnect(buttons.accepted, self.accept)
        qconnect(buttons.rejected, self.reject)
        layout.addWidget(buttons)
        self.stack.addWidget(main_page)

        self.resize(860, 520)
        # a new key, as a size saved before the new cards column is too narrow
        restoreGeom(self, self.GEOMETRY_KEY)
        self.show()

    def _budget_of(self, deck_id: DeckId) -> DeckBudget | None:
        """The deck's own budget, or the default one if there is one."""
        if (budget := self.settings.decks.get(deck_id)) is not None:
            return budget
        if self.setup.default_minutes is not None:
            return DeckBudget(minutes=self.setup.default_minutes)
        return None

    def _set_advanced_visible(self, visible: bool) -> None:
        self.advanced.setVisible(visible)
        self.advanced_toggle.setArrowType(
            Qt.ArrowType.DownArrow if visible else Qt.ArrowType.RightArrow
        )
        self.advanced_toggle.setText(
            tr.qt_misc_time_budget_hide_advanced()
            if visible
            else tr.qt_misc_time_budget_show_advanced()
        )

    def _spin(
        self, minimum: int, maximum: int, value: int, suffix: str = ""
    ) -> QSpinBox:
        spin = QSpinBox(self)
        spin.setRange(minimum, maximum)
        spin.setValue(max(minimum, min(maximum, value)))
        if suffix:
            spin.setSuffix(suffix)
        return spin

    def _container(self, *widgets: QWidget) -> QWidget:
        """The table shows its cell widgets when laying out, so each widget
        sits in a container whose contents can be hidden or faded."""
        cell = QWidget(self.table)
        layout = QHBoxLayout(cell)
        layout.setContentsMargins(0, 0, 0, 0)
        for widget in widgets:
            widget.setParent(cell)
            layout.addWidget(widget)
        return cell

    def _populate_name(
        self, table_row: int, deck: DeckNewLimit, has_subdecks: bool
    ) -> None:
        arrow = QToolButton()
        arrow.setAutoRaise(True)
        arrow.setArrowType(Qt.ArrowType.RightArrow)
        if has_subdecks:
            tip = tr.qt_misc_time_budget_toggle_subdecks(deck=deck.basename)
            arrow.setToolTip(tip)
            arrow.setAccessibleName(tip)
            qconnect(
                arrow.clicked,
                lambda _checked=False: self._set_expanded(self.expanded ^ {deck.name}),
            )
            self.arrows[deck.name] = arrow
        else:
            # keeps its place, so that names line up
            policy = arrow.sizePolicy()
            policy.setRetainSizeWhenHidden(True)
            arrow.setSizePolicy(policy)
            arrow.hide()
        label = QLabel(deck.basename)
        label.setTextFormat(Qt.TextFormat.PlainText)
        label.setToolTip(deck.name)
        cell = self._container(arrow, label)
        layout = cell.layout()
        assert isinstance(layout, QHBoxLayout)
        layout.setContentsMargins(self.INDENT * len(deck.parent_names), 0, 0, 0)
        layout.addStretch(1)
        self.table.setCellWidget(table_row, self.COL_DECK, cell)

    def _populate_limit(self, table_row: int, deck: DeckNewLimit) -> None:
        cell = NewLimitCell(
            deck.basename,
            on_edit=lambda: self._start_editing(self.limit_cells[table_row]),
            on_change=lambda limit: self._change_limit(table_row, limit),
            on_resize=lambda: self._resize_row(table_row),
        )
        self.table.setCellWidget(table_row, self.COL_NEW_CARDS, cell)
        self.limit_cells.append(cell)

    def _populate_retention(self, table_row: int, deck: DeckNewLimit) -> None:
        self.retentions.append(
            RetentionCell(
                deck,
                on_edit=lambda: self._edit_retention(table_row),
                on_change=lambda percent: self._change_retention(table_row, percent),
                on_resize=lambda: self._resize_row(table_row),
            )
        )

    def _resize_row(self, table_row: int) -> None:
        # The table sizes its rows itself when it is shown. Doing it for each
        # row while they are added takes seconds with hundreds of decks.
        if self.isVisible() and not self.table.isRowHidden(table_row):
            self.table.resizeRowToContents(table_row)

    def _set_expanded(self, names: set[str]) -> None:
        """Show the subdecks of the named decks only."""
        self.expanded = set(names)
        for name, arrow in self.arrows.items():
            arrow.setArrowType(
                Qt.ArrowType.DownArrow
                if name in self.expanded
                else Qt.ArrowType.RightArrow
            )
        for table_row, deck in enumerate(self.limits):
            hidden = not self.expanded.issuperset(deck.parent_names)
            self.table.setRowHidden(table_row, hidden)
        self._start_editing(None)
        self._show_retentions()

    def _show_limits(self) -> None:
        by_name = {deck.name: deck for deck in self.limits}
        for deck, cell in zip(self.limits, self.limit_cells):
            note = ""
            if deck.today is not None:
                note = tr.qt_misc_time_budget_new_limit_today(limit=str(deck.today))
            elif parent := capping_parent(deck, by_name):
                note = tr.qt_misc_time_budget_new_limit_capped(
                    limit=str(parent.limit), deck=parent.basename
                )
            cell.show_value(
                deck.limit, str(deck.preset), deck.override is not None, note
            )

    def _show_retentions(self) -> None:
        # what each deck and its subdecks cover
        spans: dict[str, tuple[int, int]] = {}
        own: set[str] = set()
        for deck in self.limits:
            names = [deck.name]
            # a deck shows its own only once its subdecks show theirs
            names += [name for name in deck.parent_names if name not in self.expanded]
            for name in names:
                low, high = spans.get(name, (deck.retention, deck.retention))
                spans[name] = (min(low, deck.retention), max(high, deck.retention))
                if deck.own_retention is not None:
                    own.add(name)
        for deck, cell in zip(self.limits, self.retentions):
            cell.show_retention(deck, spans[deck.name], deck.name not in own)

    def _start_editing(self, cell: PresetValueCell | None) -> None:
        if self.edited_cell is not None:
            self.edited_cell.set_editing(False)
        self.edited_cell = cell
        if cell is not None:
            cell.set_editing(True)

    def _change_limit(self, table_row: int, limit: int | None) -> None:
        saved = self.saved_limits[table_row]
        # back at the saved number, the deck follows its preset if it did
        self.limits[table_row].override = (
            saved.override if limit == saved.limit else limit
        )
        self._show_limits()

    def _edit_retention(self, table_row: int) -> None:
        """Subdecks with the same desired retention as the deck above them
        follow it. Which ones is settled before it changes, so that passing
        the number of another subdeck does not take that one along."""
        edited = self.limits[table_row]
        group = {edited.name: edited}
        # each parent comes before its subdecks
        for deck in self.limits:
            if (
                deck.parent_names
                and deck.parent_names[-1] in group
                and deck.retention == edited.retention
            ):
                group[deck.name] = deck
        self.retention_group = list(group.values())
        self._start_editing(self.retentions[table_row])

    def _change_retention(self, table_row: int, percent: int | None) -> None:
        group = {deck.deck_id for deck in self.retention_group}
        for deck, saved in zip(self.limits, self.saved_limits):
            if deck.deck_id in group:
                deck.own_retention = (
                    saved.own_retention if percent == saved.retention else percent
                )
        if percent is None:
            # the presets may differ, so the group is settled anew
            self._start_editing(None)
        self._show_retentions()

    def _populate_row(
        self, table_row: int, deck_id: DeckId, name: str, deck: DeckBudget | None
    ) -> None:
        container = self._container
        index = len(self.rows)
        method = MethodComboBox(name, by_time=deck is not None and deck.enabled)
        self.table.setCellWidget(table_row, self.COL_METHOD, container(method))

        minutes = self._spin(1, MAX_MINUTES, (deck or DeckBudget()).minutes)

        def show_unit(count: int) -> None:
            unit = tr.qt_misc_time_budget_configuration_minutes(count=count)
            minutes.setSuffix(f" {unit}")

        show_unit(minutes.value())
        qconnect(minutes.valueChanged, show_unit)
        minutes_range = QLabel()
        minutes_range.setContentsMargins(CONFIGURATION_INDENT, 0, 0, 0)
        minutes_range.setToolTip(tr.qt_misc_time_budget_help_weekday_minutes())
        self.table.setCellWidget(
            table_row,
            self.COL_MINUTES,
            container(minutes, minutes_range, self.retentions[table_row]),
        )

        cog = QToolButton()
        cog.setText("\N{GEAR}\N{VARIATION SELECTOR-16}")
        cog.setAutoRaise(True)
        cog.setToolTip(tr.qt_misc_time_budget_overrides_open(deck=name))
        qconnect(cog.clicked, lambda _checked=False: self._show_overrides(index))
        cog_cell = container(cog)
        cog_cell.layout().setAlignment(Qt.AlignmentFlag.AlignRight)  # type: ignore[union-attr]
        self.table.setCellWidget(table_row, self.COL_OVERRIDES, cog_cell)

        self.rows.append(
            DeckRow(
                deck_id=deck_id,
                name=name,
                method=method,
                minutes=minutes,
                minutes_range=minutes_range,
                cog=cog,
            )
        )
        qconnect(method.currentIndexChanged, lambda _index: self._update_row(index))

    def _update_row(self, index: int) -> None:
        """Shows a deck's time, or its desired retention and those of its
        subdecks, depending on its method. The time is shown as a range when a
        week of times replaces the single daily one."""
        row = self.rows[index]
        by_time = row.method.by_time()
        for deck, retention in zip(self.limits, self.retentions):
            if deck.name.split("::", 1)[0] == row.name:
                retention.setVisible(not by_time)

        overrides = self.overrides[row.deck_id]
        span = overrides.minutes_range()
        row.minutes.setVisible(by_time and span is None)
        row.minutes_range.setVisible(by_time and span is not None)
        if span is not None:
            low, high = span
            row.minutes_range.setText(
                f"{low} {tr.qt_misc_time_budget_configuration_minutes(count=low)}"
                if low == high
                else tr.qt_misc_time_budget_configuration_range(
                    min=str(low), max=str(high)
                )
            )
        # overrides only apply to a deck with a budget, so the cog goes
        # with the rest of the row's settings
        row.cog.setVisible(by_time)
        cog_effect = QGraphicsOpacityEffect(row.cog)
        cog_effect.setOpacity(1.0 if overrides.any_set() else self.COG_UNSET_OPACITY)
        row.cog.setGraphicsEffect(cog_effect)

    def shared_from_dialog(self) -> TimeBudgetSettings:
        """The shared settings as they stand, which the decks that do not
        override them follow."""
        return TimeBudgetSettings(
            max_passes_per_card=self.max_reviews.cap(),
            max_total_reviews_per_card=self.max_total_reviews.cap(),
            min_dr=self.min_dr.value(),
            max_dr=self.max_dr.value(),
            ideal_min=self.ideal_min.value(),
            ideal_max=self.ideal_max.value(),
            order=self.selected_order(),
        )

    def _show_overrides(self, index: int) -> None:
        row = self.rows[index]
        page = DeckOverridesPage(
            self,
            deck_name=row.name,
            overrides=self.overrides[row.deck_id],
            shared=self.shared_from_dialog(),
            minutes=row.minutes.value(),
            on_back=lambda: self._close_overrides(index),
        )
        self.stack.addWidget(page)
        self.stack.setCurrentWidget(page)
        self.setWindowTitle(tr.qt_misc_time_budget_overrides_for(deck=row.name))

    def _close_overrides(self, index: int) -> None:
        page = self.stack.currentWidget()
        if not isinstance(page, DeckOverridesPage):
            return
        overrides = page.overrides_from_page()
        if overrides is None:
            return
        self.overrides[self.rows[index].deck_id] = overrides
        self.stack.setCurrentIndex(0)
        self.stack.removeWidget(page)
        page.deleteLater()
        self.setWindowTitle(tr.qt_misc_time_budget_title())
        self._update_row(index)

    def selected_order(self) -> list[str]:
        return complete_order(
            [
                item.data(Qt.ItemDataRole.UserRole)
                for row in range(self.order.count())
                if (item := self.order.item(row)) is not None
            ]
        )

    def settings_from_dialog(self) -> TimeBudgetSettings | None:
        """Updated settings, or None (after warning) if invalid. Settings of
        decks that are not shown are kept."""
        for low, high, message in (
            (
                self.min_dr.value(),
                self.max_dr.value(),
                tr.qt_misc_time_budget_min_above_max(),
            ),
            (
                self.ideal_min.value(),
                self.ideal_max.value(),
                tr.qt_misc_time_budget_ideal_min_above_max(),
            ),
        ):
            if low > high:
                self.advanced_toggle.setChecked(True)
                showWarning(message, parent=self)
                return None
        shared = self.shared_from_dialog()
        for index, row in enumerate(self.rows):
            # a deck that overrides only one end of a band can fall foul of
            # a later change to the shared one
            overrides = self.overrides[row.deck_id]
            for low_override, high_override, low_shared, high_shared, message in (
                (
                    overrides.min_dr,
                    overrides.max_dr,
                    shared.min_dr,
                    shared.max_dr,
                    tr.qt_misc_time_budget_min_above_max(),
                ),
                (
                    overrides.ideal_min,
                    overrides.ideal_max,
                    shared.ideal_min,
                    shared.ideal_max,
                    tr.qt_misc_time_budget_ideal_min_above_max(),
                ),
            ):
                low = low_shared if low_override is None else low_override
                high = high_shared if high_override is None else high_override
                if low > high:
                    self._show_overrides(index)
                    showWarning(message, parent=self)
                    return None
        decks = dict(self.settings.decks)
        for row in self.rows:
            budget = DeckBudget(
                enabled=row.method.by_time(),
                minutes=row.minutes.value(),
                overrides=self.overrides[row.deck_id],
            )
            if row.deck_id not in decks:
                # an untouched deck keeps following the default time
                if budget == (self._budget_of(row.deck_id) or DeckBudget(False)):
                    continue
                if not budget.enabled and self.setup.default_minutes is None:
                    continue
            decks[row.deck_id] = budget
        return TimeBudgetSettings(
            decks=decks,
            max_passes_per_card=self.max_reviews.cap(),
            max_total_reviews_per_card=self.max_total_reviews.cap(),
            min_dr=self.min_dr.value(),
            max_dr=self.max_dr.value(),
            ideal_min=self.ideal_min.value(),
            ideal_max=self.ideal_max.value(),
            order=self.selected_order(),
        )

    def accept(self) -> None:
        settings = self.settings_from_dialog()
        if settings is None:
            return
        assert self.mw.col is not None
        save_settings(self.mw.col, settings)
        for deck, saved in zip(self.limits, self.saved_limits):
            if deck != saved:
                save_deck_limits(self.mw.col, deck)
        saveGeom(self, self.GEOMETRY_KEY)
        super().accept()
        self.mw.reset()

    def reject(self) -> None:
        saveGeom(self, self.GEOMETRY_KEY)
        super().reject()


class DeckOverridesPage(QWidget):
    """What one deck uses in place of the shared settings.

    Shown in place of the deck list, and read back into the dialog when it
    is closed; nothing is saved until the dialog itself is accepted.
    """

    def __init__(
        self,
        parent: TimeBudgetDialog,
        deck_name: str,
        overrides: DeckOverrides,
        shared: TimeBudgetSettings,
        minutes: int,
        on_back: Callable[[], None],
    ) -> None:
        super().__init__(parent)
        self.shared = shared
        self.unknown = overrides.unknown

        # The settings outgrow a dialog sized for the deck list, so they
        # scroll and Back stays in view.
        layout = QVBoxLayout(self)
        scroll = QScrollArea(self)
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.Shape.NoFrame)
        content = QWidget()
        inner = QVBoxLayout(content)
        heading = QLabel(tr.qt_misc_time_budget_overrides_for(deck=deck_name))
        font = heading.font()
        font.setBold(True)
        heading.setFont(font)
        heading.setWordWrap(True)
        inner.addWidget(heading)
        intro = QLabel(tr.qt_misc_time_budget_overrides_intro())
        intro.setWordWrap(True)
        inner.addWidget(intro)

        form = QFormLayout()
        form.setFieldGrowthPolicy(QFormLayout.FieldGrowthPolicy.FieldsStayAtSizeHint)
        max_passes = overrides.max_passes_per_card
        self.max_reviews = ReviewCapSpinBox(
            shared.max_passes_per_card if max_passes is None else max_passes
        )
        self.override_max_reviews = self._override_row(
            form,
            tr.qt_misc_time_budget_max_reviews(),
            tr.qt_misc_time_budget_help_max_reviews(),
            max_passes is not None,
            self.max_reviews,
        )
        self.override_min_dr, self.min_dr = self._number(
            form,
            tr.qt_misc_time_budget_min_dr(),
            tr.qt_misc_time_budget_help_min_dr(),
            overrides.min_dr,
            shared.min_dr,
            1,
            99,
            "%",
        )
        self.override_max_dr, self.max_dr = self._number(
            form,
            tr.qt_misc_time_budget_max_dr(),
            tr.qt_misc_time_budget_help_max_dr(),
            overrides.max_dr,
            shared.max_dr,
            1,
            100,
            "%",
        )
        self.override_ideal_min, self.ideal_min = self._number(
            form,
            tr.qt_misc_time_budget_ideal_min(),
            tr.qt_misc_time_budget_help_ideal_min(),
            overrides.ideal_min,
            shared.ideal_min,
            1,
            99,
            "%",
        )
        self.override_ideal_max, self.ideal_max = self._number(
            form,
            tr.qt_misc_time_budget_ideal_max(),
            tr.qt_misc_time_budget_help_ideal_max(),
            overrides.ideal_max,
            shared.ideal_max,
            1,
            100,
            "%",
        )

        # an order of its own: drag to reorder, as in the shared settings
        self.override_order = QCheckBox(tr.qt_misc_time_budget_order(), self)
        self.override_order.setChecked(overrides.order is not None)
        self.order = QListWidget(self)
        self.order.setDragDropMode(QAbstractItemView.DragDropMode.InternalMove)
        self.order.setDefaultDropAction(Qt.DropAction.MoveAction)
        for group in complete_order(overrides.order or shared.order):
            item = QListWidgetItem(group_label(group))
            item.setData(Qt.ItemDataRole.UserRole, group)
            self.order.addItem(item)
        row_height = self.order.sizeHintForRow(0)
        self.order.setFixedHeight(row_height * self.order.count() + 6)
        self.order.setFixedWidth(self.order.sizeHintForColumn(0) + 40)
        order_help = tr.qt_misc_time_budget_order_help()
        self.override_order.setToolTip(order_help)
        self.order.setToolTip(order_help)
        self.order.setEnabled(self.override_order.isChecked())
        qconnect(self.override_order.toggled, self.order.setEnabled)
        form.addRow(self.override_order, self.order)
        drag_hint = QLabel(tr.qt_misc_time_budget_order_drag())
        drag_hint.setEnabled(False)
        form.addRow("", drag_hint)

        # a time of its own for each day of the week, in place of the
        # deck's single daily time
        self.override_weekday_minutes = QCheckBox(
            tr.qt_misc_time_budget_weekday_minutes(), self
        )
        self.override_weekday_minutes.setChecked(overrides.weekday_minutes is not None)
        self.override_weekday_minutes.setToolTip(
            tr.qt_misc_time_budget_help_weekday_minutes()
        )
        days = QWidget(self)
        grid = QGridLayout(days)
        grid.setContentsMargins(0, 0, 0, 0)
        self.weekday_minutes: list[QSpinBox] = []
        set_minutes = overrides.weekday_minutes or []
        locale = QLocale()
        for day in range(WEEKDAYS):
            spin = QSpinBox(days)
            # 0 skips the deck that day: no cards unless the user continues
            spin.setRange(0, MAX_MINUTES)
            spin.setValue(set_minutes[day] if day < len(set_minutes) else minutes)
            # QLocale counts Monday as 1 and Sunday as 7
            label = QLabel(
                locale.standaloneDayName(day + 1, QLocale.FormatType.ShortFormat), days
            )
            grid.addWidget(label, 0, day, Qt.AlignmentFlag.AlignHCenter)
            grid.addWidget(spin, 1, day)
            self.weekday_minutes.append(spin)
        days.setEnabled(self.override_weekday_minutes.isChecked())
        qconnect(self.override_weekday_minutes.toggled, days.setEnabled)
        form.addRow(self.override_weekday_minutes)
        form.addRow("", days)
        inner.addLayout(form)
        inner.addStretch(1)
        scroll.setWidget(content)
        layout.addWidget(scroll)

        buttons = QDialogButtonBox()
        back = buttons.addButton(
            tr.qt_misc_time_budget_overrides_back(),
            QDialogButtonBox.ButtonRole.AcceptRole,
        )
        assert back is not None
        qconnect(back.clicked, on_back)
        layout.addWidget(buttons)

    def _number(
        self,
        form: QFormLayout,
        label: str,
        help_text: str,
        value: int | None,
        shared_value: int,
        minimum: int,
        maximum: int,
        suffix: str = "",
    ) -> tuple[QCheckBox, QSpinBox]:
        """A setting the deck may override, shown with the shared value
        until it does."""
        spin = QSpinBox(self)
        spin.setRange(minimum, maximum)
        spin.setValue(
            max(minimum, min(maximum, shared_value if value is None else value))
        )
        if suffix:
            spin.setSuffix(suffix)
        box = self._override_row(form, label, help_text, value is not None, spin)
        return (box, spin)

    def _override_row(
        self,
        form: QFormLayout,
        label: str,
        help_text: str,
        overridden: bool,
        spin: QSpinBox,
    ) -> QCheckBox:
        box = QCheckBox(label, self)
        box.setChecked(overridden)
        spin.setEnabled(overridden)
        qconnect(box.toggled, spin.setEnabled)
        for widget in (box, spin):
            widget.setToolTip(help_text)
        form.addRow(box, spin)
        return box

    def selected_order(self) -> list[str]:
        return complete_order(
            [
                item.data(Qt.ItemDataRole.UserRole)
                for row in range(self.order.count())
                if (item := self.order.item(row)) is not None
            ]
        )

    def overrides_from_page(self) -> DeckOverrides | None:
        """The chosen overrides, or None (after warning) if invalid."""

        def value(box: QCheckBox, spin: QSpinBox, shared: int) -> int:
            """The end of a band as it will apply: the deck's own, or the
            shared one it still follows."""
            return spin.value() if box.isChecked() else shared

        for low, high, message in (
            (
                value(self.override_min_dr, self.min_dr, self.shared.min_dr),
                value(self.override_max_dr, self.max_dr, self.shared.max_dr),
                tr.qt_misc_time_budget_min_above_max(),
            ),
            (
                value(self.override_ideal_min, self.ideal_min, self.shared.ideal_min),
                value(self.override_ideal_max, self.ideal_max, self.shared.ideal_max),
                tr.qt_misc_time_budget_ideal_min_above_max(),
            ),
        ):
            if low > high:
                showWarning(message, parent=self)
                return None
        return DeckOverrides(
            max_passes_per_card=(
                self.max_reviews.cap()
                if self.override_max_reviews.isChecked()
                else None
            ),
            min_dr=self.min_dr.value() if self.override_min_dr.isChecked() else None,
            max_dr=self.max_dr.value() if self.override_max_dr.isChecked() else None,
            ideal_min=(
                self.ideal_min.value() if self.override_ideal_min.isChecked() else None
            ),
            ideal_max=(
                self.ideal_max.value() if self.override_ideal_max.isChecked() else None
            ),
            order=self.selected_order() if self.override_order.isChecked() else None,
            weekday_minutes=(
                [spin.value() for spin in self.weekday_minutes]
                if self.override_weekday_minutes.isChecked()
                else None
            ),
            # keys a newer version of the fork set, which this page does not show
            unknown=dict(self.unknown),
        )


def open_time_budget_dialog(mw: aqt.main.AnkiQt) -> None:
    # Another operation may hold the collection, so it is read in the
    # background to keep the window responsive. It does not take its turn
    # behind the other operations, as one may be replaying the review log for
    # RWKV, which leaves the collection free to read.
    QueryOp(
        parent=mw,
        op=DialogData.load,
        success=lambda data: TimeBudgetDialog(mw, data),
    ).with_progress().without_collection().run_in_background()


# How long to leave the window alone before scoring the next batch. The
# scoring runs on a background thread, but every thread shares one lock on
# the collection, and the main thread takes that lock again the moment an
# answer is written (to redraw the undo menu). Scoring straight from the
# hook would hold it up there, and the card that was just graded would stay
# on screen until the scoring finished. Nothing needs the batch until the
# next answer, so it waits for the new card to be up first.
PREFETCH_DELAY_MS = 100

_prefetch_queued = False


def _prefetch_after_question(_card: Card) -> None:
    """Score the next batch of a time-budget session while the question is
    on screen, so the next card rarely waits for it. A no-op unless the
    current batch is running low (see rslib/src/scheduler/time_budget)."""
    global _prefetch_queued

    if _prefetch_queued or aqt.mw is None:
        return
    _prefetch_queued = True
    # single_shot also holds this back while an operation is in progress
    aqt.mw.progress.single_shot(PREFETCH_DELAY_MS, _start_prefetch, False)


def _start_prefetch() -> None:
    global _prefetch_queued

    _prefetch_queued = False
    mw = aqt.mw
    if mw is None or mw.col is None:
        return
    QueryOp(
        parent=mw,
        op=lambda col: col.sched.prefetch_time_budget_cards(),
        success=lambda _scored: None,
    ).failure(lambda _err: None).run_in_background()


gui_hooks.reviewer_did_show_question.append(_prefetch_after_question)
