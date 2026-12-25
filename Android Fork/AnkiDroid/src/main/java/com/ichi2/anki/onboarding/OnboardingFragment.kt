// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.onboarding

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ichi2.anki.SingleFragmentActivity
import com.ichi2.anki.showException
import com.ichi2.anki.utils.ext.collectInViewLifecycle
import com.ichi2.compose.theme.AnkiDroidTheme
import kotlinx.coroutines.flow.receiveAsFlow

/** Asks the first-use questions one at a time; see [OnboardingAnswers]. */
class OnboardingFragment : Fragment() {
    private val viewModel: OnboardingViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AnkiDroidTheme {
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    state?.let {
                        OnboardingScreen(
                            state = it,
                            onAnswer = viewModel::answer,
                            onBack = viewModel::back,
                            onNext = viewModel::next,
                        )
                    }
                }
            }
        }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        super.onViewCreated(view, savedInstanceState)
        // the deck list refreshes itself when it is returned to
        viewModel.finished.receiveAsFlow().collectInViewLifecycle { requireActivity().finish() }
        viewModel.errors.receiveAsFlow().collectInViewLifecycle { requireActivity().showException(it) }
    }

    companion object {
        fun getIntent(context: Context): Intent = SingleFragmentActivity.getIntent(context, OnboardingFragment::class)
    }
}
