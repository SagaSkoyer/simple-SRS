// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.DeckPicker
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.withDeckPicker
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The counterpart of the dialog tests in qt/tests/test_time_budget.py. */
@RunWith(AndroidJUnit4::class)
class TimeBudgetDialogTest : RobolectricTest() {
    private fun latestDialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun AlertDialog.described(description: String): View =
        window!!.decorView.allViews.single { it.contentDescription == description }

    private fun DeckPicker.limitDescription(
        deck: String,
        limit: Int,
    ) = getString(R.string.time_budget_new_limit_edit, deck, limit)

    private fun ownLimit(name: String) = col.newCardLimits().single { it.name == name }.override

    @Test
    fun `a subdeck's limit can be shown, changed and reset`() {
        val parent = addDeck("Languages")
        addDeck("Languages::Spanish")
        col.setNewCardLimit(parent, 40)
        withDeckPicker(deckCount = 2) { deckPicker ->
            deckPicker.showTimeBudgetDialog {}
            advanceRobolectricLooper()
            val settings = latestDialog()
            val preset = col.newCardLimits().last().preset
            val limit = settings.described(deckPicker.limitDescription("Spanish", preset))
            assertFalse(limit.isShown, "subdecks start hidden")
            settings.described(deckPicker.getString(R.string.time_budget_show_subdecks, "Languages")).performClick()
            assertTrue(limit.isShown)

            limit.performClick()
            advanceRobolectricLooper()
            val editor = latestDialog()
            val field =
                editor.window!!
                    .decorView.allViews
                    .filterIsInstance<EditText>()
                    .single()
            field.setText("")
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertTrue(editor.isShowing, "an empty limit is refused")
            field.setText("55")
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            advanceRobolectricLooper()
            assertEquals(55, ownLimit("Languages::Spanish"))
            assertEquals(deckPicker.limitDescription("Spanish", 55), limit.contentDescription)
            assertTrue(settings.isShowing)

            limit.performClick()
            advanceRobolectricLooper()
            latestDialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            advanceRobolectricLooper()
            assertNull(ownLimit("Languages::Spanish"))
        }
    }

    @Test
    fun `decks follow the default time until they are changed`() {
        val one = addDeck("One")
        addDeck("Two")
        col.saveStudySetup(StudySetup(usedAnki = false, defaultMinutes = 45))
        withDeckPicker(deckCount = 0) { deckPicker ->
            deckPicker.showTimeBudgetDialog {}
            advanceRobolectricLooper()
            val dialog = latestDialog()

            fun minutes(deck: String) = dialog.described(deckPicker.getString(R.string.time_budget_minutes) + ": $deck") as EditText
            assertTrue(minutes("One").isShown, "the deck is enabled")
            assertEquals("45", minutes("Two").text.toString())
            minutes("One").setText("10")
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            advanceRobolectricLooperUntil { col.loadTimeBudgetSettings().decks.isNotEmpty() }
            assertEquals(mapOf(one to DeckBudget(minutes = 10)), col.loadTimeBudgetSettings().decks)
        }
    }
}
