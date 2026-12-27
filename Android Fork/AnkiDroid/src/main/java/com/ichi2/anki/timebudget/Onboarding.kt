// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import anki.deck_config.UpdateDeckConfigsMode
import anki.deck_config.copy
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.Consts.DEFAULT_DECK_ID
import com.ichi2.anki.libanki.DeckId
import org.json.JSONObject
import kotlin.math.roundToInt

/*
 * The questions asked the first time Simple SRS is used: the Android counterpart of
 * qt/aqt/onboarding.py, without AnkiConnect, which only exists on the desktop. This file works out
 * which questions to ask and applies the answers; OnboardingDialog.kt shows them.
 */

/** What was chosen, synced with the desktop app. Read by rslib/src/scheduler/time_budget. */
const val STUDY_SETUP_KEY = "studySetup"

/** Keep the format in step with `StudySetup` in qt/aqt/time_budget.py. */
data class StudySetup(
    /** null until answered */
    val usedAnki: Boolean? = null,
    /** Predict recall with FSRS instead of RWKV-Instant in time budgets. */
    val useFsrs: Boolean = false,
    /**
     * With RWKV-Instant, show cards in their learning steps when the step is due rather than by
     * predicted recall.
     */
    val learningSteps: Boolean = false,
    /** Time of each top-level deck without a budget of its own; null gives such decks no budget. */
    val defaultMinutes: Int? = null,
) {
    /** Writes the setup into [original], so keys this version does not know about are kept. */
    fun toJson(original: JSONObject = JSONObject()): JSONObject =
        JSONObject(original.toString())
            .put("usedAnki", usedAnki ?: JSONObject.NULL)
            .put("useFsrs", useFsrs)
            .put("learningSteps", learningSteps)
            .put("defaultMinutes", defaultMinutes ?: JSONObject.NULL)

    companion object {
        fun fromJson(data: JSONObject) =
            StudySetup(
                usedAnki = data.opt("usedAnki") as? Boolean,
                useFsrs = data.optBoolean("useFsrs", false),
                learningSteps = data.optBoolean("learningSteps", false),
                defaultMinutes = (data.opt("defaultMinutes") as? Number)?.toInt(),
            )
    }
}

private fun Collection.studySetupJson(): JSONObject = config.getObject(STUDY_SETUP_KEY, JSONObject())

fun Collection.loadStudySetup(): StudySetup = StudySetup.fromJson(studySetupJson())

fun Collection.saveStudySetup(setup: StudySetup) = config.set(STUDY_SETUP_KEY, setup.toJson(studySetupJson()))

enum class OnboardingQuestion {
    USED_ANKI,

    /** How to pull the day's cards. Only asked of someone who has used Anki, as is [ORDERING]. */
    PREDICTION,

    /** How to order the day's cards. Asked if RWKV picks them. */
    ORDERING,
    TARGET,
    MINUTES,

    /** When RWKV picks the due cards, and below which predicted recall. Asked if there is no set time. */
    DUE_CARDS,
}

/** Desired retention in percent, as in the deck options. */
const val MIN_RETENTION = 70
const val MAX_RETENTION = 99

private const val DEFAULT_RETENTION = 90

data class OnboardingDeck(
    val id: DeckId,
    val name: String,
    val enabled: Boolean,
    val minutes: Int,
    /** The least and most time of any weekday, if the deck has a time for each instead. */
    val week: Pair<Int, Int>? = null,
    /** Desired retention in percent. */
    val retention: Int = DEFAULT_RETENTION,
)

/** The answers so far. */
data class OnboardingAnswers(
    val usedAnki: Boolean? = null,
    val useFsrs: Boolean = false,
    /** Order the day's cards by Anki's learning steps rather than RWKV. */
    val learningSteps: Boolean = false,
    val timeBased: Boolean = true,
    /** Time for each deck without a time of its own. */
    val defaultMinutes: Int = DEFAULT_MINUTES,
    /** The top-level decks. */
    val decks: List<OnboardingDeck> = emptyList(),
    /** Whether to leave out the first question, as [usedAnki] is known without asking. */
    val skipUsedAnki: Boolean = false,
    /** Whether RWKV picks the due cards once per day, rather than as cards are answered. */
    val oncePerDay: Boolean = false,
    /** Desired retention in percent of new decks, for someone who has none yet. */
    val defaultRetention: Int = DEFAULT_RETENTION,
) {
    /**
     * The answers with RWKV in place of those to questions that are not asked: a newcomer has no
     * reason to prefer anything else. Kept apart, so going back brings back the earlier answers.
     */
    fun resolved(): OnboardingAnswers {
        val fsrs = usedAnki == true && useFsrs
        return copy(useFsrs = fsrs, learningSteps = usedAnki == true && !fsrs && learningSteps)
    }

    val questions: List<OnboardingQuestion>
        get() =
            buildList {
                if (!skipUsedAnki) add(OnboardingQuestion.USED_ANKI)
                if (usedAnki == true) {
                    add(OnboardingQuestion.PREDICTION)
                    if (!useFsrs) add(OnboardingQuestion.ORDERING)
                }
                add(OnboardingQuestion.TARGET)
                if (timeBased) {
                    add(OnboardingQuestion.MINUTES)
                } else if (!resolved().useFsrs) {
                    add(OnboardingQuestion.DUE_CARDS)
                }
            }

    /** Whether each deck gets a time of its own, rather than one time for all of them. */
    val asksEachDeck: Boolean
        get() = usedAnki == true && decks.isNotEmpty()

    fun isAnswered(question: OnboardingQuestion): Boolean =
        when (question) {
            OnboardingQuestion.USED_ANKI -> usedAnki != null
            else -> true
        }
}

