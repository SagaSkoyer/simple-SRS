# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import os
import tempfile
from collections.abc import Iterator

import pytest

import anki.lang
from anki.collection import Collection
from anki.decks import DeckId
from aqt.onboarding import (
    SEEN_KEY,
    Answers,
    DeckAnswer,
    apply_answers,
    page_state,
    should_show,
)
from aqt.rwkv_options import PULLED_TODAY_KEY, load_options
from aqt.time_budget import (
    DeckBudget,
    TimeBudgetSettings,
    load_settings,
    load_setup,
    save_settings,
    top_level_decks,
)


@pytest.fixture
def col() -> Iterator[Collection]:
    anki.lang.set_lang("en_US")
    (fd, path) = tempfile.mkstemp(suffix=".anki2")
    os.close(fd)
    os.unlink(path)
    col = Collection(path)
    yield col
    col.close()


def _deck(col: Collection, name: str) -> DeckId:
    return DeckId(col.decks.id(name))


def _budgets(col: Collection) -> dict[int, int]:
    return {
        deck.deck_id: deck.budget_secs // 60 for deck in col.sched.time_budget_status()
    }


def test_shown_only_on_first_use(col: Collection) -> None:
    assert should_show(col, {})
    assert not should_show(col, {SEEN_KEY: True})
    apply_answers(col, Answers(used_anki=False, use_fsrs=False, time_based=True))
    assert not should_show(col, {})


def test_not_shown_to_someone_who_already_set_a_time(col: Collection) -> None:
    did = _deck(col, "Languages")
    save_settings(col, TimeBudgetSettings(decks={did: DeckBudget(minutes=20)}))
    assert not should_show(col, {})


def test_newcomer_gets_a_deck_with_the_default_time(col: Collection) -> None:
    answers = Answers(
        used_anki=False, use_fsrs=False, time_based=True, default_minutes=45
    )
    apply_answers(col, answers)
    [(did, name)] = top_level_decks(col)
    assert name == "Placeholder Deck"
    assert col.decks.get_current_id() == did
    assert _budgets(col)[did] == 45
    assert load_options(col).all_decks

    # decks added later start with it too
    later = _deck(col, "Later")
    assert _budgets(col)[later] == 45

    # answering again changes the time, and does not add another deck
    answers.default_minutes = 15
    apply_answers(col, answers)
    assert len(top_level_decks(col)) == 2
    assert _budgets(col)[did] == 15


def test_anki_user_without_decks_gets_no_placeholder(col: Collection) -> None:
    apply_answers(
        col,
        Answers(used_anki=True, use_fsrs=False, time_based=True, default_minutes=20),
    )
    assert not top_level_decks(col)
    imported = _deck(col, "Imported")
    assert _budgets(col)[imported] == 20


def test_anki_user_sets_each_deck(col: Collection) -> None:
    one, two = _deck(col, "One"), _deck(col, "Two")
    state = page_state(col)
    assert state["usedAnki"] is None
    assert state["timeBased"] and not state["useFsrs"]
    # every deck is suggested the recommended time
    assert [(d["enabled"], d["minutes"]) for d in state["decks"]] == [(True, 30)] * 2

    answers = Answers.from_json(
        {
            **state,
            "usedAnki": True,
            "ankiconnect": True,
            "decks": [
                {**state["decks"][0], "minutes": 20},
                {**state["decks"][1], "enabled": False},
            ],
        }
    )
    apply_answers(col, answers)
    assert _budgets(col) == {one: 20}

    # reopening shows what was chosen
    state = page_state(col)
    assert state["usedAnki"] is True
    assert [d["enabled"] for d in state["decks"]] == [True, False]
    assert state["decks"][0]["minutes"] == 20
    assert two not in _budgets(col)


def test_learning_steps_are_kept_only_with_rwkv(col: Collection) -> None:
    did = _deck(col, "One")
    answers = Answers(
        used_anki=True,
        use_fsrs=False,
        time_based=True,
        learning_steps=True,
        decks={did: DeckAnswer(enabled=True, minutes=30)},
    )
    apply_answers(col, answers)
    assert load_setup(col).learning_steps
    assert page_state(col)["learningSteps"] is True
    # RWKV still picks the cards, in decks with a time or without
    assert load_options(col).all_decks
    assert not load_setup(col).use_fsrs
    assert did in _budgets(col)

    answers.use_fsrs = True
    apply_answers(col, answers)
    assert not load_setup(col).learning_steps
    assert not load_options(col).all_decks


def _retention(col: Collection, did: DeckId) -> int | None:
    deck = col.decks.get(did)
    assert deck is not None
    return deck.get("desiredRetention")


