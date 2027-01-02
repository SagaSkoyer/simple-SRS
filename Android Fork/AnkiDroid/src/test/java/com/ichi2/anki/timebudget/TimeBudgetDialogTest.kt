// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.CollectionManager.TR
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

    private fun DeckPicker.openSettings(): AlertDialog {
        showTimeBudgetDialog {}
        advanceRobolectricLooper()
        return latestDialog()
    }

    private fun AlertDialog.method(deck: String) = described(TR.qtMiscTimeBudgetMethod() + ": " + deck) as Spinner

    private fun AlertDialog.texts() =
        window!!
            .decorView.allViews
            .filterIsInstance<TextView>()
            .filter { it.isShown }
            .map { it.text.toString() }

    private fun AlertDialog.save() {
        getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        advanceRobolectricLooper()
    }

    @Test
    fun `a deck's method decides whether its time or its retention is shown and saved`() {
        val deck = addDeck("Languages")
        col.saveStudySetup(StudySetup(usedAnki = true, defaultMinutes = 25))
        val retention =
            TR.qtMiscTimeBudgetConfigurationRetention(
                col
                    .newCardLimits()
                    .single()
                    .retention
                    .toString(),
            )
        withDeckPicker(deckCount = 1) { deckPicker ->
            var settings = deckPicker.openSettings()
            // the default time from the onboarding applies to a deck without settings of its own
            assertEquals(0, settings.method("Languages").selectedItemPosition)
            assertFalse(retention in settings.texts())
            settings.save()
            assertNull(col.loadTimeBudgetSettings().decks[deck], "an untouched deck keeps following the default")

            settings = deckPicker.openSettings()
            settings.method("Languages").setSelection(1)
            advanceRobolectricLooper()
            assertTrue(retention in settings.texts())
            settings.save()
            assertEquals(
                false,
                col
                    .loadTimeBudgetSettings()
                    .decks
                    .getValue(deck)
                    .enabled,
            )
        }
    }

    @Test
    fun `the cap on total reviews is saved`() {
        addDeck("Languages")
        withDeckPicker(deckCount = 1) { deckPicker ->
            val settings = deckPicker.openSettings()
            val label =
                settings.window!!
                    .decorView.allViews
                    .filterIsInstance<TextView>()
                    .single { it.text.toString() == TR.qtMiscTimeBudgetMaxTotalReviews() }
            val field = (label.parent as ViewGroup).allViews.filterIsInstance<EditText>().single()
            field.setText("4")
            settings.save()
            assertEquals(4, col.loadTimeBudgetSettings().maxTotalReviewsPerCard)
        }
    }
}
