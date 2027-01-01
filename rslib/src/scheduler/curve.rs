// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! Due dates from RWKV-Curve.
//!
//! RWKV-Instant picks the cards studied here, whatever their due date. The due
//! dates still matter to apps that only know FSRS, such as AnkiMobile, which
//! the collection may be synced with. They come from RWKV-Curve: a card is due
//! when its forgetting curve falls to the desired retention.
//!
//! As in the JSchoreels/anki fork, only the interval and the stability of the
//! FSRS state are replaced. FSRS defines stability as the days until recall is
//! 90%, so the curve has one as well (its S90), and an FSRS app carries on from
//! RWKV's estimate at the card's next review. Fuzz, load balancing, and the
//! limits of the deck options apply as they do with FSRS, which is also what
//! sets the due date if the model is missing or broken. The learning steps of
//! the deck options are ignored: a card that is soon forgotten is due again the
//! same day because its curve says so.

use fsrs::NextStates;

use super::answering::CardStateUpdater;
use super::states::CardState;
use super::states::FilteredState;
use super::time_budget::history::QueryCard;
use crate::prelude::*;
use crate::rwkv::models::CurveIntervals;

/// Shorter intervals make no sense for a button, though the curve can be below
/// the desired retention from the start.
const MIN_INTERVAL_DAYS: f32 = 1.0 / 1440.0;

/// The range of stabilities FSRS works with.
const MIN_STABILITY: f32 = 0.001;
const MAX_STABILITY: f32 = 36_500.0;

/// When a card comes due, and the stability FSRS apps are given for it.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct CurveSchedule {
    /// Days after the card's last answer.
    pub interval: f32,
    pub stability: f32,
}

impl CurveSchedule {
    fn new(interval: Option<f32>, s90: Option<f32>) -> Option<Self> {
        let usable = |days: &f32| days.is_finite() && *days > 0.0;
        Some(Self {
            interval: interval.filter(usable)?.max(MIN_INTERVAL_DAYS),
            stability: s90.filter(usable)?.clamp(MIN_STABILITY, MAX_STABILITY),
        })
    }
}

/// Changes nothing unless there is a schedule for every button, as the FSRS
/// intervals would not fit in between.
fn replace_schedules(states: &mut NextStates, curve: CurveIntervals) {
    let schedules: [_; 4] =
        std::array::from_fn(|index| CurveSchedule::new(curve.intervals[index], curve.s90s[index]));
    let [Some(again), Some(hard), Some(good), Some(easy)] = schedules else {
        return;
    };
    for (state, schedule) in [
        (&mut states.again, again),
        (&mut states.hard, hard),
        (&mut states.good, good),
        (&mut states.easy, easy),
    ] {
        state.interval = schedule.interval;
        state.memory.stability = schedule.stability;
    }
}

impl Collection {
    /// Replaces the FSRS intervals of the answer buttons with RWKV-Curve's.
    pub(super) fn use_curve_intervals(&mut self, ctx: &mut CardStateUpdater, current: CardState) {
        if !self.state.rwkv_always_on
            || matches!(current, CardState::Filtered(FilteredState::Preview(_)))
        {
            return;
        }
        let Some((desired_retention, states)) =
            ctx.desired_retention.zip(ctx.fsrs_next_states.as_mut())
        else {
            return;
        };
        let query = QueryCard {
            card: &ctx.card,
            preset_id: ctx.original_deck.config_id().map(|id| id.0),
        };
        match self.instant_history() {
            Ok(history) => {
                let curve = history.answer_intervals(
                    &query,
                    current.revlog_kind(),
                    desired_retention,
                    &ctx.timing,
                );
                replace_schedules(states, curve);
            }
            // a missing or broken model should not get in the way of studying
            Err(err) => tracing::warn!(?err, "could not predict intervals with RWKV-Curve"),
        }
    }

    /// Brings the models up to date for [Self::curve_schedule].
    pub(crate) fn prepare_curve_schedules(&mut self) {
        if self.state.rwkv_always_on {
            if let Err(err) = self.instant_history() {
                tracing::warn!(?err, "could not load RWKV-Curve");
            }
        }
    }

    /// The schedule of a card since its last answer. None if it has none, or
    /// without the model.
    pub(crate) fn curve_schedule(
        &self,
        card_id: CardId,
        desired_retention: f32,
    ) -> Option<CurveSchedule> {
        if !self.state.rwkv_always_on {
            return None;
        }
        let history = self.state.instant_history.as_ref()?;
        CurveSchedule::new(
            history.interval_since_last_answer(card_id, desired_retention),
            history.interval_since_last_answer(card_id, 0.9),
        )
    }
}

