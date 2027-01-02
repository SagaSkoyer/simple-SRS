// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.FragmentActivity
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.CommonString
import com.ichi2.anki.R
import com.ichi2.anki.common.utils.dp
import com.ichi2.anki.launchCatchingTask
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.observability.undoableOp

/**
 * The time per top-level deck and new cards per deck, with the limits shared by all enabled decks
 * behind a toggle and each deck's overrides behind its cog.
 * New card limits belong to the decks, not to these settings, so each is saved as it is changed.
 * The Android counterpart of TimeBudgetDialog in qt/aqt/time_budget.py.
 *
 * @param onSaved called after the settings were saved, eg. to refresh the deck list
 */
fun FragmentActivity.showTimeBudgetDialog(onSaved: () -> Unit) {
    launchCatchingTask {
        val (settings, limits) = withCol { loadTimeBudgetSettings() to newCardLimits() }
        val setup = withCol { loadStudySetup() }
        TimeBudgetDialog(this@showTimeBudgetDialog, settings, setup, limits) { updated ->
            launchCatchingTask {
                withCol { saveTimeBudgetSettings(updated) }
                onSaved()
            }
        }.show()
    }
}

/** Whether a deck is studied for a time or by its desired retention, in the order listed. */
private const val METHOD_TIME = 0
private const val METHOD_RETENTION = 1

/** The widgets of one top-level deck, which its method and its overrides both update. */
private class DeckRowViews(
    val method: Spinner,
    val minutes: EditText,
    val minutesUnit: TextView,
    /** Shown in the minutes column instead when a week of times is set. */
    val minutesRange: TextView,
    val cog: ImageButton,
) {
    val byTime: Boolean
        get() = method.selectedItemPosition == METHOD_TIME
}

/** The widgets that show one deck's new card limit, for top-level decks and subdecks alike. */
private class NewLimitViews(
    /** The whole of a subdeck's row, or the block of a top-level deck. */
    val row: View,
    /** The deck's desired retention, shown while it isn't studied for a time. */
    val retention: TextView,
    val value: Button,
    val note: TextView,
    /** Shows and hides the subdecks. Null for a deck without any. */
    val arrow: ImageButton?,
)

