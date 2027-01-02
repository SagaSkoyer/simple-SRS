// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.launchCatchingTask
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.seconds

/** Shows [OnboardingDialog] on [activity] on the first use, once nothing else is going on. */
class OnboardingPrompt(
    private val activity: FragmentActivity,
) {
    /** Set once startup is done, including the decision whether to sync. */
    private var ready = false
    private var hasFocus = false
    private var check: Job? = null

    fun onStartupFinished() {
        ready = true
        maybeShow()
    }

    /** The window gains focus on returning to the screen, or after a dialog closes. */
    fun onWindowFocusChanged(hasFocus: Boolean) {
        this.hasFocus = hasFocus
        if (hasFocus) maybeShow()
    }

    private fun maybeShow() {
        if (!ready || check?.isActive == true) return
        check =
            activity.launchCatchingTask {
                // let a sync or another dialog go first
                delay(SETTLE_DELAY)
                // a sync may bring in the setup made on another device
                CollectionManager.flowOfCollectionLease.first { it == null }
                if (OnboardingDialog.shouldShow(activity) && canInterrupt()) {
                    OnboardingDialog.showFirstTime(activity)
                }
            }
    }

    /** False if the user has left the screen, or a dialog or menu is open. */
    private fun canInterrupt() =
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            hasFocus &&
            !activity.supportFragmentManager.isStateSaved

    private companion object {
        val SETTLE_DELAY = 1.seconds
    }
}
