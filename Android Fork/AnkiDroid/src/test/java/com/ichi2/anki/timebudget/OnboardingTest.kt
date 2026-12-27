// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.core.content.edit
import androidx.core.view.allViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.DeckPicker
import com.ichi2.anki.InitialActivity
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.timebudget.OnboardingQuestion.MINUTES
import com.ichi2.anki.timebudget.OnboardingQuestion.ORDERING
import com.ichi2.anki.timebudget.OnboardingQuestion.PREDICTION
import com.ichi2.anki.timebudget.OnboardingQuestion.REASON
import com.ichi2.anki.timebudget.OnboardingQuestion.TARGET
import com.ichi2.anki.timebudget.OnboardingQuestion.USED_ANKI
import com.ichi2.anki.withDeckPicker
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The counterpart of qt/tests/test_onboarding.py. */
@RunWith(AndroidJUnit4::class)
class OnboardingTest : RobolectricTest() {
    private fun apply(answers: OnboardingAnswers) = col.applyOnboarding(answers, "Placeholder Deck")

    private fun budgets(): Map<DeckId, Int> = col.timeBudgetStatus().mapValues { it.value.budgetSecs / 60 }

    @Test
    fun `the reason decides what an Anki user is asked`() {
        val ankiUser = OnboardingAnswers(usedAnki = true)
        assertEquals(listOf(USED_ANKI, REASON, PREDICTION, ORDERING, MINUTES), ankiUser.copy(forTime = true).questions)
        assertEquals(listOf(USED_ANKI, REASON), ankiUser.copy(forTime = false).questions)
        assertEquals(
            listOf(USED_ANKI, PREDICTION, ORDERING, TARGET, MINUTES),
            OnboardingAnswers(usedAnki = false).questions,
            "a newcomer is not asked for one",
        )
    }

    @Test
    fun `the order is only asked if RWKV was chosen`() {
        val newcomer = OnboardingAnswers(usedAnki = false, learningSteps = true)
        assertTrue(ORDERING in newcomer.questions)
        assertTrue(newcomer.resolved().learningSteps)
        val fsrs = newcomer.copy(useFsrs = true)
        assertFalse(ORDERING in fsrs.questions)
        assertFalse(fsrs.resolved().learningSteps)
    }

    @Test
    fun `learning steps leave the order of decks without a time alone`() {
        apply(OnboardingAnswers(usedAnki = false, learningSteps = true))
        assertTrue(col.loadStudySetup().learningSteps)
        assertTrue(col.loadOnboardingAnswers().learningSteps)
        assertFalse(col.loadRwkvOptions().allDecks)
    }

    @Test
    fun `a reason given before going back does not affect a newcomer`() {
        val answers = OnboardingAnswers(usedAnki = false, forTime = false, useFsrs = true)
        assertEquals(answers, answers.resolved())
    }

    @Test
    fun `here only for RWKV - every deck uses it and none has a time`() {
        addDeck("One")
        // an earlier answer to a question that is no longer asked
        apply(col.loadOnboardingAnswers().copy(usedAnki = true, forTime = false, useFsrs = true))

        assertTrue(col.loadRwkvOptions().allDecks)
        assertEquals(StudySetup(usedAnki = true, useFsrs = false, defaultMinutes = null), col.loadStudySetup())
        assertTrue(budgets().isEmpty())
        assertEquals(false, col.loadOnboardingAnswers().forTime)
    }

    @Test
    fun `here for time-based study - each deck gets its time`() {
        val one = addDeck("One")
        addDeck("Two")
        val start = col.loadOnboardingAnswers()
        assertNull(start.usedAnki)
        assertEquals(listOf(true to 30, true to 30), start.decks.map { it.enabled to it.minutes })

        val decks = listOf(start.decks[0].copy(minutes = 20), start.decks[1].copy(enabled = false))
        apply(start.copy(usedAnki = true, forTime = true, decks = decks))

        assertEquals(mapOf(one to 20), budgets())
        val again = col.loadOnboardingAnswers()
        assertEquals(true, again.forTime)
        assertEquals(decks, again.decks)
    }

    @Test
    fun `changing the reason turns times off but keeps them`() {
        val one = addDeck("One")
        val start = col.loadOnboardingAnswers().copy(usedAnki = true, forTime = true)
        apply(start.copy(decks = start.decks.map { it.copy(minutes = 50) }))
        assertEquals(mapOf(one to 50), budgets())

        apply(col.loadOnboardingAnswers().copy(forTime = false))
        assertTrue(budgets().isEmpty())
        val deck = col.loadOnboardingAnswers().decks.single()
        assertEquals(true to 50, deck.enabled to deck.minutes)
    }

    @Test
    fun `a newcomer gets a deck with the default time`() {
        apply(OnboardingAnswers(usedAnki = false, defaultMinutes = 45))
        val did = assertNotNull(col.decks.idForName("Placeholder Deck"))
        assertEquals(did, col.decks.getCurrentId())
        assertEquals(45, budgets()[did])
        // decks added later start with it too
        assertEquals(45, addDeck("Later").let { budgets()[it] })
    }

