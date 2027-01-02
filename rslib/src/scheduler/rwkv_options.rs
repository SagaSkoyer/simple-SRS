// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! RWKV settings that apply outside of time budgets.
//!
//! RWKV-Instant decides which cards are due in a deck no time budget covers:
//! every review card with a predicted recall below its deck's desired
//! retention, whatever its due date. Cards are so pulled forward when their
//! recall drops, and held back while it is high. The deck's daily limits,
//! burying and the order of the new cards among themselves apply as usual.
//!
//! Like in a time budget, the cards are shown by the card order of Deck Review
//! Options ([CardGroup]), reviews lowest recall first. That includes cards that
//! are still being learnt or due again the same day: learning steps play no
//! part, and such a card comes back once its recall is low enough.
//!
//! Which cards are below the desired retention changes with every answer. By
//! default, a session keeps up with it: see
//! [Collection::refresh_pulled_queue]. With [RwkvOptions::once_per_day], the
//! day's cards are picked by its first session instead, and kept
//! ([PulledToday]).
//!
//! Decks with a time budget are studied by
//! [Collection::get_time_budget_queued_cards] instead.

use std::cmp::Ordering;
use std::collections::HashMap;
use std::collections::HashSet;

use serde::Deserialize;
use serde::Serialize;

use super::time_budget::CardGroup;
use super::time_budget::CardOrder;
use crate::card::CardQueue;
use crate::card::CardType;
use crate::decks::DueCounts;
use crate::prelude::*;
use crate::storage::ids_to_string;

/// Collection config key holding [RwkvOptions].
pub(crate) const RWKV_OPTIONS_KEY: &str = "rwkvOptions";

/// Collection config key holding [PulledToday]. The onboarding removes it, so
/// that new answers apply straight away.
pub(crate) const PULLED_TODAY_KEY: &str = "rwkvPulledToday";

#[derive(Serialize, Deserialize, Debug, Clone, Copy, Default, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct RwkvOptions {
    /// Pick the due cards once, at the first session of the day, instead of
    /// keeping up with the predictions as cards are answered.
    pub once_per_day: bool,
}

/// How a queue's due cards are picked by predicted recall.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct RecallPull {
    pub once_per_day: bool,
    /// How often a card may be passed in a day. 0 is no limit.
    max_passes: u32,
    /// How often a card may be answered in a day, passed or failed.
    /// 0 is no limit.
    max_total_reviews: u32,
    /// Which group of cards is shown first.
    order: CardOrder,
}

/// The cards picked by the first session of a day.
#[derive(Serialize, Deserialize, Debug, Clone, Default)]
#[serde(default, rename_all = "camelCase")]
struct PulledToday {
    day: u32,
    cards: Vec<CardId>,
    /// The desired retention (percent) of each deck when they were picked.
    /// They are picked again if it is changed.
    retention: HashMap<DeckId, u32>,
}

impl PulledToday {
    fn applies(&self, day: u32, retention: &HashMap<DeckId, f32>) -> bool {
        self.day == day
            && self.retention.iter().all(|(deck, percent)| {
                retention
                    .get(deck)
                    .map_or(true, |current| to_percent(*current) == *percent)
            })
    }
}

fn to_percent(retention: f32) -> u32 {
    (retention * 100.0).round() as u32
}

#[derive(Debug, Clone, Copy)]
pub(crate) struct PulledCard {
    pub deck_id: DeckId,
    pub recall: f32,
    pub queue: CardQueue,
    pub group: CardGroup,
}

/// The cards due by predicted recall.
#[derive(Debug, Clone)]
pub(crate) struct PulledCards {
    pub cards: HashMap<CardId, PulledCard>,
    /// Which group of cards is shown first.
    pub order: CardOrder,
}

impl PulledCards {
    /// Orders two of the cards, lowest recall first.
    pub(crate) fn cmp_recall(&self, a: CardId, b: CardId) -> Ordering {
        let recall = |id| self.cards[&id].recall;
        recall(a).total_cmp(&recall(b)).then(a.cmp(&b))
    }
}

impl Collection {
    pub(crate) fn rwkv_options(&self) -> RwkvOptions {
        self.get_config_optional(RWKV_OPTIONS_KEY)
            .unwrap_or_default()
    }

    fn recall_pull_settings(&self) -> Option<RecallPull> {
        self.state.rwkv_always_on.then(|| {
            let limits = self.time_budget_config();
            RecallPull {
                once_per_day: self.rwkv_options().once_per_day,
                max_passes: limits.max_passes_per_card,
                max_total_reviews: limits.max_total_reviews_per_card,
                order: limits.shared_order(),
            }
        })
    }

