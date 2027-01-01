# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import os
import tempfile

from anki.collection import CardStats
from tests.shared import getEmptyCol


def test_stats():
    col = getEmptyCol()
    col.set_config("rwkvTimeBudget", {"maxPassesPerCard": 2})
    note = col.newNote()
    note["Front"] = "foo"
    col.addNote(note)
    c = note.cards()[0]
    # card stats
    card_stats = col.card_stats_data(c.id)
    assert card_stats.note_id == note.id
    c = col.sched.getCard()
    col.sched.answerCard(c, 3)
    # due again straight away
    conf = col.decks.config_dict_for_deck_id(c.did)
    conf["desiredRetention"] = 0.99
    col.decks.save(conf)
    col.sched.answerCard(col.sched.getCard(), 2)
    card_stats = col.card_stats_data(c.id)
    assert len(card_stats.revlog) == 2


def test_graphs_empty():
    col = getEmptyCol()
    assert col.stats().report()


def test_graphs():
    dir = tempfile.gettempdir()
    col = getEmptyCol()
    g = col.stats()
    rep = g.report()
    with open(os.path.join(dir, "test.html"), "w", encoding="UTF-8") as note:
        note.write(rep)
    return


def test_card_retrievability_needs_no_memory_state():
    col = getEmptyCol()
    note = col.newNote()
    note["Front"] = "foo"
    col.addNote(note)
    card = note.cards()[0]
    # new
    assert col.card_retrievability(card.id) is None
    # RWKV-Instant predicts it without a memory state from FSRS
    col.sched.set_due_date([card.id], "0")
    card.load()
    assert card.memory_state is None
    recall = col.card_retrievability(card.id)
    assert recall is not None and 0 < recall < 1
