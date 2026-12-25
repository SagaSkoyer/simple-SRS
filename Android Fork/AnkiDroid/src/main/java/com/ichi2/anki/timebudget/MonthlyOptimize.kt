// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import anki.deck_config.UpdateDeckConfigsMode
import anki.deck_config.UpdateDeckConfigsRequest
import anki.deck_config.copy
import anki.deck_config.updateDeckConfigsRequest
import com.google.android.material.snackbar.Snackbar
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.CommonString
import com.ichi2.anki.R
import com.ichi2.anki.common.preferences.sharedPrefs
import com.ichi2.anki.launchCatchingTask
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.Consts.DEFAULT_DECK_ID
import com.ichi2.anki.observability.undoableOp
import com.ichi2.anki.onboarding.OnboardingFragment
import com.ichi2.anki.onboarding.PREF_ONBOARDING_SEEN
import com.ichi2.anki.onboarding.shouldShowOnboarding
import com.ichi2.anki.pages.toProgressText
import com.ichi2.anki.snackbar.showSnackbar
import com.ichi2.anki.utils.ext.setFragmentResultListener
import com.ichi2.anki.withProgress
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds

/*
 * A monthly reminder to optimize the FSRS parameters of all presets: the Android counterpart of
 * qt/aqt/monthly_optimize.py. The state is in the collection config, so it syncs with the
 * desktop app.
 */

/**
 * Written by the backend whenever all presets are optimized. A day number, counted from the
 * creation of the collection.
 */
@VisibleForTesting
const val LAST_OPTIMIZE_KEY = "lastFsrsOptimize"

/** The month ("2026-12") the user last snoozed in. */
@VisibleForTesting
const val SNOOZED_MONTH_KEY = "fsrsOptimizeSnoozedMonth"

/** The month of the current study day, or of one in the past. */
@VisibleForTesting
fun Collection.studyMonth(daysAgo: Int = 0): YearMonth {
    // the cutoff is the end of the study day
    val today =
        Instant
            .ofEpochSecond(sched.dayCutoff)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .minusDays(1)
    return YearMonth.from(today.minusDays(daysAgo.toLong()))
}

@VisibleForTesting
fun Collection.optimizedThisMonth(): Boolean {
    val lastOptimize = config.get<Int>(LAST_OPTIMIZE_KEY) ?: 0
    if (lastOptimize == 0) return false
    return studyMonth(daysAgo = sched.today - lastOptimize) == studyMonth()
}

fun Collection.snoozeOptimizeUntilNextMonth() = config.set(SNOOZED_MONTH_KEY, studyMonth().toString())

fun Collection.monthlyOptimizeDue(): Boolean =
    config.get<Boolean>("fsrs") == true &&
        !optimizedThisMonth() &&
        config.get<String>(SNOOZED_MONTH_KEY) != studyMonth().toString() &&
        // there is nothing to optimize without reviews
        db.queryScalar("select exists(select 1 from revlog)") == 1

/** A request that optimizes all presets, leaving everything else as it is. */
@VisibleForTesting
fun Collection.optimizeAllRequest(): UpdateDeckConfigsRequest =
    // the backend adds the other presets
    unchangedDeckOptionsRequest(UpdateDeckConfigsMode.UPDATE_DECK_CONFIGS_MODE_COMPUTE_ALL_PARAMS)

/**
 * A request that saves the deck options as they are.
 *
 * The backend saves the options of a deck at the same time, so we pass it the current ones of the
 * default deck, which always exists.
 */
fun Collection.unchangedDeckOptionsRequest(
    updateMode: UpdateDeckConfigsMode,
    fsrsEnabled: Boolean? = null,
): UpdateDeckConfigsRequest {
    val current = decks.getDeckConfigsForUpdate(DEFAULT_DECK_ID)
    return updateDeckConfigsRequest {
        targetDeckId = DEFAULT_DECK_ID
        configs += current.allConfigList.map { it.config }.first { it.id == current.currentDeck.configId }
        mode = updateMode
        cardStateCustomizer = current.cardStateCustomizer
        limits =
            current.currentDeck.limits.copy {
                // limits set for a past day would otherwise be applied to today
                if (!newTodayActive) clearNewToday()
                if (!reviewTodayActive) clearReviewToday()
            }
        newCardsIgnoreReviewLimit = current.newCardsIgnoreReviewLimit
        applyAllParentLimits = current.applyAllParentLimits
        fsrs = fsrsEnabled ?: current.fsrs
        fsrsReschedule = false
        fsrsHealthCheck = current.fsrsHealthCheck
    }
}

