// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.app.Dialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import androidx.core.text.inSpans
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat.Type.displayCutout
import androidx.core.view.WindowInsetsCompat.Type.ime
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import com.google.android.material.color.MaterialColors
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.common.preferences.sharedPrefs
import com.ichi2.anki.common.utils.dp
import com.ichi2.anki.databinding.DialogOnboardingBinding
import com.ichi2.anki.launchCatchingTask
import com.ichi2.anki.withProgress
import com.ichi2.themes.Themes
import timber.log.Timber
import androidx.appcompat.R as AppCompatR

/** Keeps the answers while the screen is rotated. */
class OnboardingViewModel : ViewModel() {
    /** null until loaded */
    var answers: OnboardingAnswers? = null
    var step = 0
}

/**
 * Asks the questions of [OnboardingQuestion] one at a time. Nothing is saved until the last one is
 * answered.
 */
class OnboardingDialog : DialogFragment(R.layout.dialog_onboarding) {
    private val viewModel by viewModels<OnboardingViewModel>()
    private lateinit var binding: DialogOnboardingBinding

    private var answers: OnboardingAnswers
        get() = viewModel.answers!!
        set(value) {
            viewModel.answers = value
        }

    private val question get() = answers.questions[viewModel.step]

    /** Flags a number that can't be used in the current question, and returns whether all can be. */
    private var validate: () -> Boolean = { true }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.ThemeOverlay_AnkiDroid_AlertDialog_FullScreen)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        super.onCreateDialog(savedInstanceState).also { dialog ->
            (dialog as ComponentDialog).onBackPressedDispatcher.addCallback(this) { goBack() }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? = super.onCreateView(inflater, container, savedInstanceState)?.also { binding = DialogOnboardingBinding.bind(it) }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        super.onViewCreated(view, savedInstanceState)
        ViewCompat.setOnApplyWindowInsetsListener(view) { root, insets ->
            val bars = insets.getInsets(systemBars() or displayCutout() or ime())
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        dialog?.window?.let {
            WindowCompat.getInsetsController(it, it.decorView).isAppearanceLightStatusBars = !Themes.isNightTheme
        }
        binding.backButton.setOnClickListener { goBack() }
        binding.nextButton.setOnClickListener { goForward() }
        binding.nextButton.isEnabled = false
        if (viewModel.answers != null) {
            draw()
            return
        }
        launchCatchingTask {
            val loaded = withCol { loadOnboardingAnswers() }
            val hasAnkiWeb = arguments?.getBoolean(ARG_HAS_ANKIWEB) == true
            viewModel.answers = if (hasAnkiWeb) loaded.copy(usedAnki = true, skipUsedAnki = true) else loaded
            if (getView() != null) draw()
        }
    }

    private fun goBack() {
        if (viewModel.step == 0) {
            Timber.i("Onboarding closed without answering")
            dismiss()
            return
        }
        viewModel.step--
        draw()
    }

    private fun goForward() {
        if (!validate()) return
        if (viewModel.step < answers.questions.lastIndex) {
            viewModel.step++
            draw()
        } else {
            finish()
        }
    }

    private fun finish() {
        val activity = requireActivity()
        val given = answers
        val placeholderDeck = getString(R.string.onboarding_placeholder_deck)
        binding.nextButton.isEnabled = false
        Timber.i("Onboarding finished")
        activity.launchCatchingTask {
            // choosing FSRS may go through every card
            activity.withProgress { withCol { applyOnboarding(given, placeholderDeck) } }
            activity.supportFragmentManager.setFragmentResult(REQUEST_KEY, Bundle())
        }
        dismiss()
    }

    private fun draw() {
        validate = { true }
        binding.content.removeAllViews()
        when (question) {
            OnboardingQuestion.USED_ANKI -> drawUsedAnki()
            OnboardingQuestion.PREDICTION -> drawPrediction()
            OnboardingQuestion.ORDERING -> drawOrdering()
            OnboardingQuestion.TARGET -> drawTarget()
            OnboardingQuestion.MINUTES -> {
                if (answers.asksEachDeck) drawDeckMinutes() else drawDefaultMinutes()
                binding.content.addView(requireContext().paragraph(getString(R.string.onboarding_minutes_later)))
            }
            OnboardingQuestion.DUE_CARDS -> drawDueCards()
        }
        binding.scroll.scrollTo(0, 0)
        updateProgress()
    }

    /** Apart from [draw], so picking an answer does not redraw the question. */
    private fun updateProgress() {
        val step = viewModel.step
        val count = answers.questions.size
        binding.progressText.text = getString(R.string.onboarding_step, step + 1, count)
        binding.progress.max = count
        binding.progress.progress = step + 1
        binding.backButton.isInvisible = step == 0
        binding.nextButton.setText(if (step == count - 1) R.string.onboarding_finish else R.string.onboarding_continue)
        binding.nextButton.isEnabled = answers.isAnswered(question)
    }

    private class Option(
        val value: Boolean,
        @StringRes val title: Int,
        @StringRes val help: Int? = null,
        val recommended: Boolean? = null,
    )

    private fun choice(
        selected: Boolean?,
        vararg options: Option,
        onChange: () -> Unit = {},
        onSelected: OnboardingAnswers.(Boolean) -> OnboardingAnswers,
    ) {
        val context = requireContext()
        val group = RadioGroup(context)
        for (option in options) {
            val button =
                RadioButton(context).apply {
                    id = View.generateViewId()
                    text = optionText(option)
                    textSize = 18f
                    12.dp.toPx(context).let { setPadding(it, it, it, it) }
                    setBackgroundResource(R.drawable.onboarding_option)
                    isChecked = option.value == selected
                    setOnClickListener {
                        answers = answers.onSelected(option.value)
                        updateProgress()
                        onChange()
                    }
                }
            val params = RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            params.topMargin = 12.dp.toPx(context)
            group.addView(button, params)
        }
        binding.content.addView(group)
    }

    private fun optionText(option: Option): CharSequence =
        SpannableStringBuilder().apply {
            inSpans(StyleSpan(Typeface.BOLD)) { append(getString(option.title)) }
            option.help?.let {
                append("\n")
                inSpans(RelativeSizeSpan(HELP_SIZE)) { append(getString(it)) }
            }
            option.recommended?.let { recommended ->
                val color =
                    if (recommended) {
                        MaterialColors.getColor(binding.root, AppCompatR.attr.colorPrimary)
                    } else {
                        MaterialColors.getColor(binding.root, AppCompatR.attr.colorError)
                    }
                val label = if (recommended) R.string.onboarding_recommended else R.string.onboarding_not_recommended
                append("\n")
                inSpans(RelativeSizeSpan(HELP_SIZE), StyleSpan(Typeface.BOLD), ForegroundColorSpan(color)) {
                    append(getString(label))
                }
            }
        }

    private fun drawUsedAnki() {
        binding.question.setText(R.string.onboarding_used_anki)
        choice(
            answers.usedAnki,
            Option(true, R.string.onboarding_yes),
            Option(false, R.string.onboarding_no),
        ) { copy(usedAnki = it) }
    }

    private fun drawPrediction() {
        binding.question.setText(R.string.onboarding_prediction)
        choice(
            answers.useFsrs,
            Option(false, R.string.onboarding_neural_net, R.string.onboarding_neural_net_help, recommended = true),
            Option(true, R.string.onboarding_fsrs, R.string.onboarding_fsrs_help),
        ) { copy(useFsrs = it) }
    }

    private fun drawOrdering() {
        binding.question.setText(R.string.onboarding_ordering)
        choice(
            answers.learningSteps,
            Option(false, R.string.onboarding_neural_net, recommended = true),
            Option(true, R.string.onboarding_ordering_steps),
        ) { copy(learningSteps = it) }
    }

    private fun drawTarget() {
        binding.question.setText(R.string.onboarding_target)
        choice(
            answers.timeBased,
            Option(true, R.string.onboarding_time_based, R.string.onboarding_time_based_help, recommended = true),
            Option(
                false,
                R.string.onboarding_due_counts,
                R.string.onboarding_due_counts_help,
                // only the neural net depends on a set study time
                recommended = if (answers.resolved().useFsrs) null else false,
            ),
        ) { copy(timeBased = it) }
    }

    /** A field that passes on each number it can use. */
    private fun usableField(
        value: Int,
        range: IntRange,
        label: String,
        onChange: (Int) -> Unit,
    ): EditText =
        requireContext().numberField(value).apply {
            contentDescription = label
            doAfterTextChanged { text ->
                text
                    .toString()
                    .toIntOrNull()
                    ?.takeIf { it in range }
                    ?.let(onChange)
            }
        }

    private fun minutesField(
        value: Int,
        label: String,
        onChange: (Int) -> Unit,
    ): EditText = usableField(value, 1..MAX_MINUTES, label, onChange)

    private fun drawDueCards() {
        val context = requireContext()
        val help = context.paragraph("")

        fun updateHelp() {
            help.setText(
                if (answers.oncePerDay) R.string.onboarding_retention_once_help else R.string.onboarding_retention_live_help,
            )
        }

        binding.question.setText(R.string.onboarding_pull)
        choice(
            answers.oncePerDay,
            Option(true, R.string.onboarding_pull_once),
            Option(false, R.string.onboarding_pull_live),
            onChange = ::updateHelp,
        ) { copy(oncePerDay = it) }

        val heading =
            context.paragraph(getString(R.string.onboarding_retention)).apply {
                setTypeface(typeface, Typeface.BOLD)
                textSize = 18f
                ViewCompat.setAccessibilityHeading(this, true)
            }
        binding.content.addView(
            heading,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.timeBudgetPadding },
        )

        val fields = mutableListOf<Pair<String, EditText>>()

        fun addDeck(
            name: String,
            value: Int,
            onChange: (Int) -> Unit,
        ) {
            val field = usableField(value, MIN_RETENTION..MAX_RETENTION, name, onChange)
            fields.add(name to field)
            val row = context.row()
            row.addView(context.paragraph(name), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(field, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
            row.addView(context.paragraph("%"))
            binding.content.addView(row)
        }

        answers.decks.forEachIndexed { index, deck ->
            addDeck(deck.name, deck.retention) { retention ->
                answers =
                    answers.copy(
                        decks = answers.decks.mapIndexed { i, other -> if (i == index) other.copy(retention = retention) else other },
                    )
            }
        }
        if (answers.decks.isEmpty()) {
            addDeck(getString(R.string.onboarding_retention_new_decks), answers.defaultRetention) {
                answers = answers.copy(defaultRetention = it)
            }
        }
        binding.content.addView(help)
        updateHelp()
        validate = { fields.all { (name, field) -> field.intIn(name, MIN_RETENTION, MAX_RETENTION) != null } }
    }

    private fun drawDefaultMinutes() {
        val context = requireContext()
        val label = getString(R.string.onboarding_minutes_each_deck)
        val field = minutesField(answers.defaultMinutes, label) { answers = answers.copy(defaultMinutes = it) }
        val makesDeck = answers.usedAnki == false && answers.decks.isEmpty()
        val help = if (makesDeck) R.string.onboarding_placeholder_help else R.string.onboarding_default_help
        binding.question.setText(R.string.onboarding_default_minutes)
        binding.content.addView(context.labelledField(label, help, field))
        validate = { field.intIn(label, 1, MAX_MINUTES) != null }
    }

    private fun drawDeckMinutes() {
        val context = requireContext()
        val total = context.paragraph("")

        fun updateTotal() {
            val decks = answers.decks.filter { it.enabled }
            // a week of times has no single number to add
            total.isVisible = decks.none { it.week != null }
            total.text =
                if (decks.isEmpty()) {
                    getString(R.string.onboarding_no_decks_selected)
                } else {
                    getString(R.string.onboarding_total, decks.sumOf { it.minutes })
                }
        }

        fun updateDeck(
            index: Int,
            change: OnboardingDeck.() -> OnboardingDeck,
        ) {
            answers = answers.copy(decks = answers.decks.mapIndexed { i, deck -> if (i == index) deck.change() else deck })
            updateTotal()
        }

        val fields = mutableMapOf<Int, EditText>()
        binding.question.setText(R.string.onboarding_deck_minutes)
        answers.decks.forEachIndexed { index, deck ->
            val time: TextView =
                deck.week?.let { (min, max) ->
                    context.paragraph(getString(R.string.time_budget_minutes_range, min, max))
                } ?: minutesField(deck.minutes, deck.name) { updateDeck(index) { copy(minutes = it) } }.also { fields[index] = it }
            time.isEnabled = deck.enabled
            val enabled =
                CheckBox(context).apply {
                    text = deck.name
                    isChecked = deck.enabled
                    setOnCheckedChangeListener { _, isChecked ->
                        time.isEnabled = isChecked
                        updateDeck(index) { copy(enabled = isChecked) }
                    }
                }
            val row = context.row()
            row.addView(enabled, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(time, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { width = context.numberFieldWidth })
            row.addView(context.paragraph(getString(R.string.onboarding_minutes_per_day)))
            binding.content.addView(row)
        }
        binding.content.addView(total)
        updateTotal()
        validate = {
            fields.all { (index, field) ->
                val deck = answers.decks[index]
                !deck.enabled || field.intIn(deck.name, 1, MAX_MINUTES) != null
            }
        }
    }

    companion object {
        const val TAG = "onboarding"

        /** Set once the answers were applied. */
        const val REQUEST_KEY = "request_onboarding"

        private const val HELP_SIZE = 0.8f

        /** Closing the questions unanswered is remembered as well. */
        @VisibleForTesting
        const val PREF_SEEN = "onboardingSeen"

        /**
         * Set when the intro was left by logging in to AnkiWeb. Someone with an account has used
         * Anki, so the first use does not ask.
         */
        const val PREF_HAS_ANKIWEB = "onboardingHasAnkiWeb"

        private const val ARG_HAS_ANKIWEB = "hasAnkiWeb"

        /** Opens the questions, whether or not they were answered before. */
        fun show(
            activity: FragmentActivity,
            hasAnkiWeb: Boolean = false,
        ) {
            if (activity.supportFragmentManager.findFragmentByTag(TAG) != null) return
            OnboardingDialog()
                .apply { arguments = Bundle().apply { putBoolean(ARG_HAS_ANKIWEB, hasAnkiWeb) } }
                .show(activity.supportFragmentManager, TAG)
        }

        /** Whether this is the first use: see [needsOnboarding]. */
        suspend fun shouldShow(activity: FragmentActivity): Boolean =
            !activity.sharedPrefs().getBoolean(PREF_SEEN, false) && withCol { needsOnboarding() }

        fun showFirstTime(activity: FragmentActivity) {
            Timber.i("Showing the onboarding")
            val preferences = activity.sharedPrefs()
            preferences.edit { putBoolean(PREF_SEEN, true) }
            show(activity, hasAnkiWeb = preferences.getBoolean(PREF_HAS_ANKIWEB, false))
        }
    }
}