def test_rwkv_with_due_counts_sets_each_decks_retention(col: Collection) -> None:
    one, two = _deck(col, "One"), _deck(col, "Two")
    same, other = _deck(col, "One::Same"), _deck(col, "One::Other")
    deck = col.decks.get(other)
    assert deck is not None
    deck["desiredRetention"] = 80
    col.decks.update_dict(deck)

    state = page_state(col)
    assert not state["oncePerDay"]
    # the subdeck with its own does not follow its parent
    assert [
        (d["name"], d["level"], d["own"], d["preset"], d["follows"])
        for d in state["retentions"]
    ] == [
        ("One", 0, None, 90, False),
        ("Other", 1, 80, 90, False),
        ("Same", 1, None, 90, True),
        ("Two", 0, None, 90, False),
    ]
    by_id = {int(d["id"]): d for d in state["retentions"]}
    by_id[one]["own"] = 85
    by_id[other]["own"] = None
    answers = {
        **state,
        "usedAnki": True,
        "timeBased": False,
        "ankiconnect": True,
        "oncePerDay": True,
    }
    col.set_config(PULLED_TODAY_KEY, {"day": 0})
    apply_answers(col, Answers.from_json(answers))
    options = load_options(col)
    assert options.all_decks and options.once_per_day
    assert col.get_config(PULLED_TODAY_KEY, None) is None
    assert _retention(col, one) == 85
    # back to the preset, which is left alone
    for did in same, other, two:
        assert _retention(col, did) is None
    assert {d["preset"] for d in page_state(col)["retentions"]} == {90}

    # not asked, so not changed
    by_id[one]["own"] = 75
    for unasked in ({"timeBased": True}, {"useFsrs": True}):
        apply_answers(col, Answers.from_json({**answers, **unasked}))
        assert _retention(col, one) == 85


@pytest.mark.parametrize("used_anki", [True, False])
def test_retention_without_decks_applies_to_new_ones(
    col: Collection, used_anki: bool
) -> None:
    apply_answers(
        col,
        Answers(
            used_anki=used_anki,
            use_fsrs=False,
            time_based=False,
            default_retention=80,
        ),
    )
    state = page_state(col)
    assert state["defaultRetention"]["preset"] == 80
    assert [d["preset"] for d in state["retentions"]] == [80] * (not used_anki)
    did = _deck(col, "Later")
    config = col.decks.config_dict_for_deck_id(did)
    assert round(config["desiredRetention"] * 100) == 80


def test_due_counts_turn_every_time_off_but_keep_it(col: Collection) -> None:
    one = _deck(col, "One")
    answers = Answers(
        used_anki=True,
        use_fsrs=False,
        time_based=True,
        decks={one: DeckAnswer(enabled=True, minutes=50)},
    )
    apply_answers(col, answers)
    assert _budgets(col) == {one: 50}
    answers.time_based = False
    apply_answers(col, answers)
    assert not _budgets(col)

    state = page_state(col)
    assert not state["timeBased"]
    # changing back suggests the deck again, with its time
    assert state["decks"][0]["enabled"] and state["decks"][0]["minutes"] == 50


def test_fsrs_sets_dates_when_rwkv_is_chosen(col: Collection) -> None:
    # opening leaves the collection as it is, so it can't win over a newer one
    assert col.db.scalar("select count() from config where key = 'fsrs'") == 0
    did = _deck(col, "One")
    note = col.new_note(col.models.by_name("Basic"))
    note["Front"] = "front"
    col.add_note(note, did)
    col.decks.set_current(did)
    apply_answers(col, Answers(used_anki=True, use_fsrs=False, time_based=True))

    # even if another client turns it off
    col.set_config("fsrs", False)
    assert col.get_config("fsrs") is True
    card = col.sched.getCard()
    assert card is not None
    col.sched.answerCard(card, 3)
    assert col.get_card(card.id).memory_state is not None


def test_fsrs_is_used_when_chosen(col: Collection) -> None:
    did = _deck(col, "One")
    note = col.new_note(col.models.by_name("Basic"))
    note["Front"] = "front"
    col.add_note(note, did)
    col.decks.set_current(did)
    limits = col.decks.get_deck_configs_for_update(did).current_deck

    apply_answers(
        col, Answers(used_anki=False, use_fsrs=True, time_based=True, default_minutes=5)
    )
    assert col.get_config("fsrs") is True
    assert load_setup(col).use_fsrs
    assert not load_options(col).all_decks
    assert col.decks.get_deck_configs_for_update(did).current_deck == limits
    # and it can pick the cards of a time-based session
    card = col.sched.getCard()
    assert card is not None and card.nid == note.id
    assert load_settings(col).decks == {}