/** Asks whether to optimize all presets now, or to snooze until next month. */
class MonthlyOptimizeDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        AlertDialog
            .Builder(requireContext())
            .setTitle(R.string.monthly_optimize_title)
            .setMessage(R.string.monthly_optimize_message)
            .setPositiveButton(R.string.monthly_optimize_optimize) { _, _ -> answer(optimize = true) }
            .setNegativeButton(R.string.monthly_optimize_snooze) { _, _ -> answer(optimize = false) }
            .create()
            .apply { setCanceledOnTouchOutside(false) }

    // back: ask again the next time the app is started
    override fun onCancel(dialog: DialogInterface) = Timber.i("Monthly optimize reminder dismissed")

    private fun answer(optimize: Boolean) =
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY,
            Bundle().apply { putBoolean(RESULT_OPTIMIZE, optimize) },
        )

    companion object {
        const val TAG = "monthlyOptimize"
        const val REQUEST_KEY = "request_monthly_optimize"
        const val RESULT_OPTIMIZE = "optimize"
    }
}

/**
 * Shows [MonthlyOptimizeDialog] on [activity] when it is due and nothing else is going on, or
 * first the questions asked on first use ([OnboardingFragment]).
 */
class MonthlyOptimizeReminder(
    private val activity: FragmentActivity,
) {
    /** Set once startup is done, including the decision whether to sync. */
    private var ready = false
    private var hasFocus = false
    private var check: Job? = null

    /** Call in `onCreate` */
    fun register() =
        activity.setFragmentResultListener(MonthlyOptimizeDialog.REQUEST_KEY) { _, result ->
            if (result.getBoolean(MonthlyOptimizeDialog.RESULT_OPTIMIZE)) {
                optimize()
            } else {
                activity.launchCatchingTask { withCol { snoozeOptimizeUntilNextMonth() } }
            }
        }

    fun onStartupFinished() {
        ready = true
        maybeAsk()
    }

    /** The window gains focus on returning to the screen, or after a dialog closes. */
    fun onWindowFocusChanged(hasFocus: Boolean) {
        this.hasFocus = hasFocus
        if (hasFocus) maybeAsk()
    }

    private fun maybeAsk() {
        if (!ready || check?.isActive == true) return
        check =
            activity.launchCatchingTask {
                // let a sync or another dialog go first
                delay(SETTLE_DELAY)
                // a sync may bring in the answer given on another device
                CollectionManager.flowOfCollectionLease.first { it == null }
                if (shouldShowOnboarding(activity)) {
                    if (canInterrupt()) showOnboarding()
                    return@launchCatchingTask
                }
                val month = withCol { if (monthlyOptimizeDue()) studyMonth() else null } ?: return@launchCatchingTask
                if (askedMonth == month || !canInterrupt()) return@launchCatchingTask
                askedMonth = month
                MonthlyOptimizeDialog().show(activity.supportFragmentManager, MonthlyOptimizeDialog.TAG)
            }
    }

    private fun showOnboarding() {
        activity.sharedPrefs().edit { putBoolean(PREF_ONBOARDING_SEEN, true) }
        activity.startActivity(OnboardingFragment.getIntent(activity))
    }

    /** False if the user has left the screen, or a dialog or menu is open. */
    private fun canInterrupt() =
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            hasFocus &&
            !activity.supportFragmentManager.isStateSaved

    private fun optimize() =
        activity.launchCatchingTask {
            activity.withProgress(
                extractProgress = {
                    text = toProgressText() ?: activity.getString(CommonString.dialog_processing)
                },
            ) {
                // the backend stores the date if this succeeds
                undoableOp { decks.updateDeckConfigs(optimizeAllRequest()) }
            }
            activity.showSnackbar(R.string.monthly_optimize_done, Snackbar.LENGTH_LONG)
        }

    companion object {
        private val SETTLE_DELAY = 1.seconds

        /** If the user dismisses the dialog or cancels, don't nag until the app is restarted. */
        @VisibleForTesting
        var askedMonth: YearMonth? = null
    }
}