    /// RWKV-Instant's probability of recall of the card if shown now. None for
    /// new cards, and if no prediction can be made.
    pub(crate) fn card_retrievability(&mut self, card_id: CardId) -> Result<Option<f32>> {
        let card = self.storage.get_card(card_id)?.or_not_found(card_id)?;
        if card.ctype == CardType::New {
            return Ok(None);
        }
        // a missing or broken model should not get in the way of studying
        let recall = self.predict_recall(&[card]).unwrap_or_else(|err| {
            tracing::warn!(?err, "could not predict the recall of a card");
            vec![]
        });
        Ok(recall.first().copied())
    }

    /// How the queue of `deck_id` is filled by predicted recall, if it is.
    /// Decks with a time budget have their own queue, and a filtered deck
    /// keeps the cards its search asked for.
    pub(crate) fn recall_pull(&mut self, deck_id: DeckId) -> Result<Option<RecallPull>> {
        let Some(pull) = self.recall_pull_settings() else {
            return Ok(None);
        };
        let Some(deck) = self.storage.get_deck(deck_id)? else {
            return Ok(None);
        };
        let pulls = !deck.is_filtered() && self.active_time_budget(deck_id)?.is_none();
        Ok(pulls.then_some(pull))
    }

    /// The due cards of `deck_id` and its subdecks, picking the day's cards if
    /// that is still to be done. None if they are due by date: in the queue of
    /// a filtered deck or time budget, or because the model is missing or
    /// broken, as studying by date is better than not studying at all.
    pub(crate) fn pull_cards_for_queue(&mut self, deck_id: DeckId) -> Result<Option<PulledCards>> {
        let Some(pull) = self.recall_pull(deck_id)? else {
            return Ok(None);
        };
        let deck = self.storage.get_deck(deck_id)?.or_not_found(deck_id)?;
        let deck_ids = self.storage.deck_id_with_children(&deck)?;
        let pulled = if pull.once_per_day {
            self.pick_cards_for_today(pull)
                .and_then(|()| self.pulled_cards(pull, &deck_ids))
        } else {
            self.pulled_cards(pull, &deck_ids)
        };
        match pulled {
            Ok(cards) => Ok(Some(cards)),
            Err(err) => {
                tracing::warn!(?err, "could not pick the due cards by predicted recall");
                Ok(None)
            }
        }
    }

    /// Replaces the counts by date of the decks filled by predicted recall.
    /// Loading the model may take a while, so they are left alone until it
    /// is: [Collection::time_budget_status] does that in the background.
    pub(crate) fn add_pulled_counts(
        &mut self,
        counts: &mut HashMap<DeckId, DueCounts>,
    ) -> Result<()> {
        let Some(pull) = self.recall_pull_settings() else {
            return Ok(());
        };
        if self.state.instant_history.is_none() {
            return Ok(());
        }
        let deck_ids = self.recall_pull_decks()?;
        let pulled = match self.pulled_cards(pull, &deck_ids) {
            Ok(pulled) => pulled,
            Err(err) => {
                tracing::warn!(?err, "could not count the due cards by predicted recall");
                return Ok(());
            }
        };
        for deck_id in &deck_ids {
            if let Some(counts) = counts.get_mut(deck_id) {
                counts.review = 0;
                counts.interday_learning = 0;
                counts.intraday_learning = 0;
                counts.learning = 0;
            }
        }
        for card in pulled.cards.values() {
            if let Some(counts) = counts.get_mut(&card.deck_id) {
                match card.queue {
                    CardQueue::Learn => counts.intraday_learning += 1,
                    CardQueue::DayLearn => counts.interday_learning += 1,
                    _ => counts.review += 1,
                }
                counts.learning = counts.intraday_learning + counts.interday_learning;
            }
        }
        Ok(())
    }

    /// Normal decks that are studied without a time budget, on their own or
    /// as part of a parent deck.
    fn recall_pull_decks(&mut self) -> Result<Vec<DeckId>> {
        let decks = self.storage.get_all_decks()?;
        let top_level = |deck: &Deck| {
            let name = deck.name.components().next().unwrap_or_default();
            name.to_string()
        };
        let mut in_budget = HashSet::new();
        for deck in &decks {
            if deck.name.components().count() == 1 && self.active_time_budget(deck.id)?.is_some() {
                in_budget.insert(top_level(deck));
            }
        }
        Ok(decks
            .iter()
            .filter(|deck| !deck.is_filtered() && !in_budget.contains(&top_level(deck)))
            .map(|deck| deck.id)
            .collect())
    }

