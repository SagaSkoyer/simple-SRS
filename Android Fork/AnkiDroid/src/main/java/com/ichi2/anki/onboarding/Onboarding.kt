// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.onboarding

import android.content.Context
import anki.deck_config.UpdateDeckConfigsMode
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.common.preferences.sharedPrefs
import com.ichi2.anki.isLoggedIn
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.timebudget.CONFIG_KEY
import com.ichi2.anki.timebudget.DEFAULT_MINUTES
import com.ichi2.anki.timebudget.DeckBudget
import com.ichi2.anki.timebudget.RWKV_OPTIONS_KEY
import com.ichi2.anki.timebudget.RwkvOptions
import com.ichi2.anki.timebudget.STUDY_SETUP_KEY
import com.ichi2.anki.timebudget.StudySetup
import com.ichi2.anki.timebudget.TimeBudgetSettings
import com.ichi2.anki.timebudget.loadStudySetup
import com.ichi2.anki.timebudget.loadTimeBudgetSettings
import com.ichi2.anki.timebudget.saveRwkvOptions
import com.ichi2.anki.timebudget.saveStudySetup
import com.ichi2.anki.timebudget.saveTimeBudgetSettings
import com.ichi2.anki.timebudget.unchangedDeckOptionsRequest
import org.json.JSONObject

/*
 * The questions asked the first time Simple SRS is used: the Android counterpart of
 * qt/aqt/onboarding.py, apart from the question about AnkiConnect. The answers are saved in the
 * collection, so someone who answered them on one device is not asked again on another.
 */

/** Preference: the questions were shown, so closing them unanswered is remembered as well. */
const val PREF_ONBOARDING_SEEN = "onboardingSeen"

/** The time suggested or chosen for one top-level deck. */
data class DeckAnswer(
    val id: DeckId,
    val name: String,
    val enabled: Boolean,
    /** Null while the field holds no valid number */
    val minutes: Int?,
    /** Set when the deck has a time for each weekday instead, which is changed elsewhere */
    val week: Pair<Int, Int>? = null,
)

data class OnboardingAnswers(
    /** Null until answered */
    val usedAnki: Boolean?,
    /**
     * Keep to standard AnkiDroid, with cards ordered by RWKV: the answers below then don't apply.
     * Only asked of someone who has used Anki before; null until answered.
     */
    val standardAnki: Boolean?,
    val useFsrs: Boolean,
    val timeBased: Boolean,
    /** Time for each deck without a time of its own. Null while the field holds no valid number. */
    val defaultMinutes: Int?,
    val decks: List<DeckAnswer>,
) {
    /** The time is set for each deck, and not once for all of them. */
    val setsEachDeck: Boolean
        get() = usedAnki == true && decks.isNotEmpty()

    val isStandardAnki: Boolean
        get() = usedAnki == true && standardAnki == true
}

/**
 * Whether this is the first use: not if the collection was already set up, here or on a synced
 * device.
 */
fun Collection.needsOnboarding(): Boolean =
    listOf(STUDY_SETUP_KEY, CONFIG_KEY, RWKV_OPTIONS_KEY).all { config.getObject(it, JSONObject()).length() == 0 }

/** Whether to ask the questions now. */
suspend fun shouldShowOnboarding(context: Context): Boolean {
    if (context.sharedPrefs().getBoolean(PREF_ONBOARDING_SEEN, false)) return false
    val loggedIn = isLoggedIn()
    // the first sync may bring in a collection that is set up, and replaces this one
    return withCol { needsOnboarding() && !(loggedIn && db.queryLongScalar("select ls from col") == 0L) }
}

private fun TimeBudgetSettings.anyDeckEnabled() = decks.values.any { it.enabled }

private fun Collection.topLevelDecks() = decks.allNamesAndIds(skipEmptyDefault = true, includeFiltered = false).filter { "::" !in it.name }

/**
 * What the questions start with: the current settings, or the recommended ones if the questions
 * were not answered before.
 */
