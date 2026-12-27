// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.core.content.edit
import androidx.core.view.allViews
import androidx.core.view.isVisible
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.DeckPicker
import com.ichi2.anki.InitialActivity
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.timebudget.OnboardingQuestion.MINUTES
import com.ichi2.anki.timebudget.OnboardingQuestion.ORDERING
import com.ichi2.anki.timebudget.OnboardingQuestion.PREDICTION
import com.ichi2.anki.timebudget.OnboardingQuestion.PULL
import com.ichi2.anki.timebudget.OnboardingQuestion.RETENTION
import com.ichi2.anki.timebudget.OnboardingQuestion.TARGET
import com.ichi2.anki.timebudget.OnboardingQuestion.USED_ANKI
import com.ichi2.anki.withDeckPicker
import org.json.JSONObject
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
    fun `only someone who has used Anki is asked how to pull and order cards`() {
        val ankiUser = OnboardingAnswers(usedAnki = true)
        assertEquals(listOf(USED_ANKI, PREDICTION, ORDERING, TARGET, MINUTES), ankiUser.questions)
        assertEquals(listOf(USED_ANKI, TARGET, MINUTES), OnboardingAnswers(usedAnki = false).questions)
    }

    @Test
    fun `a newcomer gets RWKV whatever was answered before`() {
        for (useFsrs in listOf(true, false)) {
            val answers = OnboardingAnswers(usedAnki = false, useFsrs = useFsrs, learningSteps = true).resolved()
            assertFalse(answers.useFsrs)
            assertFalse(answers.learningSteps)
        }
    }

    @Test
    fun `the order is only asked if RWKV was chosen`() {
        val rwkv = OnboardingAnswers(usedAnki = true, learningSteps = true)
        assertTrue(ORDERING in rwkv.questions)
        assertTrue(rwkv.resolved().learningSteps)
        val fsrs = rwkv.copy(useFsrs = true)
        assertFalse(ORDERING in fsrs.questions)
        assertFalse(fsrs.resolved().learningSteps)
    }

    @Test
    fun `only RWKV without a study time asks how to calculate due cards`() {
        val classic = OnboardingAnswers(usedAnki = true, timeBased = false)
        assertEquals(listOf(USED_ANKI, PREDICTION, ORDERING, TARGET, PULL, RETENTION), classic.questions)
        assertEquals(listOf(USED_ANKI, PREDICTION, TARGET), classic.copy(useFsrs = true).questions)
        // an earlier choice of FSRS does not count for a newcomer
        assertEquals(listOf(USED_ANKI, TARGET, PULL, RETENTION), classic.copy(usedAnki = false, useFsrs = true).questions)
    }

    @Test
    fun `each deck gets its desired retention`() {
        val one = addDeck("One")
        val two = addDeck("Two")
        val same = addDeck("One::Same")
        val sub = addDeck("One::Same::Sub")
        val other = addDeck("One::Other")
        col.decks.updateDict(col.decks.getLegacy(other)!!.apply { desiredRetention = 80 })
        col.config.set(PULLED_TODAY_KEY, JSONObject().put("day", 0))

        val start = col.loadOnboardingAnswers().copy(usedAnki = true, timeBased = false, oncePerDay = true)
        val decks = start.retentions
        assertEquals(listOf("One", "Other", "Same", "Sub", "Two"), decks.map { it.name })
        assertEquals(listOf(0, 1, 1, 2, 0), decks.map { it.level })
        assertEquals(listOf(null, 80, null, null, null), decks.map { it.own })
        assertEquals(setOf(90), decks.map { it.preset }.toSet())
        // not the one that is different already
        assertEquals(listOf(false, false, true, true, false), decks.map { it.follows })
        apply(start.copy(retentions = decks.withRetention(0, 85)))

        assertEquals(RwkvOptions(allDecks = true, oncePerDay = true), col.loadRwkvOptions())
        assertEquals(0, col.config.getObject(PULLED_TODAY_KEY, JSONObject()).length())

        fun retentions() = listOf(one, same, sub, other, two).map { col.decks.getLegacy(it)!!.desiredRetention }
        assertEquals(listOf(85, 85, 85, 80, null), retentions())

        // back to the preset, which was left alone; a changed subdeck stops following
        val again = col.loadOnboardingAnswers()
        apply(again.copy(retentions = again.retentions.withRetention(2, 75).withRetention(0, null)))
        assertEquals(listOf(null, 75, 75, 80, null), retentions())
        val presets = col.loadOnboardingAnswers().retentions.map { it.preset }
        assertEquals(setOf(90), presets.toSet())

        // not asked, so not changed
        apply(again.copy(timeBased = true, retentions = again.retentions.withRetention(0, 70)))
        assertEquals(listOf(null, 75, 75, 80, null), retentions())
    }

    @Test
    fun `subdecks are shown when expanded, and follow their parent`() {
        addDeck("One")
        addDeck("One::Sub")
        withOnboarding { dialog ->
            dialog.pick(R.string.onboarding_yes)
            repeat(3) { dialog.next.performClick() }
            dialog.pick(R.string.onboarding_due_counts)
            repeat(2) { dialog.next.performClick() }

            fun field(name: String) = dialog.views().filterIsInstance<EditText>().single { it.contentDescription == name }

            fun isShown(name: String) = (field(name).parent as View).isVisible
            assertEquals("" to "90", field("One").text.toString() to field("One").hint)
            assertFalse(isShown("Sub"))
            field("One").setText("85")
            assertEquals("85", field("Sub").text.toString())
            // a problem in a hidden row is brought into view
            field("Sub").setText("5")
            dialog.next.performClick()
            assertTrue(isShown("Sub"))
            assertNotNull(field("Sub").error)
            dialog
                .views()
                .single { it.contentDescription == getString(R.string.time_budget_hide_subdecks, "One") }
                .performClick()
            assertFalse(isShown("Sub"))
            field("Sub").setText("")
            field("One").setText("80")
            assertEquals("", field("Sub").text.toString())
        }
    }

    @Test
    fun `without decks, the desired retention is for new ones`() {
        apply(OnboardingAnswers(usedAnki = true, timeBased = false, defaultRetention = 80))
        val did = addDeck("Later")
        assertEquals(0.8, col.decks.configDictForDeckId(did).desiredRetention, 0.001)
    }

    @Test
    fun `learning steps are kept with RWKV picking the cards`() {
        apply(OnboardingAnswers(usedAnki = true, learningSteps = true))
        assertTrue(col.loadStudySetup().learningSteps)
        assertTrue(col.loadOnboardingAnswers().learningSteps)
        assertTrue(col.loadRwkvOptions().allDecks)
    }

    @Test
    fun `RWKV with classic study - every deck uses it and none has a time`() {
        addDeck("One")
        apply(col.loadOnboardingAnswers().copy(usedAnki = true, timeBased = false))

        assertTrue(col.loadRwkvOptions().allDecks)
        assertEquals(StudySetup(usedAnki = true, useFsrs = false, defaultMinutes = null), col.loadStudySetup())
        assertTrue(budgets().isEmpty())
        assertFalse(col.loadOnboardingAnswers().timeBased)
    }

    @Test
    fun `time-based study - each deck gets its time`() {
        val one = addDeck("One")
        addDeck("Two")
        val start = col.loadOnboardingAnswers()
        assertNull(start.usedAnki)
        assertEquals(listOf(true to 30, true to 30), start.decks.map { it.enabled to it.minutes })

        val decks = listOf(start.decks[0].copy(minutes = 20), start.decks[1].copy(enabled = false))
        apply(start.copy(usedAnki = true, decks = decks))

        assertEquals(mapOf(one to 20), budgets())
        val again = col.loadOnboardingAnswers()
        assertTrue(again.timeBased)
        assertEquals(decks, again.decks)
    }

    @Test
    fun `changing to classic study turns times off but keeps them`() {
        val one = addDeck("One")
        val start = col.loadOnboardingAnswers().copy(usedAnki = true)
        apply(start.copy(decks = start.decks.map { it.copy(minutes = 50) }))
        assertEquals(mapOf(one to 50), budgets())

        apply(col.loadOnboardingAnswers().copy(timeBased = false))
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

        apply(OnboardingAnswers(usedAnki = true, useFsrs = true))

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
    fun `the first use asks, and classic study needs no time`() {
        withOnboarding { dialog ->
            assertFalse(dialog.next.isEnabled, "nothing is picked for the user")
            dialog.pick(R.string.onboarding_yes)
            dialog.next.performClick()
            // RWKV pulls and orders the cards unless something else is picked
            repeat(2) { dialog.next.performClick() }
            dialog.pick(R.string.onboarding_due_counts)
            dialog.next.performClick()

            dialog.pick(R.string.onboarding_pull_once)
            dialog.next.performClick()

            fun shows(text: Int) = dialog.views().filterIsInstance<TextView>().any { it.text.toString() == getString(text) }
            assertTrue(shows(R.string.onboarding_retention_once_help))
            val field = dialog.views().filterIsInstance<EditText>().single()
            field.setText("50")
            dialog.next.performClick()
            assertNotNull(field.error)
            field.setText("85")
            assertEquals(getString(R.string.onboarding_finish), dialog.next.text)
            dialog.next.performClick()
            advanceRobolectricLooperUntil { !col.needsOnboarding() }
            advanceRobolectricLooperUntil { onboarding() == null }

            assertEquals(RwkvOptions(allDecks = true, oncePerDay = true), col.loadRwkvOptions())
            assertEquals(85, col.loadOnboardingAnswers().defaultPresetRetention)
            assertNull(col.loadStudySetup().defaultMinutes)
        }
    }

    @Test
    fun `someone who logged in to AnkiWeb is not asked whether they used Anki`() {
        withOnboarding(hasAnkiWeb = true) { dialog ->
            assertEquals(getString(R.string.onboarding_prediction), dialog.requireView().findViewById<TextView>(R.id.question).text)
            // pulling, ordering, daily studying and its time
            repeat(4) { dialog.next.performClick() }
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
            // past the questions on pulling and ordering cards, and daily studying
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
        // an option may have help below its title
        views()
            .filterIsInstance<TextView>()
            .single { it.text.lines().first() == getString(title) }
            .performClick()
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
