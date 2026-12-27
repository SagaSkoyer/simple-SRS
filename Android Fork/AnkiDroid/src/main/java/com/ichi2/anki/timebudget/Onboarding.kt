// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import anki.deck_config.UpdateDeckConfigsMode
import anki.deck_config.copy
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import org.json.JSONObject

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

    /** Why someone who has used Anki is here. */
    REASON,
    PREDICTION,

    /** How to order the day's cards. Asked if RWKV picks them. */
    ORDERING,
    TARGET,
    MINUTES,
}

data class OnboardingDeck(
    val id: DeckId,
    val name: String,
    val enabled: Boolean,
    val minutes: Int,
    /** The least and most time of any weekday, if the deck has a time for each instead. */
    val week: Pair<Int, Int>? = null,
)

/** The answers so far. */
data class OnboardingAnswers(
    val usedAnki: Boolean? = null,
    /**
     * Asked of someone who has used Anki: here for time-based study, or only for the neural net.
     * Use [resolved] for the questions this answers.
     */
    val forTime: Boolean? = null,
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
) {
    /**
     * The answers with the ones [forTime] implies filled in. Kept apart, so changing the reason
     * brings back earlier answers.
     */
    fun resolved(): OnboardingAnswers =
        if (usedAnki != true || forTime == null) {
            this
        } else {
            copy(timeBased = forTime, useFsrs = forTime && useFsrs, learningSteps = forTime && learningSteps)
        }.let { it.copy(learningSteps = it.learningSteps && !it.useFsrs) }

    val questions: List<OnboardingQuestion>
        get() =
            buildList {
                if (!skipUsedAnki) add(OnboardingQuestion.USED_ANKI)
                if (usedAnki == true) add(OnboardingQuestion.REASON)
                if (usedAnki != true || forTime != false) {
                    add(OnboardingQuestion.PREDICTION)
                    if (!useFsrs) add(OnboardingQuestion.ORDERING)
                }
                if (usedAnki != true) add(OnboardingQuestion.TARGET)
                if (resolved().timeBased) add(OnboardingQuestion.MINUTES)
            }

    /** Whether each deck gets a time of its own, rather than one time for all of them. */
    val asksEachDeck: Boolean
        get() = usedAnki == true && decks.isNotEmpty()

    fun isAnswered(question: OnboardingQuestion): Boolean =
        when (question) {
            OnboardingQuestion.USED_ANKI -> usedAnki != null
            OnboardingQuestion.REASON -> forTime != null
            else -> true
        }
}

/** Whether the collection was not set up yet, here or on a synced device. */
fun Collection.needsOnboarding(): Boolean =
    listOf(STUDY_SETUP_KEY, CONFIG_KEY, RWKV_OPTIONS_KEY).all { config.getObject(it, JSONObject()).length() == 0 }

private fun Collection.topLevelDecks() = decks.allNamesAndIds(skipEmptyDefault = true, includeFiltered = false).filter { "::" !in it.name }

private fun TimeBudgetSettings.anyDeckEnabled() = decks.values.any { it.enabled }

/** What to start with: the current settings, or the recommended ones if there are none yet. */
fun Collection.loadOnboardingAnswers(): OnboardingAnswers {
    val answered = studySetupJson().length() > 0
    val setup = loadStudySetup()
    val settings = loadTimeBudgetSettings()
    // with no time set anywhere, suggest one for every deck
    val suggestAll = setup.defaultMinutes == null && !settings.anyDeckEnabled()
    val defaultMinutes = setup.defaultMinutes ?: DEFAULT_MINUTES
    val timeBased = !(answered && suggestAll)
    return OnboardingAnswers(
        usedAnki = setup.usedAnki,
        // worked out from the other answers; FSRS with due card counts fits neither reason
        forTime = timeBased.takeIf { setup.usedAnki == true && (timeBased || !setup.useFsrs) },
        useFsrs = setup.useFsrs,
        learningSteps = setup.learningSteps,
        timeBased = timeBased,
        defaultMinutes = defaultMinutes,
        decks =
            topLevelDecks().map { (name, id) ->
                val deck = settings.decks[id]
                OnboardingDeck(
                    id = id,
                    name = name,
                    enabled = suggestAll || (deck?.enabled ?: (setup.defaultMinutes != null)),
                    minutes = deck?.minutes ?: defaultMinutes,
                    week = deck?.overrides?.minutesRange(),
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
    // decks without a time are only ordered by RWKV, not picked from
    saveRwkvOptions(RwkvOptions(allDecks = !answers.useFsrs && !answers.learningSteps))
    saveTimeBudgetSettings(settings.copy(decks = budgets))
    saveStudySetup(setup.copy(defaultMinutes = defaultMinutes))
}