    @Test
    fun `choosing FSRS works out the memory of reviewed cards without rescheduling`() {
        val card = addBasicNote().firstCard()
        val reviewed = col.sched.dayCutoff * 1000 - 10 * 86_400_000L
        col.db.execute("insert into revlog values (?,?,-1,3,5,0,2500,5000,0)", reviewed, card.id)
        col.db.execute("update cards set type=2, queue=2, ivl=5, due=?, factor=2500, reps=1 where id=?", col.sched.today + 3, card.id)
        assertNull(col.getCard(card.id).memoryState)

        apply(OnboardingAnswers(usedAnki = true, forTime = true, useFsrs = true))

        val updated = col.getCard(card.id)
        assertNotNull(updated.memoryState)
        assertEquals(col.sched.today + 3, updated.due)
        assertTrue(col.loadStudySetup().useFsrs)
        assertFalse(col.loadRwkvOptions().allDecks)
    }

    @Test
    fun `not needed once set up on any device`() {
        assertTrue(col.needsOnboarding())
        col.saveRwkvOptions(RwkvOptions(allDecks = true))
        assertFalse(col.needsOnboarding())
    }

    @Test
    fun `the first use asks, and choosing RWKV skips the other questions`() {
        withOnboarding { dialog ->
            assertFalse(dialog.next.isEnabled, "nothing is picked for the user")
            dialog.pick(R.string.onboarding_yes)
            dialog.next.performClick()
            assertFalse(dialog.next.isEnabled)
            dialog.pick(R.string.onboarding_reason_rwkv)
            assertEquals(getString(R.string.onboarding_finish), dialog.next.text)
            dialog.next.performClick()
            advanceRobolectricLooperUntil { !col.needsOnboarding() }
            advanceRobolectricLooperUntil { onboarding() == null }

            assertTrue(col.loadRwkvOptions().allDecks)
            assertNull(col.loadStudySetup().defaultMinutes)
        }
    }

    @Test
    fun `someone who logged in to AnkiWeb is not asked whether they used Anki`() {
        withOnboarding(hasAnkiWeb = true) { dialog ->
            assertEquals(getString(R.string.onboarding_reason), dialog.requireView().findViewById<TextView>(R.id.question).text)
            dialog.pick(R.string.onboarding_reason_rwkv)
            dialog.next.performClick()
            advanceRobolectricLooperUntil { !col.needsOnboarding() }
            assertEquals(true, col.loadStudySetup().usedAnki)

            // answering again asks everything
            advanceRobolectricLooperUntil { onboarding() == null }
            OnboardingDialog.show(this)
            advanceRobolectricLooperUntil { onboarding()?.isDrawn() == true }
            assertEquals(
                getString(R.string.onboarding_used_anki),
                onboarding()!!.requireView().findViewById<TextView>(R.id.question).text,
            )
        }
    }

    @Test
    fun `an unusable time is refused`() {
        withOnboarding { dialog ->
            dialog.pick(R.string.onboarding_yes)
            dialog.next.performClick()
            dialog.pick(R.string.onboarding_reason_time)
            // past the questions on pulling and ordering cards
            repeat(3) { dialog.next.performClick() }
            val field = dialog.views().filterIsInstance<EditText>().single()
            field.setText("0")
            dialog.next.performClick()
            assertNotNull(field.error)
            assertTrue(col.needsOnboarding())

            field.setText("25")
            dialog.next.performClick()
            advanceRobolectricLooperUntil { col.loadStudySetup().defaultMinutes == 25 }
        }
    }

    @Test
    fun `closing the questions is remembered`() {
        withOnboarding { dialog ->
            (dialog.requireDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            advanceRobolectricLooperUntil { onboarding() == null }
            assertTrue(col.needsOnboarding())
            onWindowFocusChanged(true)
            repeat(20) {
                Thread.sleep(10)
                advanceRobolectricLooper()
            }
            assertNull(onboarding())
        }
    }

    private fun OnboardingDialog.isDrawn(): Boolean {
        val content = view?.findViewById<ViewGroup>(R.id.content) ?: return false
        return content.childCount > 0
    }

    private fun OnboardingDialog.views(): Sequence<View> = requireView().allViews

    private val OnboardingDialog.next: TextView
        get() = requireView().findViewById(R.id.next_button)

    private fun OnboardingDialog.pick(title: Int) {
        views().filterIsInstance<TextView>().single { it.text.toString() == getString(title) }.performClick()
    }

    private fun DeckPicker.onboarding() = supportFragmentManager.findFragmentByTag(OnboardingDialog.TAG) as? OnboardingDialog

    private fun withOnboarding(
        hasAnkiWeb: Boolean = false,
        block: DeckPicker.(OnboardingDialog) -> Unit,
    ) {
        InitialActivity.setUpgradedToLatestVersion(getPreferences())
        withDeckPicker(deckCount = 0) { deckPicker ->
            getPreferences().edit {
                remove(OnboardingDialog.PREF_SEEN)
                putBoolean(OnboardingDialog.PREF_HAS_ANKIWEB, hasAnkiWeb)
            }
            // Robolectric doesn't give the window focus
            deckPicker.onWindowFocusChanged(true)
            advanceRobolectricLooperUntil(lazyMessage = { "the questions should be shown" }) {
                deckPicker.onboarding()?.isDrawn() == true
            }
            deckPicker.block(deckPicker.onboarding()!!)
        }
    }
}