fun Collection.initialOnboardingAnswers(): OnboardingAnswers {
    val setup = loadStudySetup()
    val settings = loadTimeBudgetSettings()
    // with no time set anywhere, suggest one for every deck
    val suggestAll = setup.defaultMinutes == null && !settings.anyDeckEnabled()
    val defaultMinutes = setup.defaultMinutes ?: DEFAULT_MINUTES
    return OnboardingAnswers(
        usedAnki = setup.usedAnki,
        standardAnki = setup.standardAnki,
        useFsrs = setup.useFsrs,
        // standard AnkiDroid turned the times off without asking about them
        timeBased = setup.standardAnki == true || setup.usedAnki == null || !suggestAll,
        defaultMinutes = defaultMinutes,
        decks =
            topLevelDecks().map { entry ->
                val deck = settings.decks[entry.id]
                DeckAnswer(
                    id = entry.id,
                    name = entry.name,
                    enabled = suggestAll || (deck?.enabled ?: (setup.defaultMinutes != null)),
                    minutes = deck?.minutes ?: defaultMinutes,
                    week = deck?.overrides?.minutesRange(),
                )
            },
    )
}

/**
 * FSRS is always on, but a card only gets its memory state when it is answered. Saving the deck
 * options works it out for every card, if that has not been done yet. Due dates are left as they
 * are.
 */
private fun Collection.updateFsrsMemory() {
    decks.updateDeckConfigs(
        unchangedDeckOptionsRequest(UpdateDeckConfigsMode.UPDATE_DECK_CONFIGS_MODE_NORMAL, fsrsEnabled = true),
    )
}

/** @param placeholderDeck the name of the deck made for a new user who has none */
fun Collection.applyOnboardingAnswers(
    answers: OnboardingAnswers,
    placeholderDeck: String,
) {
    val useFsrs = answers.useFsrs && !answers.isStandardAnki
    val timeBased = answers.timeBased && !answers.isStandardAnki
    if (answers.usedAnki != true && topLevelDecks().isEmpty()) {
        decks.select(decks.id(placeholderDeck))
    }

    val setup = loadStudySetup()
    val settings = loadTimeBudgetSettings()
    var defaultMinutes = setup.defaultMinutes
    val budgets = settings.decks.toMutableMap()
    if (!timeBased) {
        // the times are kept, in case the answer changes
        defaultMinutes = null
        budgets.replaceAll { _, deck -> deck.copy(enabled = false) }
    } else if (answers.setsEachDeck) {
        for (answer in answers.decks) {
            val deck = budgets[answer.id] ?: DeckBudget()
            budgets[answer.id] = deck.copy(enabled = answer.enabled, minutes = answer.minutes ?: deck.minutes)
        }
    } else {
        if (setup.defaultMinutes == null && !settings.anyDeckEnabled()) {
            // back from due card counts
            budgets.replaceAll { _, deck -> deck.copy(enabled = true) }
        }
        defaultMinutes = answers.defaultMinutes ?: DEFAULT_MINUTES
    }

    if (useFsrs) updateFsrsMemory()
    saveRwkvOptions(RwkvOptions(allDecks = !useFsrs))
    saveTimeBudgetSettings(settings.copy(decks = budgets))
    saveStudySetup(
        StudySetup(
            usedAnki = answers.usedAnki,
            standardAnki = if (answers.usedAnki == true) answers.standardAnki else null,
            useFsrs = useFsrs,
            defaultMinutes = defaultMinutes,
        ),
    )
}

/**
 * Standard AnkiDroid has all four answer buttons. Otherwise they are left as they are, unless they
 * were changed for standard AnkiDroid before.
 */
private fun showAnswerButtons(
    previous: StudySetup,
    answers: OnboardingAnswers,
) {
    if (answers.isStandardAnki) {
        Prefs.hideHardAndEasyButtons = false
    } else if (previous.standardAnki == true) {
        Prefs.hideHardAndEasyButtons = true
    }
}

/** Saves the answers, in the collection and in this device's preferences. */
suspend fun saveOnboardingAnswers(
    context: Context,
    answers: OnboardingAnswers,
) {
    val placeholderDeck = context.getString(R.string.onboarding_placeholder_deck)
    val previous =
        withCol {
            loadStudySetup().also { applyOnboardingAnswers(answers, placeholderDeck) }
        }
    showAnswerButtons(previous, answers)
}