    fn desired_retention_by_deck(&self) -> Result<HashMap<DeckId, f32>> {
        let configs = self.storage.get_deck_config_map()?;
        let default = DeckConfig::default();
        Ok(self
            .storage
            .get_all_decks()?
            .iter()
            .filter(|deck| !deck.is_filtered())
            .map(|deck| {
                let config = deck
                    .config_id()
                    .and_then(|id| configs.get(&id))
                    .unwrap_or(&default);
                (deck.id, deck.effective_desired_retention(config))
            })
            .collect())
    }

    /// Picks the cards of every deck for the rest of the day, unless that was
    /// already done today, here or on a synced device.
    fn pick_cards_for_today(&mut self, pull: RecallPull) -> Result<()> {
        let day = self.timing_today()?.days_elapsed;
        let retention = self.desired_retention_by_deck()?;
        if self.picked_today(day, &retention).is_some() {
            return Ok(());
        }
        let deck_ids = self.recall_pull_decks()?;
        let mut cards: Vec<CardId> = self
            .pulled_cards(pull, &deck_ids)?
            .cards
            .into_keys()
            .collect();
        cards.sort_unstable();
        let picked = PulledToday {
            day,
            cards,
            retention: deck_ids
                .into_iter()
                .filter_map(|id| Some((id, to_percent(*retention.get(&id)?))))
                .collect(),
        };
        self.set_config_json(PULLED_TODAY_KEY, &picked, false)?;
        Ok(())
    }

    fn picked_today(&self, day: u32, retention: &HashMap<DeckId, f32>) -> Option<HashSet<CardId>> {
        self.get_config_optional::<PulledToday, _>(PULLED_TODAY_KEY)
            .filter(|picked| picked.applies(day, retention))
            .map(|picked| picked.cards.into_iter().collect())
    }

    /// The cards of `deck_ids` that are due by predicted recall: those below
    /// their deck's desired retention and not answered too often today, or
    /// those picked today and not answered since. Cards to be seen again the
    /// same day are always due by their current recall, as they were not
    /// known when the day's cards were picked. Cards in a filtered deck among
    /// the subdecks are due as its search asked for.
    fn pulled_cards(&mut self, pull: RecallPull, deck_ids: &[DeckId]) -> Result<PulledCards> {
        let today = self.timing_today()?.days_elapsed;
        let retention = self.desired_retention_by_deck()?;
        let picked = if pull.once_per_day {
            self.picked_today(today, &retention)
        } else {
            None
        };
        let answers_today = self.answers_today_by_card()?;

        let queues = [
            CardQueue::Learn as i8,
            CardQueue::Review as i8,
            CardQueue::DayLearn as i8,
        ];
        let mut dids = String::new();
        ids_to_string(&mut dids, deck_ids);
        let mut queue_ids = String::new();
        ids_to_string(&mut queue_ids, queues);
        let card_ids: Vec<CardId> = self
            .storage
            .db
            .prepare(&format!(
                "select id, odid != 0, queue = {} from cards where did in {dids} and queue in {queue_ids}
                 and (odid = 0 or due <= {today})",
                CardQueue::Learn as i8
            ))?
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)))?
            .filter_map(
                |row: rusqlite::Result<(CardId, bool, bool)>| match row {
                    Ok((id, filtered, same_day)) => {
                        let answers = answers_today.get(&id).copied().unwrap_or_default();
                        let wanted = if pull.once_per_day && !same_day {
                            answers.total == 0
                                && picked.as_ref().map_or(true, |picked| picked.contains(&id))
                        } else {
                            (pull.max_passes == 0 || answers.passes < pull.max_passes)
                                && (pull.max_total_reviews == 0
                                    || answers.total < pull.max_total_reviews)
                        };
                        (filtered || wanted).then_some(Ok(id))
                    }
                    Err(err) => Some(Err(err)),
                },
            )
            .collect::<rusqlite::Result<_>>()?;
        let cards = if card_ids.is_empty() {
            vec![]
        } else {
            self.all_cards_for_ids(&card_ids, false)?
        };
        let recalls = if cards.is_empty() {
            vec![]
        } else {
            self.predict_recall(&cards)?
        };
        let cards = cards
            .iter()
            .zip(recalls)
            .filter(|(card, recall)| {
                (picked.is_some() && card.queue != CardQueue::Learn)
                    || card.original_deck_id.0 != 0
                    || retention
                        .get(&card.deck_id)
                        .is_some_and(|desired| recall < desired)
            })
            .map(|(card, recall)| {
                let pulled = PulledCard {
                    deck_id: card.deck_id,
                    recall,
                    queue: card.queue,
                    group: CardGroup::of_review(answers_today.get(&card.id)),
                };
                (card.id, pulled)
            })
            .collect();
        Ok(PulledCards {
            cards,
            order: pull.order,
        })
    }
}

