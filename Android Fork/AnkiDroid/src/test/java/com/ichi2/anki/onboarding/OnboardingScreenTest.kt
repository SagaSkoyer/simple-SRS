// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.onboarding

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.SingleFragmentActivity
import com.ichi2.anki.timebudget.loadRwkvOptions
import com.ichi2.anki.timebudget.loadStudySetup
import com.ichi2.anki.timebudget.loadTimeBudgetSettings
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Answers the questions on the real screen. */
@RunWith(AndroidJUnit4::class)
class OnboardingScreenTest : RobolectricTest() {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private fun withQuestions(block: ActivityScenario<SingleFragmentActivity>.() -> Unit) =
        ActivityScenario.launch<SingleFragmentActivity>(OnboardingFragment.getIntent(targetContext)).use {
            composeRule.waitUntil(5_000) { node(R.string.onboarding_used_anki).isShown() }
            it.block()
        }

    private fun node(id: Int) = composeRule.onNodeWithText(targetContext.getString(id))

    private fun SemanticsNodeInteraction.isShown() = runCatching { assertIsDisplayed() }.isSuccess

    private fun click(vararg ids: Int) = ids.forEach { node(it).performClick() }

    private fun ActivityScenario<SingleFragmentActivity>.finish() {
        lateinit var activity: SingleFragmentActivity
        onActivity { activity = it }
        click(R.string.onboarding_finish)
        composeRule.waitUntil(5_000) { activity.isFinishing }
    }

    @Test
    fun `standard AnkiDroid needs no more answers`() {
        addDeck("One")
        withQuestions {
            node(R.string.onboarding_continue).assertIsNotEnabled()
            click(R.string.onboarding_yes, R.string.onboarding_continue)
            node(R.string.onboarding_purpose).assertIsDisplayed()
            click(R.string.onboarding_purpose_standard)
            recreate()
            finish()
        }
        assertEquals(true, col.loadStudySetup().standardAnki)
        assertTrue(col.loadRwkvOptions().allDecks)
        assertTrue(col.loadTimeBudgetSettings().decks.isEmpty())
    }

    @Test
    fun `the Simple SRS settings are asked about one by one`() {
        val did = addDeck("One")
        withQuestions {
            click(
                R.string.onboarding_yes,
                R.string.onboarding_continue,
                R.string.onboarding_purpose_simple,
                R.string.onboarding_continue,
                R.string.onboarding_fsrs,
                R.string.onboarding_continue,
                R.string.onboarding_continue,
            )
            val minutes = composeRule.onNodeWithContentDescription("One")
            minutes.performScrollTo().performTextReplacement("0")
            node(R.string.onboarding_finish).assertIsNotEnabled()
            minutes.performTextReplacement("25")
            finish()
        }
        assertEquals(
            25,
            col
                .loadTimeBudgetSettings()
                .decks
                .getValue(did)
                .minutes,
        )
        assertTrue(col.loadStudySetup().useFsrs)
        assertFalse(col.loadRwkvOptions().allDecks)
    }
}
