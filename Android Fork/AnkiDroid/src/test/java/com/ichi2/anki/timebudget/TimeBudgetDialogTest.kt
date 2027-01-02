// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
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

    private fun AlertDialog.newLimit(deck: String) = described(TR.qtMiscTimeBudgetNewLimitEdit(deck)) as EditText

    private fun AlertDialog.retention(deck: String) = described(TR.qtMiscTimeBudgetRetentionEdit(deck)) as EditText

    private fun AlertDialog.expand(
        deckPicker: DeckPicker,
        deck: String,
    ) = described(deckPicker.getString(R.string.time_budget_show_subdecks, deck)).performClick()

    private fun AlertDialog.collapse(
        deckPicker: DeckPicker,
        deck: String,
    ) = described(deckPicker.getString(R.string.time_budget_hide_subdecks, deck)).performClick()

    private fun saved(name: String) = col.newCardLimits().single { it.name == name }

    @Test
    fun `new card limits are only saved with the dialog`() {
        addDeck("Languages::Spanish")
        addDeck("Other")
        val preset = saved("Other").preset
        withDeckPicker(deckCount = 2) { deckPicker ->
            var settings = deckPicker.openSettings()
            assertFalse(settings.newLimit("Spanish").isShown, "subdecks start hidden")
            settings.expand(deckPicker, "Languages")
            assertTrue(settings.newLimit("Spanish").isShown)
            settings.newLimit("Spanish").setText("55")
            settings.newLimit("Languages").setText("40")
            val capped = deckPicker.getString(R.string.time_budget_new_limit_capped, 40, "Languages")
            assertTrue(capped in settings.texts())
            settings.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            advanceRobolectricLooper()
            assertNull(saved("Languages::Spanish").override, "Cancel drops the changes")

            settings = deckPicker.openSettings()
            settings.expand(deckPicker, "Languages")
            settings.newLimit("Other").setText("1")
            settings.newLimit("Other").setText(preset.toString())
            settings.newLimit("Spanish").setText("")
            settings.save()
            assertTrue(settings.isShowing, "an empty limit is refused")
            settings.newLimit("Spanish").setText("55")
            settings.save()
            assertFalse(settings.isShowing)
            assertEquals(55, saved("Languages::Spanish").override)
            assertNull(saved("Languages").override)
            assertNull(saved("Other").override, "the preset's number follows the preset")
        }
    }

    @Test
    fun `subdecks follow the desired retention above them`() {
        addDeck("Languages::Spanish")
        addDeck("Other")
        withDeckPicker(deckCount = 2) { deckPicker ->
            val settings = deckPicker.openSettings()
            val parent = settings.retention("Languages")
            val child = settings.retention("Spanish")
            assertEquals(INHERITED_ALPHA, parent.alpha)
            // as typed, one digit after the other
            for (text in listOf("9", "", "8", "80")) parent.setText(text)
            assertEquals("80", child.text.toString())
            assertEquals(1f, parent.alpha)

            settings.expand(deckPicker, "Languages")
            assertEquals(INHERITED_ALPHA, child.alpha, "it follows the deck above")
            child.setText("85")
            assertEquals("80", parent.text.toString())
            assertEquals(1f, child.alpha)
            // passing the subdeck's number does not take it along
            parent.setText("85")
            parent.setText("87")
            assertEquals("85", child.text.toString())

            // a number that is not accepted does not stay behind in a hidden field
            child.setText("5")
            settings.collapse(deckPicker, "Languages")
            assertEquals("85", child.text.toString())
            assertFalse(parent.isShown)
            val span =
                settings.window!!
                    .decorView.allViews
                    .filterIsInstance<TextView>()
                    .single { it.text.toString() == TR.qtMiscTimeBudgetConfigurationRetentionRange("85", "87") }
            assertTrue(span.isShown)
            span.performClick()
            assertTrue(parent.isShown && child.isShown, "the range opens the subdecks")

            settings.save()
            assertEquals(87, saved("Languages").ownRetention)
            assertEquals(85, saved("Languages::Spanish").ownRetention)
            assertNull(saved("Other").ownRetention)
        }
    }

    @Test
    fun `a deck is studied on the ticked days, and overrides that are not shown are kept`() {
        val deck = addDeck("Languages")
        col.saveTimeBudgetSettings(
            TimeBudgetSettings(decks = mapOf(deck to DeckBudget(overrides = DeckOverrides(minDr = 50)))),
        )
        withDeckPicker(deckCount = 1) { deckPicker ->
            val settings = deckPicker.openSettings()
            val cog = settings.described(deckPicker.getString(R.string.time_budget_overrides_open, "Languages"))
            assertEquals(FADED_ALPHA, cog.alpha)
            cog.performClick()
            advanceRobolectricLooper()
            val page = latestDialog()
            val days =
                page.window!!
                    .decorView.allViews
                    .filterIsInstance<CheckBox>()
                    .toList()
            assertEquals(List(WEEKDAYS) { true }, days.map { it.isChecked })
            days.first().performClick()
            days.last().performClick()
            page.save()
            assertEquals(1f, cog.alpha)
            // the time can still be changed in the list
            val label = deckPicker.getString(R.string.time_budget_minutes) + ": Languages"
            (settings.described(label) as EditText).setText("20")
            settings.save()

            val stored = col.timeBudgetSettingsJson().getJSONObject("decks").getJSONObject(deck.toString())
            assertEquals(20, stored.getInt("minutes"))
            val overrides = stored.getJSONObject("overrides")
            assertEquals("[0,20,20,20,20,20,0]", overrides.getJSONArray("weekdayMinutes").toString())
            assertEquals(50, overrides.getInt("minDr"))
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
            .toList()

    private fun AlertDialog.textView(text: String) =
        window!!
            .decorView.allViews
            .filterIsInstance<TextView>()
            .single { it.text.toString() == text }

    private fun AlertDialog.save() {
        getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        advanceRobolectricLooper()
    }

    @Test
    fun `a deck's method decides whether its time or its retention is shown and saved`() {
        val deck = addDeck("Languages")
        col.saveStudySetup(StudySetup(usedAnki = true, defaultMinutes = 25))
        withDeckPicker(deckCount = 1) { deckPicker ->
            var settings = deckPicker.openSettings()
            // the default time from the onboarding applies to a deck without settings of its own
            assertEquals(0, settings.method("Languages").selectedItemPosition)
            assertFalse(settings.retention("Languages").isShown)
            settings.save()
            assertNull(col.loadTimeBudgetSettings().decks[deck], "an untouched deck keeps following the default")

            settings = deckPicker.openSettings()
            settings.method("Languages").setSelection(1)
            advanceRobolectricLooper()
            assertTrue(settings.retention("Languages").isShown)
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
    fun `the card order is at the top of the advanced settings`() {
        addDeck("Languages")
        withDeckPicker(deckCount = 1) { deckPicker ->
            val settings = deckPicker.openSettings()
            val title = deckPicker.getString(R.string.time_budget_default_order)
            assertFalse(title in settings.texts())
            settings.textView(deckPicker.getString(R.string.time_budget_show_advanced)).performClick()
            val texts = settings.texts().dropWhile { it != title }
            val order =
                listOf(
                    R.string.time_budget_new_cards,
                    R.string.time_budget_first_review,
                    R.string.time_budget_re_review,
                    R.string.time_budget_re_review_passed,
                ).mapIndexed { index, label -> "${index + 1}. ${deckPicker.getString(label)}" }
            assertEquals(order, texts.filter { it in order })
            val override = texts.indexOf(TR.qtMiscTimeBudgetNewThenByRecall())
            val limits = texts.indexOf(deckPicker.getString(R.string.time_budget_max_reviews))
            assertTrue(override in 1 until limits)
        }
    }

    @Test
    fun `an invalid range opens its section`() {
        addDeck("Languages")
        withDeckPicker(deckCount = 1) { deckPicker ->
            val settings = deckPicker.openSettings()
            val label = settings.textView(deckPicker.getString(R.string.time_budget_min_dr))
            settings.textView(deckPicker.getString(R.string.time_budget_show_advanced)).performClick()
            val toggle = settings.textView(deckPicker.getString(R.string.time_budget_time_ranges))
            assertTrue(toggle.isShown)
            assertFalse(label.isShown, "the ranges have a section of their own")
            toggle.performClick()
            assertTrue(label.isShown)
            toggle.performClick()

            val field = (label.parent as ViewGroup).allViews.filterIsInstance<EditText>().single()
            field.setText("97")
            settings.save()
            assertTrue(settings.isShowing)
            assertTrue(field.isShown)
            assertEquals(deckPicker.getString(R.string.time_budget_min_above_max), field.error.toString())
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
