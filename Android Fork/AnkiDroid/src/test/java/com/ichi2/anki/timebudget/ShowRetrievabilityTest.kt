// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.widget.CheckBox
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.core.view.isVisible
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.scheduler.CardAnswer.Rating
import anki.scheduler.copy
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.R
import com.ichi2.anki.ReviewerTest
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.libanki.Card
import com.ichi2.anki.previewer.CardViewerActivity
import com.ichi2.anki.ui.windows.reviewer.ReviewerFragment
import com.ichi2.anki.withDeckPicker
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Showing each card's predicted recall (R%) while reviewing. */
@RunWith(AndroidJUnit4::class)
class ShowRetrievabilityTest : RobolectricTest() {
    override fun getCollectionStorageMode() = CollectionStorageMode.IN_MEMORY_WITH_MEDIA

    /** A card that was answered, and is shown again straight away in the ∞ mode. */
    private fun addReviewedCard(): Card {
        addBasicNote()
        val card = col.sched.card!!
        val answer = col.sched.buildAnswer(card, col.backend.getSchedulingStates(card.id), Rating.GOOD)
        // the backend goes by the real time, which is mocked here
        col.sched.answerCard(answer.copy { answeredAtMillis = System.currentTimeMillis() })
        col.setEndlessMode(true)
        return col.getCard(card.id)
    }

    @Test
    fun `the option is off by default, and saved with OK only`() =
        withDeckPicker(deckCount = 1) { deckPicker ->
            fun toggleAndPress(button: Int) {
                deckPicker.showRwkvOptionsDialog {}
                advanceRobolectricLooper()
                val dialog = ShadowDialog.getLatestDialog() as AlertDialog
                dialog.window!!
                    .decorView.allViews
                    .filterIsInstance<CheckBox>()
                    .single { it.text == TR.qtMiscRwkvShowRetrievability() }
                    .performClick()
                dialog.getButton(button).performClick()
                advanceRobolectricLooper()
            }

            assertFalse(col.showRetrievability())
            toggleAndPress(AlertDialog.BUTTON_NEGATIVE)
            assertFalse(col.showRetrievability())
            toggleAndPress(AlertDialog.BUTTON_POSITIVE)
            assertTrue(col.showRetrievability())
            toggleAndPress(AlertDialog.BUTTON_POSITIVE)
            assertFalse(col.showRetrievability())
        }

    @Test
    fun `the label is the recall, or says that the card is new`() {
        val reviewed = addReviewedCard()
        val new = addBasicNote("new", "card").firstCard()
        assertNull(col.recallLabel(reviewed))

        col.setShowRetrievability(true)
        // not compared with an exact value, as the recall falls by the second after an answer
        val label = col.recallLabel(reviewed)
        assertTrue(label!!.matches(PERCENT), "was '$label'")
        assertEquals(TR.qtMiscRwkvRetrievabilityNew(), col.recallLabel(new))
    }

    @Test
    fun `the new study screen shows the recall if the option is on`() {
        addReviewedCard()
        assertFalse(recallInNewStudyScreen().isVisible)

        col.setShowRetrievability(true)
        val recall = recallInNewStudyScreen()
        assertTrue(recall.isVisible)
        assertTrue(recall.text.matches(PERCENT), "was '${recall.text}'")
    }

    private fun recallInNewStudyScreen(): TextView {
        lateinit var view: TextView
        runTest {
            val intent = ReviewerFragment.getIntent(targetContext)
            Robolectric.buildActivity(CardViewerActivity::class.java, intent).use { controller ->
                controller.setup()
                advanceUntilIdle()
                val fragment = controller.get().fragment as ReviewerFragment
                fragment.viewModel.onPageFinished(false)
                advanceUntilIdle()
                view = fragment.requireView().findViewById(R.id.recall)
            }
        }
        return view
    }

    @Test
    fun `the classic study screen shows the recall if the option is on`() {
        addReviewedCard()

        fun recall(): CharSequence {
            val reviewer = ReviewerTest.startReviewer(this)
            advanceRobolectricLooper()
            return reviewer.findViewById<TextView>(R.id.recall).text
        }
        assertEquals("", recall().toString())
        col.setShowRetrievability(true)
        val recall = recall()
        assertTrue(recall.matches(PERCENT), "was '$recall'")
    }

    companion object {
        private val PERCENT = Regex("""\d{1,3}%""")
    }
}