#[cfg(test)]
mod test {
    use super::*;
    use crate::card::CardType;
    use crate::card::FsrsMemoryState;
    use crate::config::BoolKey;
    use crate::decks::Deck;
    use crate::revlog::RevlogEntry;
    use crate::revlog::RevlogReviewKind;
    use crate::scheduler::states::SchedulingStates;
    use crate::tests::CardAdder;
    use crate::tests::DeckAdder;

    /// As the apps open it.
    fn collection(retention: f32) -> (Collection, Deck) {
        let mut col = Collection::new();
        col.state.fsrs_always_on = true;
        col.state.rwkv_always_on = true;
        assert!(col.get_config_bool(BoolKey::Fsrs));
        let deck = DeckAdder::new("Deck")
            .with_config(|config| {
                config.inner.desired_retention = retention;
            })
            .add(&mut col);
        col.set_current_deck(deck.id).unwrap();
        (col, deck)
    }

    /// A review card passed 30 and 10 days ago.
    fn review_card(col: &mut Collection, deck: &Deck) -> CardId {
        let mut card = CardAdder::new()
            .deck(deck.id)
            .due_dates(["0"])
            .add(col)
            .remove(0);
        for (days_ago, kind) in [
            (30, RevlogReviewKind::Learning),
            (10, RevlogReviewKind::Review),
        ] {
            let entry = RevlogEntry {
                id: RevlogId(TimestampMillis::now().0 - days_ago * 86_400_000 + card.id.0 % 1000),
                cid: card.id,
                button_chosen: 3,
                taken_millis: 5_000,
                review_kind: kind,
                ..Default::default()
            };
            col.storage.add_revlog_entry(&entry, false).unwrap();
        }
        card.interval = 10;
        card.last_review_time = Some(TimestampSecs::now().adding_secs(-10 * 86_400));
        card.memory_state = Some(FsrsMemoryState {
            stability: 10.0,
            difficulty: 5.0,
        });
        col.storage.update_card(&card).unwrap();
        card.id
    }

    fn curve_intervals(col: &mut Collection, id: CardId, retention: f32) -> CurveIntervals {
        let card = col.storage.get_card(id).unwrap().unwrap();
        let deck = col.get_deck(card.deck_id).unwrap().unwrap();
        let timing = col.timing_today().unwrap();
        let kind = if card.ctype == CardType::New {
            RevlogReviewKind::Learning
        } else {
            RevlogReviewKind::Review
        };
        let query = QueryCard {
            card: &card,
            preset_id: deck.config_id().map(|id| id.0),
        };
        let history = col.instant_history().unwrap();
        history.answer_intervals(&query, kind, retention, &timing)
    }

    fn days(states: &SchedulingStates) -> [f32; 4] {
        [states.again, states.hard, states.good, states.easy]
            .map(|state| state.interval_kind().as_seconds() as f32 / 86_400.0)
    }

    #[test]
    fn answers_are_due_when_the_curve_reaches_the_desired_retention() -> Result<()> {
        let (mut col, deck) = collection(0.8);
        let id = review_card(&mut col, &deck);
        let curve = curve_intervals(&mut col, id, 0.8);
        let good = curve.intervals[2].unwrap();
        let s90 = curve.s90s[2].unwrap();
        // the curve takes longer to fall to 80% than to 90%
        assert!(good > s90);

        let states = col.get_scheduling_states(id)?;
        // fuzz moves it by a few percent
        assert!((days(&states)[2] - good).abs() <= 1.0 + good * 0.2);
        // as when grading from the browser, as the card may not be due yet
        col.grade_now(&[id], 2)?;
        let card = col.storage.get_card(id)?.unwrap();
        assert!((card.interval as f32 - good).abs() <= 1.0 + good * 0.2);
        // FSRS apps carry on from RWKV's estimate
        let memory = card.memory_state.unwrap();
        assert!((memory.stability - s90).abs() < 0.01 + s90 * 0.001);
        Ok(())
    }

    #[test]
    fn answering_tells_synced_apps_to_use_fsrs() -> Result<()> {
        let (mut col, deck) = collection(0.9);
        CardAdder::new().deck(deck.id).add(&mut col);
        let stored = |col: &Collection| col.get_config_default::<bool, _>(BoolKey::Fsrs);
        assert!(!stored(&col));
        col.answer_good();
        assert!(stored(&col));
        col.undo()?;
        assert!(!stored(&col));
        Ok(())
    }

