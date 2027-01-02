// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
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
 * The time per top-level deck, and the desired retention and new cards per deck, with the shared
 * limits behind a toggle and each deck's study days behind its cog.
 * New card limits and desired retentions belong to the decks, not to these settings. Like the
 * rest, they are only saved with the dialog.
 * The Android counterpart of TimeBudgetDialog in qt/aqt/time_budget.py.
 *
 * @param onSaved called after the settings were saved, eg. to refresh the deck list
 */
fun FragmentActivity.showTimeBudgetDialog(onSaved: () -> Unit) {
    launchCatchingTask {
        val (settings, limits) = withCol { loadTimeBudgetSettings() to newCardLimits() }
        val setup = withCol { loadStudySetup() }
        TimeBudgetDialog(this@showTimeBudgetDialog, settings, setup, limits) { updated, changedLimits ->
            launchCatchingTask {
                withCol { saveTimeBudgetSettings(updated) }
                if (changedLimits.isNotEmpty()) {
                    undoableOp { changedLimits.map { saveDeckLimits(it) }.last() }
                }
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
    val cog: ImageButton,
) {
    val byTime: Boolean
        get() = method.selectedItemPosition == METHOD_TIME
}

/** A deck's desired retention, or the range that it and its hidden subdecks cover. */
private class RetentionViews(
    /** Shown while the deck isn't studied for a time. */
    val container: View,
    /** The range of numbers that are accepted. */
    val accepted: IntRange,
    val field: EditText,
    val unit: TextView,
    /** Shown in place of the two above while the subdecks are hidden and differ. */
    val span: TextView,
)

/** The widgets that show one deck's own numbers, for top-level decks and subdecks alike. */
private class DeckLimitViews(
    /** The whole block of the deck. */
    val block: View,
    val retention: RetentionViews,
    val newLimit: EditText,
    val note: TextView,
    /** Shows and hides the subdecks. Null for a deck without any. */
    val arrow: ImageButton?,
)

private class TimeBudgetDialog(
    private val context: FragmentActivity,
    private val settings: TimeBudgetSettings,
    private val setup: StudySetup,
    private val savedLimits: List<DeckNewLimit>,
    private val onSave: (TimeBudgetSettings, changedLimits: List<DeckNewLimit>) -> Unit,
) {
    private val padding = context.timeBudgetPadding

    /** [savedLimits] with the changes made here. */
    private var limits = savedLimits
    private val decks: List<Pair<DeckId, String>> =
        limits.filter { it.parentNames.isEmpty() }.map { it.deckId to it.name }
    private val rows = mutableMapOf<DeckId, DeckRowViews>()
    private val limitViews = mutableMapOf<DeckId, DeckLimitViews>()

    /** Whether the fields are being filled in, rather than typed in. */
    private var fillingIn = false

    /**
     * The deck whose desired retention is being changed, if any, and the decks that change along
     * with it. Which ones is settled before it changes, so that passing the number of another
     * subdeck does not take that one along.
     */
    private var editedRetention: DeckId? = null
    private var retentionGroup = emptySet<DeckId>()

    /** The names of the decks whose subdecks are shown. */
    private var expanded = emptySet<String>()
    private lateinit var advancedSection: CollapsibleSection
    private lateinit var timeRangesSection: CollapsibleSection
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
                if (!limitsAreValid()) return@setOnClickListener
                dialog.dismiss()
                onSave(updated, limits - savedLimits.toSet())
            }
        }
        dialog.show()
    }

    private fun buildContent(): View {
        val content =
            context.column().apply {
                setPadding(padding, padding / 2, padding, 0)
            }

        if (decks.isEmpty()) {
            content.addView(context.paragraph(context.getString(R.string.time_budget_no_decks)))
        }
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
        setExpanded(emptySet())
        val advanced = context.column()
        advanced.addView(
            context.paragraph(context.getString(R.string.time_budget_default_order)).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            },
        )
        advanced.addView(context.helpText(R.string.time_budget_order_help))
        orderList = context.column()
        advanced.addView(orderList)
        newThenByRecall =
            CheckBox(context).apply {
                text = TR.qtMiscTimeBudgetNewThenByRecall()
                isChecked = settings.newThenByRecall
                setOnCheckedChangeListener { _, _ -> renderOrder() }
            }
        advanced.addView(newThenByRecall)
        advanced.addView(context.helpText(R.string.time_budget_new_then_by_recall_help))
        renderOrder()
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
        // the above apply to every deck, whatever its method
        val timeRanges = context.column().apply { setPaddingRelative(indent(1), 0, 0, 0) }
        timeRanges.addView(context.paragraph(TR.qtMiscTimeBudgetAdvancedIntro()))
        timeRanges.addView(
            context.labelledField(context.getString(R.string.time_budget_min_dr), R.string.time_budget_help_min_dr, minDr),
        )
        timeRanges.addView(
            context.labelledField(context.getString(R.string.time_budget_max_dr), R.string.time_budget_help_max_dr, maxDr),
        )
        idealMin = context.numberField(settings.idealMin)
        idealMax = context.numberField(settings.idealMax)
        timeRanges.addView(
            context.labelledField(
                context.getString(R.string.time_budget_ideal_min),
                R.string.time_budget_help_ideal_min,
                idealMin,
            ),
        )
        timeRanges.addView(
            context.labelledField(
                context.getString(R.string.time_budget_ideal_max),
                R.string.time_budget_help_ideal_max,
                idealMax,
            ),
        )
        timeRangesSection = CollapsibleSection(context, context.getString(R.string.time_budget_time_ranges), timeRanges)
        advanced.addView(timeRangesSection.toggle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        advanced.addView(timeRanges)
        advancedSection =
            CollapsibleSection(
                context,
                title = context.getString(R.string.time_budget_show_advanced),
                content = advanced,
                openTitle = context.getString(R.string.time_budget_hide_advanced),
            )
        content.addView(advancedSection.toggle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        content.addView(advanced)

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
        val retention = retentionViews(limit)
        val cog =
            context.iconButton(
                R.drawable.ic_settings_black,
                context.getString(R.string.time_budget_overrides_open, name),
            ) { showOverrides(did, name) }

        rows[did] = DeckRowViews(method, minutes, minutesUnit, cog)
        method.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long,
                ) {
                    // this is also called once the dialog is shown
                    if (isRetentionShown(did) != rows.getValue(did).byTime) return
                    updateRow(did)
                    // a hidden field must not hold a number that is not accepted
                    showRetentions()
                }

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

        val targetRow = targetRow()
        targetRow.addView(minutes, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        targetRow.addView(minutesUnit, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        targetRow.addView(retention.container, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        block.addView(targetRow)

        val newLimit = newLimitField(limit)
        val note = context.paragraph("").apply { gravity = Gravity.END }
        val limitRow = context.row()
        limitRow.setPaddingRelative(indent(1), 0, 0, 0)
        limitRow.addView(
            context.helpText(R.string.time_budget_new_limit),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        limitRow.addView(newLimit, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        block.addView(limitRow)
        block.addView(note)
        limitViews[did] = DeckLimitViews(block, retention, newLimit, note, arrow)
        return block
    }

    /**
     * A subdeck, which shares its top-level deck's time but has a desired retention and a new card
     * limit of its own.
     */
    private fun subdeckRow(
        limit: DeckNewLimit,
        hasSubdecks: Boolean,
    ): View {
        val block = context.column()
        val row = context.row()
        block.setPaddingRelative(indent(limit.parentNames.size + 1), 0, 0, 0)
        val arrow = if (hasSubdecks) subdecksButton(limit) else null
        val newLimit = newLimitField(limit)
        val note = context.paragraph("").apply { gravity = Gravity.END }
        row.addView(context.paragraph(limit.basename), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (arrow != null) {
            row.addView(arrow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        row.addView(newLimit, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        block.addView(row)
        block.addView(note)
        // on a line of its own, as the name would have no room left next to both fields
        val targetRow = targetRow()
        val retention = retentionViews(limit, container = targetRow)
        block.addView(targetRow)
        limitViews[limit.deckId] = DeckLimitViews(block, retention, newLimit, note, arrow)
        return block
    }

    /** The line of a deck's study target, with its label only. */
    private fun targetRow() =
        context.row().apply {
            setPaddingRelative(indent(1), 0, 0, 0)
            addView(
                context.paragraph(TR.qtMiscTimeBudgetConfiguration()).apply { alpha = HELP_ALPHA },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
        }

    /** Adds the widgets of the deck's desired retention to [container]. */
    private fun retentionViews(
        limit: DeckNewLimit,
        container: LinearLayout = context.row(),
    ): RetentionViews {
        // a value set elsewhere may be outside the usual range
        val lowest = minOf(MIN_RETENTION, limit.retention, limit.presetRetention)
        val highest = maxOf(MAX_RETENTION, limit.retention, limit.presetRetention)
        val accepted = lowest..highest
        val field =
            context.numberField(limit.retention).apply {
                contentDescription = TR.qtMiscTimeBudgetRetentionEdit(limit.basename)
            }
        onTyped(field, accepted) { changeRetention(limit.deckId, it) }
        val unit = context.paragraph(TR.qtMiscTimeBudgetConfigurationRetentionUnit())
        val span =
            context.paragraph("").apply {
                // where the numbers in the range can be changed
                setOnClickListener { setExpanded(expanded + limit.name) }
                TooltipCompat.setTooltipText(this, TR.qtMiscTimeBudgetRetentionRangeHelp())
            }
        container.addView(field, LinearLayout.LayoutParams(context.numberFieldWidth, WRAP_CONTENT))
        container.addView(unit, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        container.addView(span, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        return RetentionViews(container, accepted, field, unit, span)
    }

    private fun newLimitField(limit: DeckNewLimit): EditText {
        val field =
            context.numberField(limit.limit).apply {
                contentDescription = TR.qtMiscTimeBudgetNewLimitEdit(limit.basename)
            }
        onTyped(field, 0..MAX_NEW_PER_DAY) { value ->
            limits = limits.map { if (it.deckId == limit.deckId) it.withLimit(value) else it }
            showNewLimits(edited = field)
        }
        return field
    }

    /** Calls [onChange] with each number typed in [field] that is [accepted]. */
    private fun onTyped(
        field: EditText,
        accepted: IntRange,
        onChange: (Int) -> Unit,
    ) {
        field.doOnTextChanged { text, _, _, _ ->
            val value = text.toString().toIntOrNull()
            if (!fillingIn && value != null && value in accepted) onChange(value)
        }
    }

    /** Shows [value], in place of a number that was not accepted too. */
    private fun fillIn(
        field: EditText,
        value: Int,
    ) {
        if (field.text.toString().toIntOrNull() == value) return
        fillingIn = true
        field.setText(value.toString())
        field.error = null
        fillingIn = false
    }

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

    /** Shows the subdecks of the named decks only. */
    private fun setExpanded(names: Set<String>) {
        expanded = names
        for (limit in limits) {
            val views = limitViews.getValue(limit.deckId)
            views.block.isVisible = expanded.containsAll(limit.parentNames)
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
        editedRetention = null
        // a hidden field must not hold a number that is not accepted
        showNewLimits()
        showRetentions()
    }

    /** @param edited the field being typed in, which is left as it is */
    private fun showNewLimits(edited: EditText? = null) {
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
            if (views.newLimit !== edited) fillIn(views.newLimit, limit.limit)
            views.note.text = note
            views.note.isVisible = note != null
        }
    }

    /** @param edited the deck whose field is being typed in, which is left as it is */
    private fun showRetentions(edited: DeckId? = null) {
        val shown = limits.shownRetentions(expanded)
        for (limit in limits) {
            val views = limitViews.getValue(limit.deckId).retention
            val retention = shown.getValue(limit.deckId)
            val (low, high) = retention.span
            if (limit.deckId != edited) fillIn(views.field, limit.retention)
            views.field.alpha = if (retention.inherited) INHERITED_ALPHA else 1f
            if (low != high) {
                views.span.text = TR.qtMiscTimeBudgetConfigurationRetentionRange(low.toString(), high.toString())
            }
            views.span.alpha = if (retention.spanIsPreset) INHERITED_ALPHA else 1f
            views.field.isVisible = low == high
            views.unit.isVisible = low == high
            views.span.isVisible = low != high
        }
    }

    private fun changeRetention(
        did: DeckId,
        percent: Int,
    ) {
        if (editedRetention != did) {
            retentionGroup = limits.retentionGroup(did)
            editedRetention = did
        }
        limits = limits.map { if (it.deckId in retentionGroup) it.withRetention(percent) else it }
        showRetentions(edited = did)
    }

    /** Whether every new card limit and desired retention is usable, after flagging one that isn't. */
    private fun limitsAreValid(): Boolean =
        limits.all { limit ->
            val views = limitViews.getValue(limit.deckId)
            val retention = views.retention
            val retentionLabel = TR.qtMiscTimeBudgetConfiguration()
            views.newLimit.intIn(context.getString(R.string.time_budget_new_limit), 0, MAX_NEW_PER_DAY) != null &&
                retention.field.intIn(retentionLabel, retention.accepted.first, retention.accepted.last) != null
        }

    private fun isRetentionShown(did: DeckId): Boolean {
        val retention = limitViews.getValue(did).retention
        return retention.container.isVisible
    }

    /**
     * Shows a deck's time, or its desired retention and those of its subdecks, depending on its
     * method.
     */
    private fun updateRow(did: DeckId) {
        val row = rows.getValue(did)
        val byTime = row.byTime
        val name = decks.first { it.first == did }.second
        for (limit in limits) {
            if (limit.name == name || limit.parentNames.firstOrNull() == name) {
                limitViews
                    .getValue(limit.deckId)
                    .retention.container.isVisible = !byTime
            }
        }
        row.minutes.isVisible = byTime
        row.minutesUnit.isVisible = byTime
        // overrides only apply to a deck with a budget, so the cog goes with the time, and only
        // stands out for a deck that is not studied every day
        row.cog.isVisible = byTime
        row.cog.alpha = if (overrides.getValue(did).weekdays != null) 1f else FADED_ALPHA
    }

    /** The deck's daily time, or the saved one while the field does not hold a number. */
    private fun minutesOf(did: DeckId) =
        rows
            .getValue(did)
            .minutes
            .intOr(budgetOf(did)?.minutes ?: DEFAULT_MINUTES, 1, MAX_MINUTES)

    private fun showOverrides(
        did: DeckId,
        name: String,
    ) {
        showDeckOverridesDialog(context, name, overrides.getValue(did)) { updated ->
            overrides[did] = updated
            updateRow(did)
        }
    }

    // the return type is explicit because the body refers to this function again
    private fun renderOrder(): Unit = fillOrderList(context, orderList, order, enabled = !newThenByRecall.isChecked) { renderOrder() }

    /** Opens both sections around the ranges, to show one that is invalid. */
    private fun showTimeRanges() {
        advancedSection.isOpen = true
        timeRangesSection.isOpen = true
    }

    /** Updated settings, or null if invalid. Settings of decks that are not shown are kept. */
    private fun settingsFromDialog(): TimeBudgetSettings? {
        val updatedDecks = settings.decks.toMutableMap()
        for ((did, _) in decks) {
            val row = rows.getValue(did)
            val enabled = row.byTime
            val minutes =
                if (enabled) {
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
            if (value == null) {
                showTimeRanges()
                field.requestFocus()
            }
            return value
        }
        val maxReviewsValue = maxReviews.reviewCap(context.getString(R.string.time_budget_max_reviews))
        if (maxReviewsValue == null) {
            advancedSection.isOpen = true
            return null
        }
        val maxTotalValue = maxTotalReviews.reviewCap(TR.qtMiscTimeBudgetMaxTotalReviews())
        if (maxTotalValue == null) {
            advancedSection.isOpen = true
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
            showTimeRanges()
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
            val (ownLow, message) =
                when {
                    (deck.minDr ?: minDrValue) > (deck.maxDr ?: maxDrValue) ->
                        deck.minDr to R.string.time_budget_min_above_max
                    (deck.idealMin ?: idealMinValue) > (deck.idealMax ?: idealMaxValue) ->
                        deck.idealMin to R.string.time_budget_ideal_min_above_max
                    else -> continue
                }
            val (low, high) = if (message == R.string.time_budget_min_above_max) minDr to maxDr else idealMin to idealMax
            // only the shared end can be changed here
            val shared = if (ownLow == null) low else high
            showTimeRanges()
            shared.error = "$name: ${context.getString(message)}"
            shared.requestFocus()
            return null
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
 * @param enabled while false the buttons are shown but cannot be used, as while the order is
 *   overridden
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
