// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.onboarding

import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.InitialActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.SingleFragmentActivity
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.timebudget.DeckBudget
import com.ichi2.anki.timebudget.STUDY_SETUP_KEY
import com.ichi2.anki.timebudget.StudySetup
import com.ichi2.anki.timebudget.TimeBudgetSettings
import com.ichi2.anki.timebudget.loadRwkvOptions
import com.ichi2.anki.timebudget.loadStudySetup
import com.ichi2.anki.timebudget.loadTimeBudgetSettings
import com.ichi2.anki.timebudget.saveStudySetup
import com.ichi2.anki.timebudget.saveTimeBudgetSettings
import com.ichi2.anki.timebudget.timeBudgetStatus
import com.ichi2.anki.withDeckPicker
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The counterpart of qt/tests/test_onboarding.py. */
@RunWith(AndroidJUnit4::class)
class OnboardingTest : RobolectricTest() {
    /** What the scheduler makes of the answers: minutes per deck */
    private fun budgets(): Map<DeckId, Int> = col.timeBudgetStatus().mapValues { it.value.budgetSecs / 60 }

    private fun apply(change: OnboardingAnswers.() -> OnboardingAnswers) =
        col.applyOnboardingAnswers(col.initialOnboardingAnswers().change(), PLACEHOLDER)

    @Test
    fun `not needed once the collection is set up`() {
        assertTrue(col.needsOnboarding())
        apply { copy(usedAnki = false) }
        assertFalse(col.needsOnboarding())
    }

    @Test
    fun `not needed when a time was already set`() {
        col.saveTimeBudgetSettings(TimeBudgetSettings(decks = mapOf(addDeck("One") to DeckBudget())))
        assertFalse(col.needsOnboarding())
    }

    @Test
    fun `a newcomer gets a deck with the default time`() {
        apply { copy(usedAnki = false, defaultMinutes = 45) }
        val did = col.decks.idForName(PLACEHOLDER)!!
        assertEquals(did, col.decks.selected())
        val later = addDeck("Later")
        assertEquals(45, budgets()[did])
        assertEquals(45, budgets()[later], "decks added later start with it too")
        assertTrue(col.loadRwkvOptions().allDecks)
    }

    @Test
    fun `an Anki user sets each deck`() {
        val one = addDeck("One")
        addDeck("Two")
        val initial = col.initialOnboardingAnswers()
        assertNull(initial.usedAnki)
        assertNull(initial.standardAnki)
        assertEquals(listOf(true to 30, true to 30), initial.decks.map { it.enabled to it.minutes })

        apply {
            copy(
                usedAnki = true,
                standardAnki = false,
                decks = listOf(decks[0].copy(minutes = 20), decks[1].copy(enabled = false)),
            )
        }
        assertEquals(mapOf(one to 20), budgets())
        val again = col.initialOnboardingAnswers()
        assertEquals(false, again.standardAnki)
        assertEquals(listOf(true, false), again.decks.map { it.enabled })
        assertEquals(20, again.decks[0].minutes)
    }

    @Test
    fun `standard AnkiDroid only gets RWKV`() {
        addDeck("One")
        apply { copy(usedAnki = true, standardAnki = true, useFsrs = true) }
        assertEquals(emptyMap(), budgets())
        assertTrue(col.loadRwkvOptions().allDecks)
        assertFalse(col.loadStudySetup().useFsrs)

        // changing the answer starts with the recommended choices again
        val again = col.initialOnboardingAnswers()
        assertTrue(again.timeBased)
        assertTrue(again.decks.single().enabled)
    }

    @Test
    fun `due counts turn every time off but keep it`() {
        val one = addDeck("One")
        apply { copy(usedAnki = true, standardAnki = false, decks = decks.map { it.copy(minutes = 50) }) }
        assertEquals(mapOf(one to 50), budgets())
        apply { copy(timeBased = false) }
        assertEquals(emptyMap(), budgets())
        val again = col.initialOnboardingAnswers()
        assertFalse(again.timeBased)
        assertEquals(50, again.decks.single().minutes)
    }

