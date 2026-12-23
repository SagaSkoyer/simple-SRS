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

    @Test
    fun `a deck shows its preset's limit until it has its own`() {
        val child = addDeck("Languages::Spanish")
        assertEquals(listOf("Languages", "Languages::Spanish"), col.newCardLimits().map { it.name })
        val preset = limits().getValue("Languages::Spanish")
        assertNull(preset.override)
        assertEquals(preset.preset, preset.limit)

        col.setNewCardLimit(child, 0)
        assertEquals(0, limits().getValue("Languages::Spanish").limit)
        assertNull(limits().getValue("Languages").override, "other decks keep their limit")

        col.setNewCardLimit(child, null)
        assertNull(limits().getValue("Languages::Spanish").override)
    }

    @Test
    fun `the lowest limit above a deck caps it`() {
        val top = addDeck("A")
        val middle = addDeck("A::B")
        val leaf = addDeck("A::B::C")
        col.setNewCardLimit(top, 30)
        col.setNewCardLimit(middle, 10)
        col.setNewCardLimit(leaf, 20)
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
}
