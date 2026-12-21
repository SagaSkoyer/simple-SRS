// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki.timebudget

import android.content.DialogInterface
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.DeckPicker
import com.ichi2.anki.InitialActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.reopen
import com.ichi2.anki.withDeckPicker
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The counterpart of qt/tests/test_monthly_optimize.py. */
@RunWith(AndroidJUnit4::class)
class MonthlyOptimizeTest : RobolectricTest() {
    /** An established collection with [CARDS] reviewed cards, whose day numbers reach into past months. */
    private fun setupReviews() {
        col.db.execute("update col set crt = crt - 400 * 86400")
        reopenCollection()
        col.config.set("fsrs", true)
        val now = col.sched.dayCutoff * 1000 - DAY_MS / 2
        repeat(CARDS) { idx ->
            val card = addBasicNote("$idx").firstCard()
            var ago = 200L
            listOf(0, 1, 3, 8, 20, 50).forEachIndexed { step, gap ->
                ago -= gap
                val ease = if (step > 0 && (idx + step) % 4 == 0) 1 else 3
                val ivl = maxOf(gap, 1)
                col.db.execute(
                    "insert into revlog values (?,?,-1,?,?,?,2500,5000,?)",
                    now - ago * DAY_MS + idx,
                    card.id,
                    ease,
                    ivl,
                    ivl,
                    if (step > 0) 1 else 0,
                )
            }
            col.db.execute(
                "update cards set type=2, queue=2, ivl=50, due=?, factor=2500, reps=6 where id=?",
                col.sched.today + idx - 20,
                card.id,
            )
        }
    }

    private fun reopenCollection() {
        col.close()
        col.reopen()
    }

    private fun schedule(): List<String> =
        col.db.queryStringList("select id || ' ' || did || ' ' || type || ' ' || queue || ' ' || due || ' ' || ivl from cards order by id")

    @Test
    fun `not due without reviews`() {
        col.config.set("fsrs", true)
        assertFalse(col.monthlyOptimizeDue())
    }

    @Test
    fun `due once a month unless FSRS is off`() {
        setupReviews()
        assertTrue(col.monthlyOptimizeDue())

        col.config.set("fsrs", false)
        assertFalse(col.monthlyOptimizeDue())
        col.config.set("fsrs", true)

        val studyDay =
            LocalDate
                .ofInstant(Instant.ofEpochSecond(col.sched.dayCutoff), ZoneId.systemDefault())
                .minusDays(1)
        val firstOfMonth = col.sched.today - (studyDay.dayOfMonth - 1)
        col.config.set(LAST_OPTIMIZE_KEY, firstOfMonth)
        assertFalse(col.monthlyOptimizeDue(), "optimized on the first of this month")
        col.config.set(LAST_OPTIMIZE_KEY, firstOfMonth - 1)
        assertTrue(col.monthlyOptimizeDue(), "optimized on the last day of the previous month")
    }

    @Test
    fun `a snooze lasts until next month`() {
        setupReviews()
        col.snoozeOptimizeUntilNextMonth()
        assertFalse(col.monthlyOptimizeDue())
        // the format is shared with the desktop app
        assertTrue(col.config.get<String>(SNOOZED_MONTH_KEY)!!.matches(Regex("""\d{4}-\d{2}""")))

        col.config.set(SNOOZED_MONTH_KEY, col.studyMonth(daysAgo = 31).toString())
        assertTrue(col.monthlyOptimizeDue())
    }

    @Test
    fun `optimizing stores the date and does not reschedule`() {
        setupReviews()
        val before = schedule()
        assertEquals(CARDS, before.size)
        val request = col.optimizeAllRequest()
        assertFalse(request.fsrsReschedule)

        col.decks.updateDeckConfigs(request)

        assertEquals(before, schedule())
        assertTrue(
            col.decks
                .getDeckConfigsForUpdate(1)
                .allConfigList
                .all { it.config.config.fsrsParams6Count > 0 },
        )
        assertEquals(col.sched.today, col.config.get<Int>(LAST_OPTIMIZE_KEY))
        assertFalse(col.monthlyOptimizeDue())
    }

    @Test
    fun `the deck list asks once, and snoozing is remembered`() {
        setupReviews()
        withReminder { dialog ->
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            advanceRobolectricLooperUntil { !col.monthlyOptimizeDue() }
            assertEquals(col.studyMonth().toString(), col.config.get<String>(SNOOZED_MONTH_KEY))
            assertNull(col.config.get<Int>(LAST_OPTIMIZE_KEY))

            assertNotShownAgain(this)
        }
    }

    @Test
    fun `the deck list optimizes without rescheduling`() {
        setupReviews()
        val before = schedule()
        withReminder { dialog ->
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            advanceRobolectricLooperUntil(timeout = 30.seconds) { col.optimizedThisMonth() }
            assertEquals(before, schedule())
            assertNull(col.config.get<String>(SNOOZED_MONTH_KEY))
        }
    }

    private fun DeckPicker.reminderDialog() =
        (supportFragmentManager.findFragmentByTag(MonthlyOptimizeDialog.TAG) as? DialogFragment)?.dialog as? AlertDialog

    private fun assertNotShownAgain(deckPicker: DeckPicker) {
        MonthlyOptimizeReminder.askedMonth = null
        deckPicker.onWindowFocusChanged(true)
        repeat(20) {
            Thread.sleep(10)
            advanceRobolectricLooper()
        }
        assertNull(deckPicker.reminderDialog(), "snoozed")
    }

    private fun withReminder(block: DeckPicker.(AlertDialog) -> Unit) {
        MonthlyOptimizeReminder.askedMonth = null
        InitialActivity.setUpgradedToLatestVersion(getPreferences())
        try {
            withDeckPicker(deckCount = 0) { deckPicker ->
                // Robolectric doesn't give the window focus
                deckPicker.onWindowFocusChanged(true)
                advanceRobolectricLooperUntil(lazyMessage = { "the reminder should be shown" }) {
                    deckPicker.reminderDialog()?.isShowing == true
                }
                deckPicker.block(deckPicker.reminderDialog()!!)
            }
        } finally {
            MonthlyOptimizeReminder.askedMonth = null
        }
    }

    companion object {
        private const val DAY_MS = 86_400_000L
        private const val CARDS = 60
    }
}
