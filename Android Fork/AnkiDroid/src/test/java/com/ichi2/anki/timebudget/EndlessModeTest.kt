// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.scheduler.CardAnswer.Rating
import anki.scheduler.copy
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.DeckPicker
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.withDeckPicker
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The endless (∞) mode, and its settings. The scheduling is tested in rslib. */
@RunWith(AndroidJUnit4::class)
class EndlessModeTest : RobolectricTest() {
    private class Options(
        val dialog: AlertDialog,
    ) {
        private val views = dialog.window!!.decorView.allViews
        val endless = views.filterIsInstance<CheckBox>().single { it.text == TR.qtMiscRwkvEndlessMode() }
        val caps = views.filterIsInstance<EditText>().toList()

        /** The opacity the caps are shown with. */
        val capsAlpha get() = generateSequence(caps.first() as View) { it.parent as? View }.minOf { it.alpha }

        fun press(button: Int) {
            dialog.getButton(button).performClick()
            advanceRobolectricLooper()
        }
    }

    private fun DeckPicker.openOptions(): Options {
        showRwkvOptionsDialog {}
        advanceRobolectricLooper()
        return Options(ShadowDialog.getLatestDialog() as AlertDialog)
    }

    @Test
    fun `the caps are infinite by default, and saved with OK only`() =
        withDeckPicker(deckCount = 1) { deckPicker ->
            val cancelled = deckPicker.openOptions()
            assertFalse(cancelled.endless.isShown, "the advanced options start hidden")
            assertFalse(cancelled.endless.isChecked)
            assertEquals(listOf("", ""), cancelled.caps.map { it.text.toString() })
            assertEquals(listOf("∞", "∞"), cancelled.caps.map { it.hint.toString() })
            cancelled.endless.performClick()
            cancelled.caps[0].setText("3")
            cancelled.press(AlertDialog.BUTTON_NEGATIVE)
            assertFalse(col.endlessMode())
            assertEquals(EndlessCaps(), col.endlessCaps())

            val saved = deckPicker.openOptions()
            saved.endless.performClick()
            saved.caps[0].setText("3")
            saved.press(AlertDialog.BUTTON_POSITIVE)
            assertTrue(col.endlessMode())
            assertEquals(EndlessCaps(firstDay = 3, laterDays = 99_999), col.endlessCaps())

            val reopened = deckPicker.openOptions()
            assertTrue(reopened.endless.isChecked)
            assertEquals(listOf("3", ""), reopened.caps.map { it.text.toString() })
        }

    @Test
    fun `a cap of 0 is an error and saves nothing`() =
        withDeckPicker(deckCount = 1) { deckPicker ->
            val options = deckPicker.openOptions()
            options.endless.performClick()
            options.caps[1].setText("0")
            options.press(AlertDialog.BUTTON_POSITIVE)
            assertNotNull(options.caps[1].error)
            assertTrue(options.caps[1].isShown, "the advanced options are shown with the error")
            assertTrue(options.dialog.isShowing)
            assertFalse(col.endlessMode())

            options.caps[1].setText("")
            options.press(AlertDialog.BUTTON_POSITIVE)
            assertFalse(options.dialog.isShowing)
            assertTrue(col.endlessMode())
            assertEquals(EndlessCaps(), col.endlessCaps())
        }

    @Test
    fun `a cap of 0 saved by an older version is no limit`() {
        col.setEndlessCaps(EndlessCaps(firstDay = 0, laterDays = 2))
        assertEquals(EndlessCaps(firstDay = 99_999, laterDays = 2), col.endlessCaps())
    }

    @Test
    fun `the caps are faded unless the mode is on`() =
        withDeckPicker(deckCount = 1) { deckPicker ->
            val options = deckPicker.openOptions()
            assertEquals(0.5f, options.capsAlpha)
            options.endless.performClick()
            assertEquals(1f, options.capsAlpha)
            options.endless.performClick()
            assertEquals(0.5f, options.capsAlpha)
        }

    @Test
    fun `decks show their lowest recall until their cards are at the cap`() {
        val did = addDeck("Deck")
        val note = addBasicNote()
        note.firstCard().update { this.did = did }
        col.decks.select(did)
        val card = col.sched.card!!
        val answer = col.sched.buildAnswer(card, col.backend.getSchedulingStates(card.id), Rating.GOOD)
        // the backend goes by the real time, which is mocked here
        col.sched.answerCard(answer.copy { answeredAtMillis = System.currentTimeMillis() })
        col.setEndlessMode(true)

        fun badge(checkDone: Boolean): TimeBudgetBadge {
            val tree = col.sched.deckDueTree()
            return tree.timeBudgetBadges(col.timeBudgetStatus(checkDone)).getValue(did)
        }

        val badge = badge(checkDone = true)
        assertTrue(badge.endless && badge.hasStatus)
        assertNotNull(badge.lowestRecall)
        assertNotNull(col.lowestQueuedRecall())
        assertNull(col.remainingTimeBudgetSecs(did))

        // kept until it is worked out again
        val unknown = mapOf(did to badge(checkDone = false))
        assertEquals("–", formatRecall(unknown.getValue(did).lowestRecall))
        assertEquals(badge.lowestRecall, unknown.keepingLowestRecalls(mapOf(did to badge)).getValue(did).lowestRecall)

        // introduced today, so only the first cap applies
        col.setEndlessCaps(EndlessCaps(laterDays = 1))
        assertTrue(badge(checkDone = true).hasStatus)
        col.setEndlessCaps(EndlessCaps(firstDay = 1))
        assertFalse(badge(checkDone = true).hasStatus)
        assertNull(col.lowestQueuedRecall())
        assertTrue(col.congratsPageNeeded())
    }
}
