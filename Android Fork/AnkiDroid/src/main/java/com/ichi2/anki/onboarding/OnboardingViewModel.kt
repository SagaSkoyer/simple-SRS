// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.onboarding

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ichi2.anki.CollectionManager.withCol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

enum class OnboardingQuestion { USED_ANKI, PURPOSE, PREDICTION, TARGET, MINUTES }

data class OnboardingState(
    val answers: OnboardingAnswers,
    val step: Int = 0,
    val saving: Boolean = false,
) {
    /** Later questions depend on the answers so far. */
    val questions: List<OnboardingQuestion> =
        buildList {
            add(OnboardingQuestion.USED_ANKI)
            if (answers.usedAnki == true) add(OnboardingQuestion.PURPOSE)
            // the other answers follow from this one
            if (answers.isStandardAnki) return@buildList
            add(OnboardingQuestion.PREDICTION)
            add(OnboardingQuestion.TARGET)
            if (answers.timeBased) add(OnboardingQuestion.MINUTES)
        }

    val question: OnboardingQuestion
        get() = questions[step]

    val isLast: Boolean
        get() = step == questions.lastIndex

    val canContinue: Boolean
        get() =
            !saving &&
                when (question) {
                    OnboardingQuestion.USED_ANKI -> answers.usedAnki != null
                    OnboardingQuestion.PURPOSE -> answers.standardAnki != null
                    OnboardingQuestion.PREDICTION, OnboardingQuestion.TARGET -> true
                    OnboardingQuestion.MINUTES ->
                        if (answers.setsEachDeck) {
                            answers.decks.none { it.enabled && it.week == null && it.minutes == null }
                        } else {
                            answers.defaultMinutes != null
                        }
                }
}

/** Holds the answers until the last question is answered: nothing is saved before that. */
class OnboardingViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val _state = MutableStateFlow<OnboardingState?>(null)

    /** Null while the current settings are loaded */
    val state: StateFlow<OnboardingState?> = _state.asStateFlow()

    /** Receives a value once the answers are saved */
    val finished = Channel<Unit>(Channel.CONFLATED)
    val errors = Channel<Exception>(Channel.CONFLATED)

    init {
        viewModelScope.launch {
            reportingErrors { _state.value = OnboardingState(withCol { initialOnboardingAnswers() }) }
        }
    }

    fun answer(change: OnboardingAnswers.() -> OnboardingAnswers) =
        _state.update { state -> state?.takeUnless { it.saving }?.let { it.copy(answers = it.answers.change()) } ?: state }

    fun back() = _state.update { state -> state?.copy(step = (state.step - 1).coerceAtLeast(0)) }

    /** To the next question, or saves the answers after the last one. */
    fun next() {
        val state = _state.value ?: return
        if (!state.canContinue) return
        if (!state.isLast) {
            _state.value = state.copy(step = state.step + 1)
            return
        }
        _state.value = state.copy(saving = true)
        viewModelScope.launch {
            reportingErrors {
                // choosing FSRS may go through every card
                saveOnboardingAnswers(getApplication(), state.answers)
                finished.send(Unit)
            }
            _state.update { it?.copy(saving = false) }
        }
    }

    private suspend fun reportingErrors(block: suspend () -> Unit) =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "onboarding")
            errors.send(e)
        }
}