private class TimeBudgetDialog(
    private val context: FragmentActivity,
    private val settings: TimeBudgetSettings,
    private val setup: StudySetup,
    private var limits: List<DeckNewLimit>,
    private val onSave: (TimeBudgetSettings) -> Unit,
) {
    private val padding = context.timeBudgetPadding
    private val decks: List<Pair<DeckId, String>> =
        limits.filter { it.parentNames.isEmpty() }.map { it.deckId to it.name }
    private val rows = mutableMapOf<DeckId, DeckRowViews>()
    private val limitViews = mutableMapOf<DeckId, NewLimitViews>()

    /** The names of the decks whose subdecks are shown. */
    private var expanded = emptySet<String>()
    private lateinit var advanced: LinearLayout
    private lateinit var advancedToggle: TextView
    private lateinit var maxReviews: EditText
    private lateinit var maxTotalReviews: EditText
    private lateinit var minDr: EditText
    private lateinit var maxDr: EditText
    private lateinit var idealMin: EditText
    private lateinit var idealMax: EditText
    private lateinit var orderList: LinearLayout
    private val order = settings.order.toMutableList()
    private lateinit var newThenByRecall: CheckBox

    /**
     * Each deck's overrides, edited in a dialog of their own. They are held here until this
     * dialog is accepted, so Cancel still discards them.
     */
    private val overrides =
        decks
            .associate { (did, _) -> did to (settings.decks[did]?.overrides ?: DeckOverrides()) }
            .toMutableMap()

    fun show() {
        val dialog =
            AlertDialog
                .Builder(context)
                .setTitle(R.string.time_budget_title)
                .setView(buildContent())
                .setPositiveButton(CommonString.save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
        dialog.setOnShowListener {
            // validate before closing
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val updated = settingsFromDialog() ?: return@setOnClickListener
                dialog.dismiss()
                onSave(updated)
            }
        }
        dialog.show()
    }

    private fun buildContent(): View {
        val content =
            context.column().apply {
                setPadding(padding, padding / 2, padding, 0)
            }
        content.addView(context.paragraph(context.getString(R.string.time_budget_intro)))

        if (decks.isEmpty()) {
            content.addView(context.paragraph(context.getString(R.string.time_budget_no_decks)))
        }
        content.addView(
            context.paragraph(context.getString(R.string.time_budget_default_order)).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            },
        )
        content.addView(context.helpText(R.string.time_budget_order_help))
        orderList = context.column()
        content.addView(orderList)
        newThenByRecall =
            CheckBox(context).apply {
                setText(R.string.time_budget_new_then_by_recall)
                isChecked = settings.newThenByRecall
                setOnCheckedChangeListener { _, _ -> renderOrder() }
            }
        content.addView(newThenByRecall)
        content.addView(context.helpText(R.string.time_budget_new_then_by_recall_help))
        renderOrder()

        val parents = limits.flatMap { it.parentNames }.toSet()
        for (deck in limits) {
            val hasSubdecks = deck.name in parents
            content.addView(
                if (deck.parentNames.isEmpty()) {
                    deckBlock(deck, budgetOf(deck.deckId), hasSubdecks)
                } else {
                    subdeckRow(deck, hasSubdecks)
                },
            )
        }
        for ((did, _) in decks) updateRow(did)
        showLimits()
        setExpanded(emptySet())
        advancedToggle =
            TextView(context).apply {
                setPadding(0, padding, 0, padding / 2)
                setTextColor(
                    context.obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent)).let {
                        val colour = it.getColor(0, currentTextColor)
                        it.recycle()
                        colour
                    },
                )
                setOnClickListener { setAdvancedVisible(!advanced.isVisible) }
            }
        content.addView(advancedToggle)

        advanced = context.column()
        maxReviews = context.reviewCapField(settings.maxPassesPerCard)
        maxTotalReviews = context.reviewCapField(settings.maxTotalReviewsPerCard)
        minDr = context.numberField(settings.minDr)
        maxDr = context.numberField(settings.maxDr)
        advanced.addView(
            context.labelledField(
                context.getString(R.string.time_budget_max_reviews),
                R.string.time_budget_help_max_reviews,
                maxReviews,
            ),
        )
        advanced.addView(
            context.labelledField(TR.qtMiscTimeBudgetMaxTotalReviews(), null, maxTotalReviews),
        )
        advanced.addView(context.paragraph(TR.qtMiscTimeBudgetHelpMaxTotalReviews()).apply { alpha = HELP_ALPHA })
        // the two above apply to every deck, whatever its method
        advanced.addView(context.paragraph(TR.qtMiscTimeBudgetAdvancedIntro()))
        advanced.addView(
            context.labelledField(context.getString(R.string.time_budget_min_dr), R.string.time_budget_help_min_dr, minDr),
        )
        advanced.addView(
            context.labelledField(context.getString(R.string.time_budget_max_dr), R.string.time_budget_help_max_dr, maxDr),
        )
        idealMin = context.numberField(settings.idealMin)
        idealMax = context.numberField(settings.idealMax)
        advanced.addView(
            context.labelledField(
                context.getString(R.string.time_budget_ideal_min),
                R.string.time_budget_help_ideal_min,
                idealMin,
            ),
        )
        advanced.addView(
            context.labelledField(
                context.getString(R.string.time_budget_ideal_max),
                R.string.time_budget_help_ideal_max,
                idealMax,
            ),
        )
        content.addView(advanced)
        setAdvancedVisible(false)

        return ScrollView(context).apply { addView(content) }
    }

    /** The deck's own budget, or the default one if there is one. */
    private fun budgetOf(did: DeckId): DeckBudget? = settings.decks[did] ?: setup.defaultMinutes?.let { DeckBudget(minutes = it) }

    /** A top-level deck: its name, with its method, study target and new card limit below. */
    private fun deckBlock(
        limit: DeckNewLimit,
        deck: DeckBudget?,
        hasSubdecks: Boolean,
    ): View {
        val did = limit.deckId
        val name = limit.name
        val block = context.column()
        val row = context.row()
        val arrow = if (hasSubdecks) subdecksButton(limit) else null
        val method =
            Spinner(context).apply {
                adapter =
                    ArrayAdapter(
                        context,
                        android.R.layout.simple_spinner_item,
                        listOf(TR.qtMiscTimeBudgetMethodTime(), TR.qtMiscTimeBudgetMethodRetention()),
                    ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                setSelection(if (deck != null && deck.enabled) METHOD_TIME else METHOD_RETENTION)
                contentDescription = TR.qtMiscTimeBudgetMethod() + ": " + name
            }
        val minutes =
            context.numberField((deck ?: DeckBudget()).minutes).apply {
                contentDescription = context.getString(R.string.time_budget_minutes) + ": " + name
            }
        val minutesUnit = context.paragraph("")
        minutes.doOnTextChanged { _, _, _, _ -> showUnit(minutes, minutesUnit) }
        showUnit(minutes, minutesUnit)
        val minutesRange = context.paragraph("")
        val retention = retentionText(limit)
        val cog =
            context.iconButton(
                R.drawable.ic_settings_black,
                context.getString(R.string.time_budget_overrides_open, name),
            ) { showOverrides(did, name) }

        rows[did] = DeckRowViews(method, minutes, minutesUnit, minutesRange, cog)
        method.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long,
                ) = updateRow(did)

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }

        row.addView(
            context.paragraph(name).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        row.addView(cog, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        if (arrow != null) {
            row.addView(arrow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        block.addView(row)

        val methodRow = context.row()
        methodRow.setPaddingRelative(indent(1), 0, 0, 0)
        methodRow.addView(
            context.paragraph(TR.qtMiscTimeBudgetMethod()).apply { alpha = HELP_ALPHA },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        methodRow.addView(method, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        block.addView(methodRow)

        val targetRow = context.row()
        targetRow.setPaddingRelative(indent(1), 0, 0, 0)
        targetRow.addView(
            context.paragraph(TR.qtMiscTimeBudgetConfiguration()).apply { alpha = HELP_ALPHA },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        targetRow.addView(minutes, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        targetRow.addView(minutesUnit, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        targetRow.addView(minutesRange, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        targetRow.addView(retention, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        block.addView(targetRow)

        val value = limitButton(limit)
        val note = context.paragraph("").apply { gravity = Gravity.END }
        val limitRow = context.row()
        limitRow.setPaddingRelative(indent(1), 0, 0, 0)
        limitRow.addView(
            context.helpText(R.string.time_budget_new_limit),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        limitRow.addView(value, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        block.addView(limitRow)
        block.addView(note)
        limitViews[did] = NewLimitViews(row = block, retention = retention, value = value, note = note, arrow = arrow)
        return block
    }

    /** A subdeck, which shares its top-level deck's time but has a new card limit of its own. */
    private fun subdeckRow(
        limit: DeckNewLimit,
        hasSubdecks: Boolean,
    ): View {
        val block = context.column()
        val row = context.row()
        block.setPaddingRelative(indent(limit.parentNames.size + 1), 0, 0, 0)
        val name = context.paragraph(limit.basename)
        val retention = retentionText(limit).apply { setPaddingRelative(0, 0, padding / 2, 0) }
        val arrow = if (hasSubdecks) subdecksButton(limit) else null
        val value = limitButton(limit)
        val note = context.paragraph("").apply { gravity = Gravity.END }
        row.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (arrow != null) {
            row.addView(arrow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        row.addView(retention, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        row.addView(value, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        block.addView(row)
        block.addView(note)
        limitViews[limit.deckId] = NewLimitViews(row = block, retention = retention, value = value, note = note, arrow = arrow)
        return block
    }

    private fun retentionText(limit: DeckNewLimit) =
        context.paragraph(TR.qtMiscTimeBudgetConfigurationRetention(limit.retention.toString()))

    private fun showUnit(
        minutes: EditText,
        unit: TextView,
    ) {
        unit.text = TR.qtMiscTimeBudgetConfigurationMinutes(minutes.intOr(DEFAULT_MINUTES, 1, MAX_MINUTES))
    }

    private fun indent(level: Int) = (INDENT_DP * level).dp.toPx(context)

    private fun subdecksButton(limit: DeckNewLimit) =
        context.iconButton(R.drawable.ic_expand_more_black_24dp_xml, "") {
            setExpanded(if (limit.name in expanded) expanded - limit.name else expanded + limit.name)
        }

    private fun limitButton(limit: DeckNewLimit) =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            // underlined like the minutes, as it can be changed too
            val field = EditText(context)
            background = field.background
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_PX, field.textSize)
            typeface = field.typeface
            setOnClickListener { editLimit(limit.deckId) }
        }

    /** Shows the subdecks of the named decks only. */
    private fun setExpanded(names: Set<String>) {
        expanded = names
        for (limit in limits) {
            val views = limitViews.getValue(limit.deckId)
            views.row.isVisible = expanded.containsAll(limit.parentNames)
            val open = limit.name in expanded
            views.arrow?.setImageResource(
                if (open) R.drawable.ic_expand_less_black_24dp else R.drawable.ic_expand_more_black_24dp_xml,
            )
            views.arrow?.contentDescription =
                context.getString(
                    if (open) R.string.time_budget_hide_subdecks else R.string.time_budget_show_subdecks,
                    limit.basename,
                )
        }
    }

    private fun showLimits() {
        val byName = limits.associateBy { it.name }
        for (limit in limits) {
            val views = limitViews.getValue(limit.deckId)
            val parent = limit.cappingParent(byName)
            val note =
                when {
                    limit.today != null -> context.getString(R.string.time_budget_new_limit_today, limit.today)
                    parent != null -> context.getString(R.string.time_budget_new_limit_capped, parent.limit, parent.basename)
                    else -> null
                }
            views.value.text = limit.limit.toString()
            views.value.contentDescription =
                context.getString(R.string.time_budget_new_limit_edit, limit.basename, limit.limit)
            views.note.text = note
            views.note.isVisible = note != null
        }
    }

    private fun editLimit(did: DeckId) {
        val limit = limits.first { it.deckId == did }
        val field = context.numberField(limit.limit)
        val content =
            context.column().apply {
                setPadding(padding, padding / 2, padding, 0)
                addView(context.labelledField(context.getString(R.string.time_budget_new_limit), null, field))
            }
        val builder =
            AlertDialog
                .Builder(context)
                .setTitle(limit.basename)
                .setView(content)
                .setPositiveButton(CommonString.save, null)
                .setNegativeButton(android.R.string.cancel, null)
        if (limit.override != null) {
            builder.setNeutralButton(context.getString(R.string.time_budget_new_limit_use_preset, limit.preset)) { _, _ ->
                saveLimit(did, null)
            }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            // validate before closing
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value =
                    field.intIn(context.getString(R.string.time_budget_new_limit), 0, MAX_NEW_PER_DAY)
                        ?: return@setOnClickListener
                dialog.dismiss()
                saveLimit(did, value)
            }
        }
        dialog.show()
    }

    private fun saveLimit(
        did: DeckId,
        value: Int?,
    ) {
        context.launchCatchingTask {
            undoableOp { setNewCardLimit(did, value) }
            val updated = withCol { newCardLimits() }.associateBy { it.deckId }
            limits = limits.map { updated[it.deckId] ?: it }
            showLimits()
        }
    }

    /**
     * Shows a deck's time, or its desired retention and those of its subdecks, depending on its
     * method. The time is shown as a range when a week of times replaces the single daily one.
     */
    private fun updateRow(did: DeckId) {
        val row = rows.getValue(did)
        val byTime = row.byTime
        val span = overrides.getValue(did).minutesRange()
        val name = decks.first { it.first == did }.second
        for (limit in limits) {
            if (limit.name == name || limit.parentNames.firstOrNull() == name) {
                limitViews.getValue(limit.deckId).retention.isVisible = !byTime
            }
        }
        row.minutes.isVisible = byTime && span == null
        row.minutesUnit.isVisible = byTime && span == null
        row.minutesRange.isVisible = byTime && span != null
        if (span != null) {
            val (low, high) = span
            row.minutesRange.text =
                if (low == high) {
                    "$low ${TR.qtMiscTimeBudgetConfigurationMinutes(low)}"
                } else {
                    TR.qtMiscTimeBudgetConfigurationRange(low.toString(), high.toString())
                }
        }
        // overrides only apply to a deck with a budget, so the cog goes with the time, and only
        // stands out for a deck that overrides something
        row.cog.isVisible = byTime
        row.cog.alpha = if (overrides.getValue(did).anySet()) 1f else FADED_ALPHA
    }

    /**
     * The shared settings as they stand, which the decks that do not override them follow. A
     * field that does not hold a number keeps its saved value until it is validated on Save.
     */
    private fun sharedFromDialog() =
        TimeBudgetSettings(
            maxPassesPerCard = maxReviews.intOr(NO_REVIEW_CAP, 1, MAX_REVIEWS_LIMIT),
            maxTotalReviewsPerCard = maxTotalReviews.intOr(NO_REVIEW_CAP, 1, MAX_REVIEWS_LIMIT),
            minDr = minDr.intOr(settings.minDr, 1, MIN_DR_LIMIT),
            maxDr = maxDr.intOr(settings.maxDr, 1, MAX_DR_LIMIT),
            idealMin = idealMin.intOr(settings.idealMin, 1, IDEAL_MIN_LIMIT),
            idealMax = idealMax.intOr(settings.idealMax, 1, IDEAL_MAX_LIMIT),
            order = CardGroup.completeOrder(order),
            newThenByRecall = newThenByRecall.isChecked,
        )

    /** The deck's single daily time, which seeds the week's times until they are set. */
    private fun minutesOf(did: DeckId) =
        rows
            .getValue(did)
            .minutes
            .intOr(settings.decks[did]?.minutes ?: DEFAULT_MINUTES, 1, MAX_MINUTES)

    private fun showOverrides(
        did: DeckId,
        name: String,
        flagBand: RetentionBand? = null,
    ) {
        showDeckOverridesDialog(
            context = context,
            deckName = name,
            overrides = overrides.getValue(did),
            shared = sharedFromDialog(),
            minutes = minutesOf(did),
            flagBand = flagBand,
        ) { updated ->
            overrides[did] = updated
            updateRow(did)
        }
    }

    // the return type is explicit because the body refers to this function again
    private fun renderOrder(): Unit = fillOrderList(context, orderList, order, enabled = !newThenByRecall.isChecked) { renderOrder() }

    private fun setAdvancedVisible(visible: Boolean) {
        advanced.isVisible = visible
        advancedToggle.setText(if (visible) R.string.time_budget_hide_advanced else R.string.time_budget_show_advanced)
    }

    /** Updated settings, or null if invalid. Settings of decks that are not shown are kept. */
    private fun settingsFromDialog(): TimeBudgetSettings? {
        val updatedDecks = settings.decks.toMutableMap()
        for ((did, _) in decks) {
            val row = rows.getValue(did)
            val enabled = row.byTime
            val minutes =
                if (enabled && row.minutes.isVisible) {
                    row.minutes.intIn(context.getString(R.string.time_budget_minutes), 1, MAX_MINUTES) ?: return null
                } else {
                    // hidden: keep what was there, if it was valid
                    minutesOf(did)
                }
            val budget =
                DeckBudget(
                    enabled = enabled,
                    minutes = minutes,
                    overrides = overrides.getValue(did),
                )
            if (did !in updatedDecks) {
                // an untouched deck keeps following the default time
                if (budget == (budgetOf(did) ?: DeckBudget(enabled = false))) continue
                if (!enabled && setup.defaultMinutes == null) continue
            }
            updatedDecks[did] = budget
        }

        fun advancedField(
            field: EditText,
            label: Int,
            min: Int,
            max: Int,
        ): Int? {
            val value = field.intIn(context.getString(label), min, max)
            if (value == null) setAdvancedVisible(true)
            return value
        }
        val maxReviewsValue = maxReviews.reviewCap(context.getString(R.string.time_budget_max_reviews))
        if (maxReviewsValue == null) {
            setAdvancedVisible(true)
            return null
        }
        val maxTotalValue = maxTotalReviews.reviewCap(TR.qtMiscTimeBudgetMaxTotalReviews())
        if (maxTotalValue == null) {
            setAdvancedVisible(true)
            return null
        }
        val minDrValue = advancedField(minDr, R.string.time_budget_min_dr, 1, MIN_DR_LIMIT) ?: return null
        val maxDrValue = advancedField(maxDr, R.string.time_budget_max_dr, 1, MAX_DR_LIMIT) ?: return null
        val idealMinValue = advancedField(idealMin, R.string.time_budget_ideal_min, 1, IDEAL_MIN_LIMIT) ?: return null
        val idealMaxValue = advancedField(idealMax, R.string.time_budget_ideal_max, 1, IDEAL_MAX_LIMIT) ?: return null

        /** Flags the low end of a band whose ends are the wrong way round. */
        fun bandInOrder(
            low: Int,
            high: Int,
            lowField: EditText,
            message: Int,
        ): Boolean {
            if (low <= high) return true
            setAdvancedVisible(true)
            lowField.error = context.getString(message)
            lowField.requestFocus()
            return false
        }
        if (!bandInOrder(minDrValue, maxDrValue, minDr, R.string.time_budget_min_above_max)) {
            return null
        }
        if (!bandInOrder(idealMinValue, idealMaxValue, idealMin, R.string.time_budget_ideal_min_above_max)) {
            return null
        }
        // a deck that overrides only one end of a band can fall foul of a later change to the
        // shared one
        for ((did, name) in decks) {
            val deck = overrides.getValue(did)
            val clash =
                when {
                    (deck.minDr ?: minDrValue) > (deck.maxDr ?: maxDrValue) -> RetentionBand.DR
                    (deck.idealMin ?: idealMinValue) > (deck.idealMax ?: idealMaxValue) -> RetentionBand.IDEAL
                    else -> null
                }
            if (clash != null) {
                showOverrides(did, name, flagBand = clash)
                return null
            }
        }
        return TimeBudgetSettings(
            decks = updatedDecks,
            maxPassesPerCard = maxReviewsValue,
            maxTotalReviewsPerCard = maxTotalValue,
            minDr = minDrValue,
            maxDr = maxDrValue,
            idealMin = idealMinValue,
            idealMax = idealMaxValue,
            order = CardGroup.completeOrder(order),
            newThenByRecall = newThenByRecall.isChecked,
        )
    }
}

/** How far each level of subdecks is set in. */
private const val INDENT_DP = 16

/** A retention band of two ends that must stay in order. */
internal enum class RetentionBand {
    /** The recall range cards are drawn from: Minimum and Maximum DR. */
    DR,

    /** The range retention is meant to sit in: Ideal min and Ideal max. */
    IDEAL,
}

internal val CardGroup.label: Int
    get() =
        when (this) {
            CardGroup.FIRST_REVIEW -> R.string.time_budget_first_review
            CardGroup.NEW_CARDS -> R.string.time_budget_new_cards
            CardGroup.RE_REVIEW -> R.string.time_budget_re_review
            CardGroup.RE_PASSED -> R.string.time_budget_re_review_passed
        }

/**
 * Fills [into] with [order], each group with the buttons that move it. [onChanged] is called
 * after a move, to render the new order.
 *
 * @param enabled while false the buttons are shown but cannot be used, as for a deck that does
 *   not override the order
 */
internal fun fillOrderList(
    context: Context,
    into: LinearLayout,
    order: MutableList<CardGroup>,
    enabled: Boolean = true,
    onChanged: () -> Unit,
) {
    into.removeAllViews()
    order.forEachIndexed { index, group ->
        val row = context.row()
        row.addView(
            context.paragraph("${index + 1}. ${context.getString(group.label)}").apply {
                alpha = if (enabled) 1f else FADED_ALPHA
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        row.addView(
            context.iconButton(
                R.drawable.ic_expand_less_black_24dp,
                context.getString(R.string.time_budget_move_up),
                enabled = enabled && index > 0,
            ) {
                order.add(index - 1, order.removeAt(index))
                onChanged()
            },
        )
        row.addView(
            context.iconButton(
                R.drawable.ic_expand_more_black_24dp_xml,
                context.getString(R.string.time_budget_move_down),
                enabled = enabled && index < order.lastIndex,
            ) {
                order.add(index + 1, order.removeAt(index))
                onChanged()
            },
        )
        into.addView(row)
    }
}