    @Test
    fun `FSRS is used when chosen`() {
        apply { copy(usedAnki = false, useFsrs = true) }
        assertTrue(col.loadStudySetup().useFsrs)
        assertFalse(col.loadRwkvOptions().allDecks)
        assertEquals(true, col.config.get<Boolean>("fsrs"))
    }

    @Test
    fun `the setup is stored as on the desktop, and unknown keys are kept`() {
        col.config.set(STUDY_SETUP_KEY, JSONObject("""{"usedAnki": true, "defaultMinutes": null, "future": 1}"""))
        assertEquals(StudySetup(usedAnki = true), col.loadStudySetup())
        col.saveStudySetup(StudySetup(usedAnki = true, standardAnki = true, defaultMinutes = 25))
        val stored = col.config.getObject(STUDY_SETUP_KEY, JSONObject())
        assertEquals(1, stored.getInt("future"))
        assertTrue(stored.getBoolean("standardAnki"))
        assertEquals(25, stored.getInt("defaultMinutes"))
    }

    @Test
    fun `standard AnkiDroid shows all answer buttons`() =
        runTest {
            val simple = col.initialOnboardingAnswers().copy(usedAnki = true, standardAnki = false)
            saveOnboardingAnswers(targetContext, simple)
            assertTrue(Prefs.hideHardAndEasyButtons)
            saveOnboardingAnswers(targetContext, simple.copy(standardAnki = true))
            assertFalse(Prefs.hideHardAndEasyButtons)
            saveOnboardingAnswers(targetContext, simple)
            assertTrue(Prefs.hideHardAndEasyButtons)

            // a choice made in the settings is kept
            Prefs.hideHardAndEasyButtons = false
            saveOnboardingAnswers(targetContext, simple)
            assertFalse(Prefs.hideHardAndEasyButtons)
        }

    @Test
    fun `the questions depend on the answers`() {
        val start = OnboardingState(col.initialOnboardingAnswers())
        assertFalse(start.canContinue)

        fun questions(change: OnboardingAnswers.() -> OnboardingAnswers) = start.copy(answers = start.answers.change()).questions
        assertEquals(
            OnboardingQuestion.entries - OnboardingQuestion.PURPOSE,
            questions { copy(usedAnki = false) },
        )
        assertEquals(OnboardingQuestion.entries, questions { copy(usedAnki = true, standardAnki = false) })
        assertEquals(
            listOf(OnboardingQuestion.USED_ANKI, OnboardingQuestion.PURPOSE),
            questions { copy(usedAnki = true, standardAnki = true) },
        )
        // went back and changed the first answer
        assertTrue(OnboardingQuestion.TARGET in questions { copy(usedAnki = false, standardAnki = true) })
    }

    @Test
    fun `the first sync goes first`() =
        runTest {
            assertTrue(shouldShowOnboarding(targetContext))
            Prefs.hkey = "key"
            assertFalse(shouldShowOnboarding(targetContext))
            col.db.execute("update col set ls = 1")
            assertTrue(shouldShowOnboarding(targetContext))
        }

    @Test
    fun `the deck list asks once`() {
        InitialActivity.setUpgradedToLatestVersion(getPreferences())
        withDeckPicker(deckCount = 0) { deckPicker ->
            getPreferences().edit { remove(PREF_ONBOARDING_SEEN) }
            // Robolectric doesn't give the window focus
            deckPicker.onWindowFocusChanged(true)
            advanceRobolectricLooperUntil(lazyMessage = { "the questions should be shown" }) {
                getPreferences().getBoolean(PREF_ONBOARDING_SEEN, false)
            }
            advanceRobolectricLooper()
            val intent = shadowOf(deckPicker).nextStartedActivity
            assertEquals(
                OnboardingFragment::class.qualifiedName,
                intent.getStringExtra(SingleFragmentActivity.EXTRA_FRAGMENT_NAME),
            )
            runTest { assertFalse(shouldShowOnboarding(targetContext)) }
        }
        assertEquals(TimeBudgetSettings(), col.loadTimeBudgetSettings(), "nothing is saved until the last answer")
    }

    companion object {
        private const val PLACEHOLDER = "Placeholder Deck"
    }
}
