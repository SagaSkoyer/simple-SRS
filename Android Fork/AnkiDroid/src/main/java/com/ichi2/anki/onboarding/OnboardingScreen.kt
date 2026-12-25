// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ichi2.anki.R
import com.ichi2.anki.timebudget.MAX_MINUTES

private typealias Change = OnboardingAnswers.() -> OnboardingAnswers

/** One question, with its answers and the buttons to move between questions. */
@Composable
fun OnboardingScreen(
    state: OnboardingState,
    onAnswer: (Change) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val answers = state.answers
    // back leaves from the first question
    BackHandler(enabled = state.step > 0 || state.saving) { if (!state.saving) onBack() }
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.imePadding().padding(24.dp)) {
            Progress(state)
            // a scroll position and typed text belong to one question
            key(state.question) {
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                ) {
                    Text(
                        text = stringResource(state.question.title(answers)),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).semantics { heading() },
                    )
                    when (state.question) {
                        OnboardingQuestion.USED_ANKI -> UsedAnki(answers, onAnswer)
                        OnboardingQuestion.PURPOSE -> Purpose(answers, onAnswer)
                        OnboardingQuestion.PREDICTION -> Prediction(answers, onAnswer)
                        OnboardingQuestion.TARGET -> Target(answers, onAnswer)
                        OnboardingQuestion.MINUTES ->
                            if (answers.setsEachDeck) DeckMinutes(answers, onAnswer) else DefaultMinutes(answers, onAnswer)
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                if (state.step > 0) {
                    TextButton(onClick = onBack, enabled = !state.saving) { Text(stringResource(R.string.onboarding_back)) }
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = onNext, enabled = state.canContinue) {
                    Text(stringResource(if (state.isLast) R.string.onboarding_finish else R.string.onboarding_continue))
                }
            }
        }
    }
}

private fun OnboardingQuestion.title(answers: OnboardingAnswers): Int =
    when (this) {
        OnboardingQuestion.USED_ANKI -> R.string.onboarding_used_anki
        OnboardingQuestion.PURPOSE -> R.string.onboarding_purpose
        OnboardingQuestion.PREDICTION -> R.string.onboarding_prediction
        OnboardingQuestion.TARGET -> R.string.onboarding_target
        OnboardingQuestion.MINUTES ->
            if (answers.setsEachDeck) R.string.onboarding_deck_minutes else R.string.onboarding_default_minutes
    }

@Composable
private fun Progress(state: OnboardingState) {
    val count = state.questions.size
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.onboarding_step, state.step + 1, count),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (state.saving) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(
                progress = { (state.step + 1f) / count },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun UsedAnki(
    answers: OnboardingAnswers,
    onAnswer: (Change) -> Unit,
) = Options {
    Option(R.string.onboarding_yes, selected = answers.usedAnki == true) { onAnswer { copy(usedAnki = true) } }
    Option(R.string.onboarding_no, selected = answers.usedAnki == false) { onAnswer { copy(usedAnki = false) } }
}

@Composable
private fun Purpose(
    answers: OnboardingAnswers,
    onAnswer: (Change) -> Unit,
) = Options {
    Option(
        title = R.string.onboarding_purpose_simple,
        help = R.string.onboarding_purpose_simple_help,
        selected = answers.standardAnki == false,
    ) { onAnswer { copy(standardAnki = false) } }
    Option(
        title = R.string.onboarding_purpose_standard,
        help = R.string.onboarding_purpose_standard_help,
        selected = answers.standardAnki == true,
    ) { onAnswer { copy(standardAnki = true) } }
}

@Composable
private fun Prediction(
    answers: OnboardingAnswers,
    onAnswer: (Change) -> Unit,
) = Options {
    Option(
        title = R.string.onboarding_neural_net,
        help = R.string.onboarding_neural_net_help,
        recommended = true,
        selected = !answers.useFsrs,
    ) { onAnswer { copy(useFsrs = false) } }
    Option(
        title = R.string.onboarding_fsrs,
        help = R.string.onboarding_fsrs_help,
        selected = answers.useFsrs,
    ) { onAnswer { copy(useFsrs = true) } }
}

@Composable
private fun Target(
    answers: OnboardingAnswers,
    onAnswer: (Change) -> Unit,
) = Options {
    Option(
        title = R.string.onboarding_time_based,
        help = R.string.onboarding_time_based_help,
        recommended = true,
        selected = answers.timeBased,
    ) { onAnswer { copy(timeBased = true) } }
    Option(
        title = R.string.onboarding_due_counts,
        help = R.string.onboarding_due_counts_help,
        // only the neural net depends on a set study time
        recommended = if (answers.useFsrs) null else false,
        selected = !answers.timeBased,
    ) { onAnswer { copy(timeBased = false) } }
}

@Composable
private fun Options(content: @Composable () -> Unit) =
    Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }

