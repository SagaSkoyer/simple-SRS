// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.RobolectricTest
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The counterpart of the new card limit tests in qt/tests/test_time_budget.py. */
@RunWith(AndroidJUnit4::class)
class DeckNewLimitsTest : RobolectricTest() {
    private fun limits() = col.newCardLimits().associateBy { it.name }

    private fun setLimit(
        name: String,
        limit: Int?,
    ) = col.saveDeckLimits(limits().getValue(name).copy(override = limit))

    private fun deck(
        id: Long,
        name: String,
        own: Int? = null,
    ) = DeckNewLimit(id, name, preset = 20, ownRetention = own)

    @Test
    fun `a deck shows its preset's limit until it has its own`() {
        addDeck("Languages::Spanish")
        assertEquals(listOf("Languages", "Languages::Spanish"), col.newCardLimits().map { it.name })
        val preset = limits().getValue("Languages::Spanish")
        assertNull(preset.override)
        assertEquals(preset.preset, preset.limit)

        setLimit("Languages::Spanish", 0)
        assertEquals(0, limits().getValue("Languages::Spanish").limit)
        assertNull(limits().getValue("Languages").override, "other decks keep their limit")

        setLimit("Languages::Spanish", null)
        assertNull(limits().getValue("Languages::Spanish").override)
    }

    @Test
    fun `the lowest limit above a deck caps it`() {
        addDeck("A")
        addDeck("A::B")
        addDeck("A::B::C")
        setLimit("A", 30)
        setLimit("A::B", 10)
        setLimit("A::B::C", 20)
        val byName = limits()
        assertEquals("A::B", byName.getValue("A::B::C").cappingParent(byName)?.name)
        assertNull(byName.getValue("A::B").cappingParent(byName))
        assertNull(byName.getValue("A").cappingParent(byName))
    }

    @Test
    fun `a limit for today is only reported on its day`() {
        val did = addDeck("Languages")
        val deck = col.decks.getLegacy(did)!!
        deck.jsonObject.put("newLimitToday", org.json.JSONObject(mapOf("limit" to 3, "today" to col.sched.today)))
        col.decks.updateDict(deck)
        assertEquals(3, limits().getValue("Languages").today)
        assertNull(deck.newLimitOn(col.sched.today + 1))
    }

    @Test
    fun `a deck's own retention replaces its preset's`() {
        addDeck("Own")
        addDeck("Preset")
        col.saveDeckLimits(limits().getValue("Own").withRetention(82))
        assertEquals(82, limits().getValue("Own").ownRetention)
        assertEquals(90, limits().getValue("Preset").retention)
        assertNull(limits().getValue("Preset").ownRetention)
    }

    @Test
    fun `a deck with its preset's numbers follows the preset`() {
        val deck = deck(1, "A").withLimit(40).withRetention(80)
        assertEquals(40 to 80, deck.override to deck.ownRetention)
        assertEquals(deck(1, "A"), deck.withLimit(20).withRetention(90))
    }

    @Test
    fun `subdecks with the same retention as the deck above follow it`() {
        val decks =
            listOf(
                deck(1, "A", own = 80),
                deck(2, "A::B", own = 80),
                deck(3, "A::B::C", own = 80),
                deck(4, "A::D", own = 85),
                // the same number, but not as the deck above
                deck(5, "A::D::E", own = 80),
                deck(6, "F", own = 80),
            )
        assertEquals(setOf(1L, 2L, 3L), decks.retentionGroup(1))
        assertEquals(setOf(4L), decks.retentionGroup(4))
    }

    @Test
    fun `a deck shows the range of its hidden subdecks`() {
        val decks = listOf(deck(1, "A"), deck(2, "A::B", own = 80), deck(3, "A::B::C", own = 85), deck(4, "A::B::D", own = 80))

        fun spans(vararg expanded: String) = decks.shownRetentions(expanded.toSet()).mapValues { it.value.span }
        assertEquals(80 to 90, spans().getValue(1))
        assertEquals(90 to 90, spans("A").getValue(1))
        assertEquals(80 to 85, spans("A").getValue(2))
        assertEquals(80 to 80, spans("A", "A::B").getValue(2))

        val shown = decks.shownRetentions(setOf("A", "A::B"))
        // the preset's, its own, its own, and that of the deck above
        assertEquals(listOf(true, false, false, true), listOf(1L, 2L, 3L, 4L).map { shown.getValue(it).inherited })
        assertEquals(true, shown.getValue(1).spanIsPreset)
        assertEquals(false, decks.shownRetentions(emptySet()).getValue(1).spanIsPreset)
    }
}