    #[test]
    fn a_higher_desired_retention_makes_cards_due_sooner() -> Result<()> {
        let (mut col, deck) = collection(0.9);
        let id = review_card(&mut col, &deck);
        let low = curve_intervals(&mut col, id, 0.75);
        let high = curve_intervals(&mut col, id, 0.95);
        for button in 0..4 {
            assert!(high.intervals[button] < low.intervals[button]);
            // the clock may have moved on by a second
            let (high, low) = (high.s90s[button].unwrap(), low.s90s[button].unwrap());
            assert!((high - low).abs() <= low * 0.001);
        }
        // better answers are never due sooner, apart from rounding
        let pairs = low.intervals.windows(2);
        assert!(pairs
            .into_iter()
            .all(|pair| pair[0].unwrap() <= pair[1].unwrap() * 1.001));
        Ok(())
    }

    #[test]
    fn new_cards_get_a_curve_schedule() -> Result<()> {
        let (mut col, deck) = collection(0.9);
        let id = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        let s90 = curve_intervals(&mut col, id, 0.9).s90s[3].unwrap();
        col.answer_easy();
        let memory = col.storage.get_card(id)?.unwrap().memory_state.unwrap();
        assert!((memory.stability - s90).abs() < 0.01 + s90 * 0.001);
        Ok(())
    }

    #[test]
    fn learning_steps_are_ignored() -> Result<()> {
        let (mut col, _) = collection(0.9);
        let deck = DeckAdder::new("Steps")
            .with_config(|config| {
                config.inner.learn_steps = vec![7.0, 77.0];
                config.inner.relearn_steps = vec![7.0];
            })
            .add(&mut col);
        let new = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        let seen = review_card(&mut col, &deck);
        for id in [new, seen] {
            let curve = curve_intervals(&mut col, id, 0.9);
            let states = days(&col.get_scheduling_states(id)?);
            for (days, curve) in states.iter().zip(curve.intervals).take(3) {
                let curve = curve.unwrap();
                // rounded to days from half a day on
                let tolerance = if curve < 0.5 {
                    0.001
                } else {
                    1.0 + curve * 0.2
                };
                assert!((days - curve).abs() <= tolerance, "{days} {curve}");
            }
        }
        Ok(())
    }

    #[test]
    fn undoing_an_answer_brings_back_the_same_intervals() -> Result<()> {
        let (mut col, deck) = collection(0.9);
        let id = review_card(&mut col, &deck);
        let before = curve_intervals(&mut col, id, 0.9);
        col.grade_now(&[id], 2)?;
        let after = curve_intervals(&mut col, id, 0.9);
        assert_ne!(before.intervals, after.intervals);
        col.undo()?;
        let undone = curve_intervals(&mut col, id, 0.9);
        for (before, undone) in before.intervals.iter().zip(undone.intervals) {
            let (before, undone) = (before.unwrap(), undone.unwrap());
            // the clock may have moved on by a second
            assert!((before - undone).abs() < before * 0.001);
        }
        Ok(())
    }

    #[test]
    fn a_missing_interval_leaves_the_fsrs_schedule_alone() {
        let fsrs = fsrs::FSRS::new(&[]).unwrap();
        let mut states = fsrs.next_states(None, 0.9, 0).unwrap();
        let original = states.clone();
        let all = [Some(1.0), Some(2.0), Some(3.0), Some(4.0)];
        for broken in [None, Some(f32::NAN), Some(0.0)] {
            let mut intervals = all;
            intervals[1] = broken;
            replace_schedules(
                &mut states,
                CurveIntervals {
                    intervals,
                    s90s: all,
                },
            );
            assert_eq!(states.good.interval, original.good.interval);
        }
        replace_schedules(
            &mut states,
            CurveIntervals {
                intervals: all,
                s90s: all,
            },
        );
        assert_eq!(states.good.interval, 3.0);
        assert_eq!(states.good.memory.stability, 3.0);
        // the curve has no difficulty of its own
        let difficulty = original.good.memory.difficulty;
        assert_eq!(states.good.memory.difficulty, difficulty);
    }

    #[test]
    fn rescheduling_uses_the_curve_of_the_last_answer() -> Result<()> {
        let (mut col, deck) = collection(0.9);
        let id = review_card(&mut col, &deck);
        col.prepare_curve_schedules();
        let low = col.curve_schedule(id, 0.8).unwrap();
        let high = col.curve_schedule(id, 0.95).unwrap();
        assert!(high.interval < low.interval);
        assert_eq!(high.stability, low.stability);
        // never answered
        let new = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        assert_eq!(col.curve_schedule(new, 0.9), None);
        Ok(())
    }
}