#[cfg(test)]
mod test {
    use anki_proto::deck_config::deck_config::config::ReviewCardOrder;
    use anki_proto::deck_config::deck_config::config::ReviewMix;

    use super::*;
    use crate::decks::NativeDeckName;
    use crate::revlog::RevlogEntry;
    use crate::revlog::RevlogReviewKind;
    use crate::scheduler::time_budget::TIME_BUDGET_CONFIG_KEY;
    use crate::tests::CardAdder;
    use crate::tests::DeckAdder;

    const DAY_MILLIS: i64 = 86_400_000;

    /// A review card in `deck` that came due `due_days_ago` days ago (or, if
    /// negative, is due later), with answers (days ago, button, kind) in its
    /// review log.
    fn review_card(
        col: &mut Collection,
        deck: DeckId,
        due_days_ago: i32,
        answers: &[(i64, u8, RevlogReviewKind)],
    ) -> CardId {
        let card = CardAdder::new()
            .deck(deck)
            .due_dates(["0"])
            .add(col)
            .remove(0);
        // set_due_date only takes days from today, so backdate by hand; the
        // modification time is left alone, as the built queue checks it
        let today = col.timing_today().unwrap().days_elapsed as i64;
        col.storage
            .db
            .execute(
                "update cards set due = ? where id = ?",
                [today - due_days_ago as i64, card.id.0],
            )
            .unwrap();
        // revlog ids must not collide; added, as the time only goes up, too
        static NEXT_OFFSET: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(0);
        let now = TimestampMillis::now().0;
        for (days_ago, button, kind) in answers {
            let offset = NEXT_OFFSET.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            col.storage
                .add_revlog_entry(
                    &RevlogEntry {
                        id: RevlogId(now - days_ago * DAY_MILLIS - 60_000 + offset),
                        cid: card.id,
                        button_chosen: *button,
                        interval: 1,
                        ease_factor: 2500,
                        taken_millis: 5_000,
                        review_kind: *kind,
                        ..Default::default()
                    },
                    false,
                )
                .unwrap();
        }
        card.id
    }

    fn queued_ids(col: &mut Collection) -> Vec<CardId> {
        col.get_queued_cards(100, false)
            .unwrap()
            .cards
            .into_iter()
            .map(|queued| queued.card.id)
            .collect()
    }

    fn set_options(col: &mut Collection, options: RwkvOptions) {
        col.state.rwkv_always_on = true;
        col.state.fsrs_always_on = true;
        col.set_config(RWKV_OPTIONS_KEY, &options).unwrap();
        col.clear_study_queues();
    }

    const LIVE: RwkvOptions = RwkvOptions {
        once_per_day: false,
    };
    const ONCE: RwkvOptions = RwkvOptions { once_per_day: true };

    /// Answered correctly for months, and lately after the failures of
    /// [WEAK], which would otherwise lower the predictions of every card.
    const STRONG: &[(i64, u8, RevlogReviewKind)] = &[
        (100, 3, RevlogReviewKind::Learning),
        (90, 3, RevlogReviewKind::Review),
        (70, 3, RevlogReviewKind::Review),
        (40, 3, RevlogReviewKind::Review),
        (3, 3, RevlogReviewKind::Review),
    ];
    /// Failed again and again.
    const WEAK: &[(i64, u8, RevlogReviewKind)] = &[
        (40, 1, RevlogReviewKind::Learning),
        (39, 3, RevlogReviewKind::Learning),
        (30, 1, RevlogReviewKind::Review),
        (20, 1, RevlogReviewKind::Review),
        (10, 1, RevlogReviewKind::Review),
    ];

    fn deck(col: &mut Collection, name: &str) -> Deck {
        let deck = DeckAdder::new(name)
            .with_config(|config| config.inner.review_order = ReviewCardOrder::Day as i32)
            .add(col);
        col.set_current_deck(deck.id).unwrap();
        deck
    }

    fn set_retention(col: &mut Collection, deck: DeckId, retention: f32) {
        let mut deck = col.storage.get_deck(deck).unwrap().unwrap();
        deck.normal_mut().unwrap().desired_retention = Some(retention);
        col.add_or_update_deck(&mut deck).unwrap();
    }