/** Whether the collection was not set up yet, here or on a synced device. */
fun Collection.needsOnboarding(): Boolean =
    listOf(STUDY_SETUP_KEY, CONFIG_KEY, RWKV_OPTIONS_KEY).all { config.getObject(it, JSONObject()).length() == 0 }

private fun Collection.topLevelDecks() = decks.allNamesAndIds(skipEmptyDefault = true, includeFiltered = false).filter { "::" !in it.name }

private fun TimeBudgetSettings.anyDeckEnabled() = decks.values.any { it.enabled }

/** The deck's desired retention in percent: its own, or its preset's. */
private fun Collection.retention(did: DeckId): Int =
    decks.getLegacy(did)?.desiredRetention ?: (decks.configDictForDeckId(did).desiredRetention * 100).roundToInt()

/**
 * Gives the deck a desired retention of its own, along with the subdecks that had the same one.
 * Its preset may be used by other decks, so it is left alone.
 */
private fun Collection.setRetention(
    did: DeckId,
    percent: Int,
) {
    val before = retention(did)
    if (percent == before) return
    for (child in decks.deckAndChildIds(did)) {
        val deck = decks.getLegacy(child) ?: continue
        if (deck.isFiltered || retention(child) != before) continue
        deck.desiredRetention = percent
        decks.updateDict(deck)
    }
}

/** What to start with: the current settings, or the recommended ones if there are none yet. */
fun Collection.loadOnboardingAnswers(): OnboardingAnswers {
    val answered = studySetupJson().length() > 0
    val setup = loadStudySetup()
    val settings = loadTimeBudgetSettings()
    // with no time set anywhere, suggest one for every deck
    val suggestAll = setup.defaultMinutes == null && !settings.anyDeckEnabled()
    val defaultMinutes = setup.defaultMinutes ?: DEFAULT_MINUTES
    return OnboardingAnswers(
        usedAnki = setup.usedAnki,
        useFsrs = setup.useFsrs,
        learningSteps = setup.learningSteps,
        timeBased = !(answered && suggestAll),
        defaultMinutes = defaultMinutes,
        oncePerDay = loadRwkvOptions().oncePerDay,
        defaultRetention = retention(DEFAULT_DECK_ID),
        decks =
            topLevelDecks().map { (name, id) ->
                val deck = settings.decks[id]
                OnboardingDeck(
                    id = id,
                    name = name,
                    enabled = suggestAll || (deck?.enabled ?: (setup.defaultMinutes != null)),
                    minutes = deck?.minutes ?: defaultMinutes,
                    week = deck?.overrides?.minutesRange(),
                    retention = retention(id),
                )
            },
    )
}

/**
 * FSRS is always on, but a card only gets its memory state when it is answered. Saving the deck
 * options works it out for every card, if that has not been done yet. Due dates are left as they are.
 */
private fun Collection.updateFsrsMemory() {
    decks.updateDeckConfigs(
        optimizeAllRequest().copy {
            mode = UpdateDeckConfigsMode.UPDATE_DECK_CONFIGS_MODE_NORMAL
            fsrs = true
        },
    )
}

/** @param placeholderDeck name of the deck made for a newcomer who has none */
fun Collection.applyOnboarding(
    given: OnboardingAnswers,
    placeholderDeck: String,
) {
    val answers = given.resolved()
    val usedAnki = answers.usedAnki == true
    val hasDecks = topLevelDecks().isNotEmpty()
    if (!hasDecks && !usedAnki) {
        decks.select(decks.id(placeholderDeck))
    }

    val setup = loadStudySetup().copy(usedAnki = usedAnki, useFsrs = answers.useFsrs, learningSteps = answers.learningSteps)
    val settings = loadTimeBudgetSettings()

    fun withDecksEnabled(enabled: Boolean) = settings.decks.mapValues { (_, deck) -> deck.copy(enabled = enabled) }

    val defaultMinutes: Int?
    val budgets: Map<DeckId, DeckBudget>
    if (!answers.timeBased) {
        // the times are kept, in case the answer changes
        defaultMinutes = null
        budgets = withDecksEnabled(false)
    } else if (usedAnki && hasDecks) {
        defaultMinutes = setup.defaultMinutes
        budgets =
            settings.decks +
            answers.decks.associate {
                it.id to (settings.decks[it.id] ?: DeckBudget()).copy(enabled = it.enabled, minutes = it.minutes)
            }
    } else {
        defaultMinutes = answers.defaultMinutes
        // back from due card counts
        val allOff = setup.defaultMinutes == null && !settings.anyDeckEnabled()
        budgets = if (allOff) withDecksEnabled(true) else settings.decks
    }

    if (answers.useFsrs) updateFsrsMemory()
    if (OnboardingQuestion.DUE_CARDS in answers.questions) {
        if (hasDecks) {
            answers.decks.forEach { setRetention(it.id, it.retention) }
        } else {
            // the preset new decks start with
            val config = decks.configDictForDeckId(DEFAULT_DECK_ID)
            config.desiredRetention = answers.defaultRetention / 100.0
            decks.save(config)
        }
    }
    saveRwkvOptions(RwkvOptions(allDecks = !answers.useFsrs, oncePerDay = answers.oncePerDay))
    // the new answers apply from now on, not from tomorrow
    config.remove(PULLED_TODAY_KEY)
    saveTimeBudgetSettings(settings.copy(decks = budgets))
    saveStudySetup(setup.copy(defaultMinutes = defaultMinutes))
}
