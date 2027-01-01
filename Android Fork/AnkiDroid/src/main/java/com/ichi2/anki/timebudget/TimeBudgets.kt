// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.Context
import anki.scheduler.TimeBudgetStatusResponse
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.libanki.Card
import com.ichi2.anki.libanki.CardType
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.sched.DeckNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.ankiweb.rsdroid.BackendException
import timber.log.Timber
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * What the deck list shows instead of the card counts for a deck studied with a time budget.
 *
 * @param remainingSecs negative once the budget is used up
 * @param done nothing is left to study today
 * @param inherited a subdeck studied with its parent's budget: shows nothing
 * @param endless the endless (∞) mode is on, so there is no budget: shows [lowestRecall]
 * @param lowestRecall the lowest predicted recall (0-1) in the deck and its subdecks, or null if it
 * is not known (yet) or no card can be reviewed
 */
data class TimeBudgetBadge(
    val remainingSecs: Int,
    val done: Boolean,
    val inherited: Boolean = false,
    val endless: Boolean = false,
    val lowestRecall: Float? = null,
) {
    /** Whether anything is left to study, as far as is known. */
    val hasStatus: Boolean
        get() = if (endless) lowestRecall != null else !done && remainingSecs > 0
}

/**
 * Remaining study time of decks with an RWKV-Instant time budget.
 *
 * [checkDone] also works out whether each deck has anything left to study. That needs the RWKV
 * model and may replay the review log first, so only use it in the background.
 */
fun Collection.timeBudgetStatus(checkDone: Boolean = false): Map<DeckId, TimeBudgetStatusResponse.Deck> =
    backend.timeBudgetStatus(checkDone = checkDone).associateBy { it.deckId }

/** Remaining seconds of the budget covering [deckId], if any. */
fun Collection.remainingTimeBudgetSecs(deckId: DeckId): Int? {
    val remaining = timeBudgetStatus()
    if (remaining.isEmpty() || endlessMode()) return null
    val deck = decks.getLegacy(deckId) ?: return null
    if (deck.isFiltered) return null
    val candidates = listOf(deckId) + decks.parents(deckId).reversed().map { it.id }
    return candidates.firstNotNullOfOrNull { remaining[it]?.remainingSecs }
}

/**
 * The badge for each deck in [this] tree covered by a budget: decks with their own budget, and
 * their (non-filtered) subdecks, which are studied with it.
 */
fun DeckNode.timeBudgetBadges(status: Map<DeckId, TimeBudgetStatusResponse.Deck>): Map<DeckId, TimeBudgetBadge> {
    val badges = mutableMapOf<DeckId, TimeBudgetBadge>()
    if (status.isEmpty()) return badges

    fun visit(
        node: DeckNode,
        inBudget: Boolean,
    ) {
        var childrenInBudget = inBudget
        if (!node.filtered) {
            val own = status[node.did]
            if (own != null) {
                badges[node.did] =
                    TimeBudgetBadge(
                        own.remainingSecs,
                        own.done,
                        endless = own.endless,
                        lowestRecall = if (own.hasLowestRecall()) own.lowestRecall else null,
                    )
                childrenInBudget = true
            } else if (inBudget) {
                badges[node.did] = TimeBudgetBadge(0, done = false, inherited = true)
            }
        }
        for (child in node.children) {
            visit(child, childrenInBudget)
        }
    }
    visit(this, inBudget = false)
    return badges
}

/** Until the endless mode's recalls are worked out again, the [previous] ones are shown. */
fun Map<DeckId, TimeBudgetBadge>.keepingLowestRecalls(previous: Map<DeckId, TimeBudgetBadge>): Map<DeckId, TimeBudgetBadge> =
    mapValues { (did, badge) ->
        if (badge.endless && badge.lowestRecall == null) badge.copy(lowestRecall = previous[did]?.lowestRecall) else badge
    }

/**
 * The lowest predicted recall the current deck shows next in the endless mode, or null if there is
 * nothing to review.
 */
fun Collection.lowestQueuedRecall(): Float? =
    backend
        // the lowest is second if it was the last card answered
        .getQueuedCards(fetchLimit = 2, intradayLearningOnly = false)
        .cardsList
        .map { backend.cardRetrievability(it.card.id) }
        // 0 is returned if there is no prediction
        .filter { it > 0f }
        .minOrNull()

/** "85%", or a dash if there is none. */
fun formatRecall(recall: Float?): String = if (recall == null) "–" else "${(recall * 100).roundToInt()}%"

/**
 * What the study screen shows as the predicted recall of [card]: "85%", or "new" for a new card.
 * Empty if there is no prediction, and null if the user has not chosen to see it. Like
 * _retrievability_html in qt/aqt/reviewer.py.
 */
fun Collection.recallLabel(card: Card): String? {
    if (!showRetrievability()) return null
    if (card.type == CardType.New) return TR.qtMiscRwkvRetrievabilityNew()
    val recall =
        try {
            backend.cardRetrievability(card.id)
        } catch (e: BackendException) {
            // should not get in the way of studying
            Timber.w(e, "cardRetrievability")
            0f
        }
    // 0 is returned if there is no prediction
    return if (recall > 0f) formatRecall(recall) else ""
}

/** "12 min" for the time left (never negative). */
fun formatRemaining(
    context: Context,
    remainingSecs: Int,
): String {
    val minutes = ceil(remainingSecs.coerceAtLeast(0) / 60.0).toInt()
    return context.getString(R.string.time_budget_minutes_left, minutes)
}

/** The time left, or 0 min once nothing is left to study today. In the endless mode, the lowest recall. */
fun formatBadge(
    context: Context,
    badge: TimeBudgetBadge,
): String =
    when {
        badge.endless -> formatRecall(badge.lowestRecall)
        badge.inherited -> ""
        badge.done -> formatRemaining(context, 0)
        else -> formatRemaining(context, badge.remainingSecs)
    }

/**
 * Whether the congrats page has more to say about the finished current deck than that it is finished:
 * - it is studied with a time budget whose goal was reached today, and has not been continued: the
 *   page then offers to continue reviewing
 * - the endless mode is on: the page says why no card is left
 */
fun Collection.congratsPageNeeded(): Boolean {
    val info = sched.congratulationsInfo()
    return info.endless || (info.hasTimeBudget() && !info.timeBudget.continued)
}

/**
 * Keeps studying the current deck's time budget past today's goal: reviews are shown whatever
 * their recall, lowest first. New cards stay within their limits.
 */
fun Collection.continueTimeBudget() {
    backend.continueTimeBudget()
}

/**
 * Scores the next batch of a time-budget session while the question is on screen, so the next
 * card rarely waits for it. A no-op in the backend unless the current batch is running low.
 * Errors are only logged: this is an optimisation, and the batch is refilled on demand.
 */
fun CoroutineScope.prefetchTimeBudgetCards() {
    launch(Dispatchers.IO) {
        try {
            withCol { backend.prefetchTimeBudgetCards() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "prefetchTimeBudgetCards")
        }
    }
}