    fn recall(col: &mut Collection, card: CardId) -> f32 {
        let card = col.storage.get_card(card).unwrap().unwrap();
        col.predict_recall(&[card]).unwrap()[0]
    }

    /// Adds strong cards due in three days, and weak ones, and sets the
    /// deck's desired retention between the two: in a collection this small,
    /// the cards affect each other's predictions a lot.
    fn add_mix(
        col: &mut Collection,
        deck: DeckId,
        strong: usize,
        weak: usize,
    ) -> (Vec<CardId>, Vec<CardId>, f32) {
        let strong: Vec<_> = (0..strong)
            .map(|_| review_card(col, deck, -3, STRONG))
            .collect();
        let weak: Vec<_> = (0..weak)
            .map(|_| review_card(col, deck, -3, WEAK))
            .collect();
        let lowest = strong.iter().map(|card| recall(col, *card));
        let retention = lowest.fold(1.0, f32::min) - 0.02;
        assert!(weak.iter().all(|card| recall(col, *card) < retention));
        set_retention(col, deck, retention);
        (strong, weak, retention)
    }

    fn deck_counts(col: &mut Collection, deck: DeckId) -> (u32, u32) {
        let tree = col.deck_tree(Some(TimestampSecs::now())).unwrap();
        let node = crate::decks::tree::get_deck_in_tree(tree, deck).unwrap();
        (node.learn_count, node.review_count)
    }

    /// Answers the card at the front, a little later than the last one, as
    /// revlog ids are in milliseconds.
    fn answer(col: &mut Collection, good: bool) {
        std::thread::sleep(std::time::Duration::from_millis(2));
        if good {
            col.answer_good();
        } else {
            col.answer_again();
        }
    }