/** @param recommended whether to label the option as recommended or not recommended, if at all */
@Composable
private fun Option(
    title: Int,
    selected: Boolean,
    help: Int? = null,
    recommended: Boolean? = null,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Surface(
        shape = shape,
        color = colors.surface,
        border = if (selected) BorderStroke(3.dp, colors.primary) else BorderStroke(1.dp, colors.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (recommended != null) {
                Text(
                    text =
                        stringResource(
                            if (recommended) R.string.onboarding_recommended else R.string.onboarding_not_recommended,
                        ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (recommended) colors.primary else colors.error,
                )
            }
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (help != null) {
                Text(
                    stringResource(help),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DefaultMinutes(
    answers: OnboardingAnswers,
    onAnswer: (Change) -> Unit,
) {
    val label = stringResource(R.string.onboarding_minutes_each_deck)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MinutesField(answers.defaultMinutes, label) { onAnswer { copy(defaultMinutes = it) } }
        Text(label, fontWeight = FontWeight.Bold)
        val makesDeck = answers.usedAnki == false && answers.decks.isEmpty()
        Text(
            stringResource(if (makesDeck) R.string.onboarding_placeholder_help else R.string.onboarding_default_help),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DeckMinutes(
    answers: OnboardingAnswers,
    onAnswer: (Change) -> Unit,
) {
    fun change(
        deck: DeckAnswer,
        update: DeckAnswer.() -> DeckAnswer,
    ) = onAnswer { copy(decks = decks.map { if (it.id == deck.id) it.update() else it }) }

    for (deck in answers.decks) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .toggleable(deck.enabled, role = Role.Checkbox) { change(deck) { copy(enabled = it) } }
                        .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = deck.enabled, onCheckedChange = null)
                Text(deck.name, modifier = Modifier.padding(horizontal = 12.dp))
            }
            if (deck.week != null) {
                Text(stringResource(R.string.time_budget_minutes_range, deck.week.first, deck.week.second))
            } else {
                MinutesField(deck.minutes, deck.name, enabled = deck.enabled) { change(deck) { copy(minutes = it) } }
            }
            Text(stringResource(R.string.onboarding_minutes_per_day), modifier = Modifier.padding(start = 8.dp))
        }
    }
    val enabled = answers.decks.filter { it.enabled }
    // a week of times has no single number to add
    if (enabled.none { it.week != null }) {
        Text(
            text =
                if (enabled.isEmpty()) {
                    stringResource(R.string.onboarding_no_decks_selected)
                } else {
                    stringResource(R.string.onboarding_total, enabled.sumOf { it.minutes ?: 0 })
                },
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** @param onChange receives null while the field holds no valid number of minutes */
@Composable
private fun MinutesField(
    minutes: Int?,
    label: String,
    enabled: Boolean = true,
    onChange: (Int?) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(minutes?.toString().orEmpty()) }
    OutlinedTextField(
        value = text,
        onValueChange = { value ->
            text = value.filter(Char::isDigit).take(MAX_MINUTES.toString().length)
            onChange(text.toIntOrNull()?.takeIf { it in 1..MAX_MINUTES })
        },
        enabled = enabled,
        isError = enabled && minutes == null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.width(88.dp).semantics { contentDescription = label },
    )
}