    #[test]
    fn card_retrievability_is_predicted_by_rwkv() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let new = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        let id = review_card(&mut col, deck.id, 0, WEAK);
        let rwkv = recall(&mut col, id);
        assert!((col.card_retrievability(id)?.unwrap() - rwkv).abs() < 0.001);
        assert_eq!(col.card_retrievability(new)?, None);
        Ok(())
    }

    #[test]
    fn recall_decides_what_is_due() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let strong_due = review_card(&mut col, deck.id, 2, STRONG);
        let weak_later = review_card(&mut col, deck.id, -3, WEAK);
        let weak_due = review_card(&mut col, deck.id, 0, WEAK);

        // by date
        assert_eq!(queued_ids(&mut col), vec![strong_due, weak_due]);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 2));

        // by recall: one is pulled forward, and one held back
        let retention = recall(&mut col, strong_due) - 0.02;
        set_retention(&mut col, deck.id, retention);
        set_options(&mut col, LIVE);
        let mut queued = queued_ids(&mut col);
        queued.sort_unstable();
        assert_eq!(queued, vec![weak_later, weak_due]);
        assert_eq!(col.counts(), [0, 0, 2]);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 2));

        // the deck's desired retention is the limit
        set_retention(&mut col, deck.id, 0.999);
        assert_eq!(queued_ids(&mut col).len(), 3);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 3));
        // weakest first
        assert_eq!(queued_ids(&mut col)[2], strong_due);
        set_retention(&mut col, deck.id, 0.1);
        assert_eq!(queued_ids(&mut col), vec![]);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 0));
        assert!(!col.congrats_info()?.review_remaining);
        Ok(())
    }

    #[test]
    fn a_choice_of_fsrs_by_an_earlier_version_is_ignored() -> Result<()> {
        let mut col = Collection::new();
        col.state.rwkv_always_on = true;
        let deck = deck(&mut col, "Plain");
        let weak = review_card(&mut col, deck.id, -3, WEAK);
        col.set_config(RWKV_OPTIONS_KEY, &serde_json::json!({ "allDecks": false }))?;
        col.set_config(
            crate::scheduler::time_budget::STUDY_SETUP_KEY,
            &serde_json::json!({ "useFsrs": true }),
        )?;
        assert_eq!(queued_ids(&mut col), vec![weak]);
        Ok(())
    }

    #[test]
    fn a_stored_choice_of_learning_steps_is_ignored() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let weak = review_card(&mut col, deck.id, -3, WEAK);
        let strong = review_card(&mut col, deck.id, 2, STRONG);
        set_retention(&mut col, deck.id, 0.999);
        set_options(&mut col, LIVE);
        col.set_config(
            crate::scheduler::time_budget::STUDY_SETUP_KEY,
            &serde_json::json!({ "learningSteps": true }),
        )?;
        assert_eq!(queued_ids(&mut col), vec![weak, strong]);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 2));
        Ok(())
    }

    #[test]
    fn the_card_order_applies_to_cards_due_by_recall() -> Result<()> {
        use RevlogReviewKind::Review;
        let mut col = Collection::new();
        // the preset's own mix of new cards and reviews is not used
        let deck = DeckAdder::new("Plain")
            .with_config(|config| {
                config.inner.new_mix = ReviewMix::BeforeReviews as i32;
                config.inner.new_per_day = 2;
            })
            .add(&mut col);
        col.set_current_deck(deck.id)?;
        set_retention(&mut col, deck.id, 1.0);
        let unseen = review_card(&mut col, deck.id, 0, STRONG);
        let failed = review_card(&mut col, deck.id, 0, &[(9, 3, Review), (0, 1, Review)]);
        let passed = review_card(&mut col, deck.id, 0, &[(9, 1, Review), (0, 3, Review)]);
        // the card answered last is not shown first if there is another
        review_card(&mut col, DeckId(1), 0, &[(0, 3, Review)]);
        let new: Vec<_> = (0..3)
            .map(|_| CardAdder::new().deck(deck.id).add(&mut col)[0].id)
            .collect();
        set_options(&mut col, LIVE);

        assert_eq!(
            queued_ids(&mut col),
            vec![new[0], new[1], unseen, failed, passed]
        );
        // a built queue follows a change of the order
        col.set_config(
            TIME_BUDGET_CONFIG_KEY,
            &serde_json::json!({
                "order": ["reReview", "new", "firstReview"],
                "orderWithPassed": ["rePassed", "reReview", "new", "firstReview"],
            }),
        )?;
        assert_eq!(
            queued_ids(&mut col),
            vec![passed, failed, new[0], new[1], unseen]
        );
        // new cards, then all reviews by recall alone
        col.set_config(
            TIME_BUDGET_CONFIG_KEY,
            &serde_json::json!({"newThenByRecall": true}),
        )?;
        let mut by_recall: Vec<_> = [unseen, failed, passed]
            .map(|id| (recall(&mut col, id), id))
            .to_vec();
        by_recall.sort_by(|a, b| a.0.total_cmp(&b.0));
        let mut expected = new[..2].to_vec();
        expected.extend(by_recall.into_iter().map(|(_, id)| id));
        assert_eq!(queued_ids(&mut col), expected);
        Ok(())
    }

    #[test]
    fn limits_keep_the_weakest_cards() -> Result<()> {
        let mut col = Collection::new();
        let deck = DeckAdder::new("Limited")
            .with_config(|config| {
                config.inner.review_order = ReviewCardOrder::Day as i32;
                config.inner.reviews_per_day = 1;
                config.inner.desired_retention = 0.999;
            })
            .add(&mut col);
        col.set_current_deck(deck.id)?;
        review_card(&mut col, deck.id, 2, STRONG);
        let weak = review_card(&mut col, deck.id, -3, WEAK);
        set_options(&mut col, LIVE);
        assert_eq!(queued_ids(&mut col), vec![weak]);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 1));
        Ok(())
    }

    #[test]
    fn failing_cards_pulls_others_in() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let (strong, weak, retention) = add_mix(&mut col, deck.id, 10, 5);
        set_options(&mut col, LIVE);
        assert_eq!(col.counts(), [0, 0, 5]);
        for _ in 0..4 {
            answer(&mut col, false);
            // not enough answers yet
            assert!(!col.prefetch_time_budget_cards()?);
        }
        // failed cards come back when the cards are picked again
        assert_eq!(col.counts(), [0, 0, 1]);
        answer(&mut col, false);
        assert!(recall(&mut col, strong[0]) < retention);
        assert!(col.prefetch_time_budget_cards()?);
        // cards that were due in three days
        assert!(queued_ids(&mut col).iter().any(|id| strong.contains(id)));
        assert_eq!(col.counts(), [0, 5, 10]);
        assert_eq!(deck_counts(&mut col, deck.id), (5, 10));

        // earlier answers can still be undone, and redone
        col.undo()?;
        assert!(weak.contains(&queued_ids(&mut col)[0]));
        assert_eq!(col.counts(), [0, 4, 11]);
        col.redo()?;
        // it comes back with the next pick
        assert_eq!(col.counts(), [0, 4, 10]);
        for _ in 0..5 {
            col.undo()?;
        }
        assert_eq!(col.counts(), [0, 0, 15]);
        assert_eq!(queued_ids(&mut col).len(), 15);

        // passing them takes the others out again
        for _ in 0..5 {
            answer(&mut col, true);
        }
        assert!(col.prefetch_time_budget_cards()?);
        assert!(col.counts()[2] < 10);
        Ok(())
    }

    #[test]
    fn cards_are_picked_again_when_the_queue_runs_out() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let (strong, _, _) = add_mix(&mut col, deck.id, 6, 2);
        set_options(&mut col, LIVE);
        assert_eq!(col.counts(), [0, 0, 2]);
        answer(&mut col, false);
        assert_eq!(col.counts(), [0, 0, 1]);
        answer(&mut col, false);
        // without a prefetch
        assert_eq!(col.counts(), [0, 2, 6]);
        assert!(queued_ids(&mut col).iter().any(|id| strong.contains(id)));
        Ok(())
    }

    /// Cards seen again the same day have no place or timer of their own.
    #[test]
    fn cards_being_learnt_are_ordered_by_recall_too() -> Result<()> {
        for options in [LIVE, ONCE] {
            let mut col = Collection::new();
            let deck = deck(&mut col, "Plain");
            let failed = review_card(&mut col, deck.id, 0, WEAK);
            let weak = review_card(&mut col, deck.id, 0, WEAK);
            let strong = review_card(&mut col, deck.id, 0, STRONG);
            set_retention(&mut col, deck.id, 1.0);
            set_options(&mut col, options);
            // as if failed some time ago, and due again in an hour
            let mut card = col.storage.get_card(failed)?.unwrap();
            card.ctype = CardType::Relearn;
            card.queue = CardQueue::Learn;
            card.due = TimestampSecs::now().adding_secs(3600).0 as i32;
            col.storage.update_card(&card)?;
            col.clear_study_queues();

            let queued = queued_ids(&mut col);
            assert_eq!(queued.len(), 3);
            let mut by_recall = vec![failed, weak, strong];
            let recalls: HashMap<_, _> = by_recall
                .iter()
                .map(|id| (*id, recall(&mut col, *id)))
                .collect();
            by_recall.sort_by(|a, b| recalls[a].total_cmp(&recalls[b]).then(a.cmp(b)));
            assert_eq!(queued, by_recall);
            assert_eq!(col.counts(), [0, 1, 2]);
            assert_eq!(deck_counts(&mut col, deck.id), (1, 2));

            // not shown while the recall is high enough, even if it is due
            card.due = TimestampSecs::now().0 as i32 - 60;
            col.storage.update_card(&card)?;
            set_retention(&mut col, deck.id, recalls[&failed] - 0.05);
            col.clear_study_queues();
            assert!(!queued_ids(&mut col).contains(&failed));
            assert_eq!(deck_counts(&mut col, deck.id).0, 0);
        }
        Ok(())
    }

    #[test]
    fn a_failed_card_comes_back_when_its_recall_is_low() -> Result<()> {
        for options in [LIVE, ONCE] {
            let mut col = Collection::new();
            let deck = deck(&mut col, "Plain");
            let card = review_card(&mut col, deck.id, 0, WEAK);
            set_retention(&mut col, deck.id, 1.0);
            set_options(&mut col, options);
            answer(&mut col, false);
            assert_eq!(col.storage.get_card(card)?.unwrap().queue, CardQueue::Learn);
            // no need to wait for the time it is due
            assert_eq!(queued_ids(&mut col), vec![card]);
            col.undo()?;
            assert_eq!(queued_ids(&mut col), vec![card]);
            col.redo()?;
            assert_eq!(queued_ids(&mut col), vec![card]);
        }
        Ok(())
    }

    #[test]
    fn a_card_is_pulled_until_it_was_passed_often_enough() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        review_card(&mut col, deck.id, 0, WEAK);
        col.set_config(
            TIME_BUDGET_CONFIG_KEY,
            &serde_json::json!({"dailyPassLimit": 3}),
        )?;
        // nothing ever gets there
        set_retention(&mut col, deck.id, 1.0);
        set_options(&mut col, LIVE);
        let mut answers = 0;
        while !queued_ids(&mut col).is_empty() {
            answer(&mut col, true);
            answers += 1;
            assert!(answers < 10);
        }
        assert_eq!(answers, 3);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 0));
        Ok(())
    }

    #[test]
    fn siblings_are_buried_after_a_refresh() -> Result<()> {
        let mut col = Collection::new();
        let deck = DeckAdder::new("Siblings")
            .with_config(|config| {
                config.inner.bury_reviews = true;
                config.inner.desired_retention = 1.0;
            })
            .add(&mut col);
        col.set_current_deck(deck.id)?;
        for _ in 0..4 {
            let first = review_card(&mut col, deck.id, 0, WEAK);
            let second = review_card(&mut col, deck.id, -3, STRONG);
            let note = col.storage.get_card(first)?.unwrap().note_id;
            col.storage.db.execute(
                "update cards set nid = ?, ord = 1 where id = ?",
                [note.0, second.0],
            )?;
        }
        set_options(&mut col, LIVE);
        assert_eq!(col.counts(), [0, 0, 4]);
        for index in 0..20 {
            // as in the background, with a card on screen
            let shown = queued_ids(&mut col);
            col.refresh_pulled_queue()?;
            assert_eq!(queued_ids(&mut col).first(), shown.first());
            if shown.is_empty() {
                break;
            }
            answer(&mut col, index % 3 != 0);
            if index % 4 == 3 {
                col.undo()?;
                col.refresh_pulled_queue()?;
            }
        }
        Ok(())
    }

    #[test]
    fn once_per_day_keeps_the_first_pick() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let other = DeckAdder::new("Other").add(&mut col);
        let elsewhere = review_card(&mut col, other.id, -3, WEAK);
        let (strong, _, retention) = add_mix(&mut col, deck.id, 10, 5);
        set_options(&mut col, ONCE);
        assert_eq!(col.counts(), [0, 0, 5]);
        assert_eq!(deck_counts(&mut col, deck.id), (0, 5));

        answer(&mut col, true);
        for _ in 0..4 {
            answer(&mut col, false);
        }
        assert!(!col.prefetch_time_budget_cards()?);
        // now weak as well, but they were not picked
        assert!(recall(&mut col, strong[0]) < retention);
        assert_eq!(col.counts(), [0, 4, 0]);
        assert_eq!(deck_counts(&mut col, deck.id), (4, 0));
        // an answer can be undone
        col.undo()?;
        assert_eq!(col.counts(), [0, 3, 1]);
        // the pick outlives the queue
        col.clear_study_queues();
        assert_eq!(col.counts(), [0, 3, 1]);

        // all decks were picked together
        col.set_current_deck(other.id)?;
        assert_eq!(queued_ids(&mut col), vec![elsewhere]);

        // a different desired retention is asking for a new pick
        set_retention(&mut col, deck.id, 0.999);
        col.set_current_deck(deck.id)?;
        assert_eq!(col.counts(), [0, 3, 11]);

        // and so is a new day
        let picked: PulledToday = col.get_config_optional(PULLED_TODAY_KEY).unwrap();
        let retention = col.desired_retention_by_deck()?;
        assert!(picked.applies(picked.day, &retention));
        assert!(!picked.applies(picked.day + 1, &retention));
        Ok(())
    }

    #[test]
    fn new_cards_and_filtered_decks_are_left_alone() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Plain");
        let new_cards = CardAdder::new().deck(deck.id).add(&mut col).len();
        let strong = review_card(&mut col, deck.id, -3, STRONG);
        set_options(&mut col, LIVE);
        assert_eq!(col.counts(), [new_cards, 0, 0]);

        let mut filtered = Deck::new_filtered();
        filtered.name = NativeDeckName::from_native_str("Plain\x1fFiltered");
        let config = filtered.filtered_mut()?;
        config.search_terms.truncate(1);
        config.search_terms[0].search = "is:review".into();
        col.add_or_update_deck(&mut filtered)?;
        col.rebuild_filtered_deck(filtered.id)?;
        // what its search asked for is due, on its own or in the parent deck
        assert_eq!(deck_counts(&mut col, filtered.id), (0, 1));
        assert!(queued_ids(&mut col).contains(&strong));
        col.set_current_deck(filtered.id)?;
        assert_eq!(queued_ids(&mut col), vec![strong]);
        Ok(())
    }

    #[test]
    fn budget_decks_keep_their_own_queue() -> Result<()> {
        let mut col = Collection::new();
        let deck = deck(&mut col, "Budget");
        set_options(&mut col, LIVE);
        assert!(col.recall_pull(deck.id)?.is_some());
        assert!(col.recall_pull_decks()?.contains(&deck.id));

        let config: crate::scheduler::time_budget::TimeBudgetConfig = serde_json::from_str(
            &format!(r#"{{"decks": {{"{}": {{"minutes": 20}}}}}}"#, deck.id.0),
        )?;
        col.set_config(
            crate::scheduler::time_budget::TIME_BUDGET_CONFIG_KEY,
            &config,
        )?;
        assert!(col.recall_pull(deck.id)?.is_none());
        assert!(!col.recall_pull_decks()?.contains(&deck.id));
        Ok(())
    }
}
