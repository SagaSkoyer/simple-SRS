// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! Time-budget study sessions driven by RWKV-Instant.
//!
//! A deck with a time budget (and its subdecks) is studied differently from
//! a normal deck: instead of Anki's due queue, every learning, review and
//! relearning card is scored by the RWKV-Instant model, and the card with
//! the lowest predicted recall is shown first. Cards whose due date has not
//! arrived yet are pulled forward. Answers still get a due date as in any
//! other deck; see [super::curve].
//!
//! A card is shown while:
//! - time is left in the day's budget and its recall is below the maximum
//!   desired retention, or
//! - its recall is below the minimum desired retention, even once the budget is
//!   used up.
//!
//! So a session ends early when no card is below the maximum, and runs over
//! the budget until every card is at or above the minimum. Cards answered
//! or passed the configured number of times today are not shown again.
//!
//! A day with 0 minutes skips the deck: it keeps its (empty) budget, and no
//! card is shown, whatever its recall, unless the user continues.
//!
//! New cards are shown while time is left, up to the daily new card limits
//! of the deck and its subdecks. Once the goal is reached, the user may
//! continue for the rest of the day ([Collection::continue_time_budget]):
//! reviews are then shown whatever their recall, lowest first, so each card
//! studied has a higher recall than the last. New cards stay within the rest of
//! the day's limits.
//!
//! The endless mode ([ENDLESS_MODE_KEY]) is a switch that overrides the time
//! and retention limits above, and the settings of decks without a budget,
//! while it is on: every normal deck shows its reviews whatever their recall
//! and however often they were answered, and never runs out. The card order
//! still applies, and so do the daily new card limits. The user may cap how
//! often a card is shown per day ([EndlessCaps]); reviews then run out once
//! every card is at its cap.

pub(crate) mod history;

use std::collections::HashMap;
use std::collections::HashSet;

use anki_proto::scheduler::time_budget_status_response;
use anki_proto::scheduler::TimeBudgetStatusResponse;
use fsrs::FSRS5_DEFAULT_DECAY;
use serde::Deserialize;
use serde::Serialize;

use self::history::QueryCard;
use super::queue::QueueEntryKind;
use super::queue::QueuedCard;
use super::queue::QueuedCards;
use crate::card::CardQueue;
use crate::card::FsrsMemoryState;
use crate::decks::immediate_parent_name;
use crate::decks::limits::RemainingLimits;
use crate::decks::Deck;
use crate::prelude::*;
use crate::storage::ids_to_string;

/// Collection config key holding [TimeBudgetConfig].
pub(crate) const TIME_BUDGET_CONFIG_KEY: &str = "rwkvTimeBudget";
/// Collection config key holding the day on which each budget deck was
/// continued past its goal, keyed by deck id. Kept apart from
/// [TIME_BUDGET_CONFIG_KEY] so that saving the settings does not drop it.
pub(crate) const TIME_BUDGET_CONTINUED_KEY: &str = "rwkvTimeBudgetContinued";

/// Collection config key holding [StudySetup]. Kept apart from
/// [TIME_BUDGET_CONFIG_KEY] so that a version that does not know it leaves it
/// alone when it saves the settings.
pub(crate) const STUDY_SETUP_KEY: &str = "studySetup";

/// Collection config key of the switch for the endless mode. Kept apart from
/// the settings it overrides, so they are back as they were once it is off.
pub(crate) const ENDLESS_MODE_KEY: &str = "endlessMode";
/// Collection config key holding [EndlessCaps].
pub(crate) const ENDLESS_CAPS_KEY: &str = "endlessReviewCaps";

/// The cap that is stored for no limit (∞).
pub(crate) const NO_ENDLESS_CAP: u32 = 99_999;

/// How many times a card may be answered per day in the endless mode.
/// [NO_ENDLESS_CAP] is no limit; so is 0, which older versions stored for it.
#[derive(Serialize, Deserialize, Debug, Clone, Copy, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct EndlessCaps {
    /// On the day the card was introduced, counting its introduction.
    pub first_day: u32,
    /// On every day after that.
    pub later_days: u32,
}

impl Default for EndlessCaps {
    fn default() -> Self {
        Self {
            first_day: NO_ENDLESS_CAP,
            later_days: NO_ENDLESS_CAP,
        }
    }
}

/// Stored for no limit (∞) on the passes or the total reviews of a card.
const NO_REVIEW_CAP: u32 = 9_999;

/// How often a card was answered today.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub(crate) struct AnswersToday {
    /// Whether passed or failed.
    pub total: u32,
    /// Any answer but Again.
    pub passes: u32,
    /// The latest answer was Again.
    pub failed_last: bool,
}

/// What was chosen in the onboarding; see qt/aqt/onboarding.py.
#[derive(Serialize, Deserialize, Debug, Clone, Default, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct StudySetup {
    /// Study time per day of each top-level deck without settings of its own.
    /// Unset, such decks have no budget.
    pub default_minutes: Option<u32>,
}

/// The queues of the cards that have a recall to predict.
const REVIEW_QUEUES: [CardQueue; 3] = [CardQueue::Learn, CardQueue::Review, CardQueue::DayLearn];

/// Revlog entries that took study time today. Filtered previews (factor 0)
/// are not real answers.
const STUDIED_CONDITION: &str =
    "r.ease between 1 and 4 and r.type in (0, 1, 2, 3) and not (r.type = 3 and r.factor = 0)";

/// Stored settings: the time per deck, and the review and retention limits
/// shared by all decks with a budget.
#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct TimeBudgetConfig {
    /// Keyed by deck id.
    pub decks: HashMap<String, DeckBudgetEntry>,
    /// A card passed this many times today is not shown again today.
    /// [NO_REVIEW_CAP] is no limit.
    ///
    /// The limits on reviews were stored under other names before (such as
    /// maxReviewsPerCard). Those are ignored, so that everyone starts from
    /// the defaults.
    #[serde(rename = "dailyPassLimit")]
    pub max_passes_per_card: u32,
    /// A card answered this many times today, passed or failed, is not shown
    /// again today. [NO_REVIEW_CAP] is no limit.
    #[serde(rename = "dailyReviewLimit")]
    pub max_total_reviews_per_card: u32,
    pub min_dr: u32,
    pub max_dr: u32,
    pub ideal_min: u32,
    pub ideal_max: u32,
    /// Which group of cards is shown first. Written without
    /// [CardGroup::RePassed], as versions that do not know it fail to read the
    /// settings otherwise.
    pub order: Vec<CardGroup>,
    /// `order` with [CardGroup::RePassed] in its place; see [stored_order].
    #[serde(skip_serializing_if = "Option::is_none")]
    pub order_with_passed: Option<Vec<CardGroup>>,
    /// Use [CardOrder::NewThenRecall] in place of `order`, which is kept.
    pub new_then_by_recall: bool,
    /// Stored under a key of its own.
    #[serde(skip)]
    pub setup: StudySetup,
}

/// The groups a session draws from, in a configurable order.
#[derive(Serialize, Deserialize, Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[serde(rename_all = "camelCase")]
pub(crate) enum CardGroup {
    /// Cards not answered yet today, lowest predicted recall first.
    FirstReview,
    /// New cards, within the deck's new card limit, in the deck's order.
    New,
    /// Cards answered earlier today whose latest answer was Again, lowest
    /// predicted recall first.
    ReReview,
    /// Cards answered earlier today whose latest answer was a pass, lowest
    /// predicted recall first.
    RePassed,
}

impl CardGroup {
    /// The group of a card that is not new, given its answers today.
    pub(crate) fn of_review(answers: Option<&AnswersToday>) -> Self {
        match answers {
            None => Self::FirstReview,
            Some(answers) if answers.failed_last => Self::ReReview,
            Some(_) => Self::RePassed,
        }
    }
}

/// Which cards are shown first.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum CardOrder {
    /// One group after the other. Has every group exactly once.
    Groups([CardGroup; 4]),
    /// New cards, then all reviews by predicted recall, whatever their group.
    NewThenRecall,
}

impl CardOrder {
    /// Cards of a lower rank are shown first; those of the same rank are
    /// sorted among themselves.
    pub(crate) fn rank(&self, group: CardGroup) -> usize {
        match self {
            Self::Groups(groups) => groups
                .iter()
                .position(|other| *other == group)
                .unwrap_or(groups.len()),
            Self::NewThenRecall => (group != CardGroup::New) as usize,
        }
    }
}

impl Default for CardOrder {
    fn default() -> Self {
        Self::Groups(DEFAULT_ORDER)
    }
}

pub(crate) const DEFAULT_ORDER: [CardGroup; 4] = [
    CardGroup::New,
    CardGroup::FirstReview,
    CardGroup::ReReview,
    CardGroup::RePassed,
];

/// Every group exactly once: `order` first, then any it leaves out in the
/// default order. Passed cards follow the failed ones if left out, as the two
/// were one group before.
fn complete_order(order: &[CardGroup]) -> [CardGroup; 4] {
    let mut out: Vec<CardGroup> = vec![];
    for group in order.iter().chain(DEFAULT_ORDER.iter()) {
        if out.contains(group) {
            continue;
        }
        out.push(*group);
        if *group == CardGroup::ReReview && !order.contains(&CardGroup::RePassed) {
            out.push(CardGroup::RePassed);
        }
    }
    out.try_into().unwrap_or(DEFAULT_ORDER)
}

/// The order that was stored as `order` and, by versions that know of passed
/// cards, as `with_passed`. The latter is out of date if the two disagree: an
/// older version has changed `order` since.
fn stored_order(order: &[CardGroup], with_passed: Option<&[CardGroup]>) -> CardOrder {
    let known_before = |groups: &[CardGroup]| {
        let mut groups = complete_order(groups).to_vec();
        groups.retain(|group| *group != CardGroup::RePassed);
        groups
    };
    CardOrder::Groups(match with_passed {
        Some(groups) if known_before(groups) == known_before(order) => complete_order(groups),
        _ => complete_order(order),
    })
}

impl Default for TimeBudgetConfig {
    fn default() -> Self {
        let defaults = DeckTimeBudget::default();
        Self {
            decks: HashMap::new(),
            max_passes_per_card: defaults.max_passes_per_card,
            max_total_reviews_per_card: defaults.max_total_reviews_per_card,
            min_dr: defaults.min_dr,
            max_dr: defaults.max_dr,
            ideal_min: defaults.ideal_min,
            ideal_max: defaults.ideal_max,
            order: DEFAULT_ORDER.to_vec(),
            order_with_passed: None,
            new_then_by_recall: false,
            setup: StudySetup::default(),
        }
    }
}

#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct DeckBudgetEntry {
    pub enabled: bool,
    /// Desired study time per day.
    pub minutes: u32,
    /// Settings this deck does not take from the shared ones. Kept in its
    /// own object, so the per-deck keys of an older format are still
    /// ignored.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub overrides: Option<DeckOverrides>,
}

impl Default for DeckBudgetEntry {
    fn default() -> Self {
        let defaults = DeckTimeBudget::default();
        Self {
            enabled: defaults.enabled,
            minutes: defaults.minutes,
            overrides: None,
        }
    }
}

/// What one deck uses in place of the shared settings. An unset field
/// (`None`) uses the shared one.
#[derive(Serialize, Deserialize, Debug, Clone, Default, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct DeckOverrides {
    #[serde(rename = "dailyPassLimit", skip_serializing_if = "Option::is_none")]
    pub max_passes_per_card: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub min_dr: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub max_dr: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ideal_min: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ideal_max: Option<u32>,
    /// Which group of cards this deck shows first.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub order: Option<Vec<CardGroup>>,
    /// As [TimeBudgetConfig::order_with_passed].
    #[serde(skip_serializing_if = "Option::is_none")]
    pub order_with_passed: Option<Vec<CardGroup>>,
    /// Study time for each day of the week, Monday first, in place of the
    /// deck's single [DeckBudgetEntry::minutes].
    #[serde(skip_serializing_if = "Option::is_none")]
    pub weekday_minutes: Option<Vec<u32>>,
}

impl DeckOverrides {
    /// The time set aside for `weekday` (0 is Monday), if any.
    fn minutes_for(&self, weekday: usize) -> Option<u32> {
        self.weekday_minutes.as_ref()?.get(weekday).copied()
    }
}

impl TimeBudgetConfig {
    /// The order shared by the decks without one of their own.
    pub(crate) fn shared_order(&self) -> CardOrder {
        if self.new_then_by_recall {
            CardOrder::NewThenRecall
        } else {
            stored_order(&self.order, self.order_with_passed.as_deref())
        }
    }

    /// The active budget of a deck on `weekday` (0 is Monday), with the
    /// shared limits applied where the deck does not override them.
    fn budget_for(&self, deck_id: DeckId, weekday: usize) -> Option<DeckTimeBudget> {
        self.budget_from_entry(self.decks.get(&deck_id.0.to_string())?, weekday)
    }

    /// As [Self::budget_for], but a top-level deck without settings of its own
    /// gets the default time, if there is one.
    fn budget_or_default(&self, deck: &Deck, weekday: usize) -> Option<DeckTimeBudget> {
        if deck.is_filtered() {
            return None;
        }
        if self.decks.contains_key(&deck.id.0.to_string()) {
            return self.budget_for(deck.id, weekday);
        }
        let minutes = self.setup.default_minutes?;
        if deck.name.components().count() > 1 {
            return None;
        }
        let entry = DeckBudgetEntry {
            minutes,
            ..Default::default()
        };
        self.budget_from_entry(&entry, weekday)
    }

    fn budget_from_entry(&self, entry: &DeckBudgetEntry, weekday: usize) -> Option<DeckTimeBudget> {
        let overrides = entry.overrides.clone().unwrap_or_default();
        Some(DeckTimeBudget {
            enabled: entry.enabled,
            minutes: overrides.minutes_for(weekday).unwrap_or(entry.minutes),
            max_passes_per_card: overrides
                .max_passes_per_card
                .unwrap_or(self.max_passes_per_card),
            max_total_reviews_per_card: self.max_total_reviews_per_card,
            min_dr: overrides.min_dr.unwrap_or(self.min_dr),
            max_dr: overrides.max_dr.unwrap_or(self.max_dr),
            ideal_min: overrides.ideal_min.unwrap_or(self.ideal_min),
            ideal_max: overrides.ideal_max.unwrap_or(self.ideal_max),
            order: match &overrides.order {
                Some(order) => stored_order(order, overrides.order_with_passed.as_deref()),
                None => self.shared_order(),
            },
            max_reviews_first_day: None,
            endless: false,
        })
        .filter(|budget| budget.enabled)
    }

    fn active_deck_ids(&self, weekday: usize) -> impl Iterator<Item = DeckId> + '_ {
        self.decks
            .keys()
            .filter_map(|id| id.parse().ok().map(DeckId))
            .filter(move |id| self.budget_for(*id, weekday).is_some())
    }
}

/// The settings that apply to one deck with a budget.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct DeckTimeBudget {
    pub enabled: bool,
    /// Desired study time per day. 0 skips the deck that day.
    pub minutes: u32,
    /// A card passed this many times today is not shown again today. 0 is no
    /// limit.
    pub max_passes_per_card: u32,
    /// A card answered this many times today, passed or failed, is not shown
    /// again today. 0 is no limit.
    pub max_total_reviews_per_card: u32,
    /// Used in place of `max_total_reviews_per_card` for cards introduced
    /// today.
    pub max_reviews_first_day: Option<u32>,
    /// Percent. Cards below this are shown even once the budget is used up.
    pub min_dr: u32,
    /// Percent. Only cards below this are shown.
    pub max_dr: u32,
    /// Percent. The band inside [min_dr, max_dr] that retention is meant to
    /// sit in, shown on the Retention Over Time graph. Does not affect which
    /// cards a session shows.
    pub ideal_min: u32,
    pub ideal_max: u32,
    pub order: CardOrder,
    /// Not a budget: reviews never end, whatever their predicted recall.
    pub endless: bool,
}

impl Default for DeckTimeBudget {
    fn default() -> Self {
        Self {
            enabled: true,
            minutes: 30,
            max_passes_per_card: NO_REVIEW_CAP,
            max_total_reviews_per_card: NO_REVIEW_CAP,
            max_reviews_first_day: None,
            min_dr: 60,
            max_dr: 95,
            ideal_min: 80,
            ideal_max: 90,
            order: CardOrder::default(),
            endless: false,
        }
    }
}

impl DeckTimeBudget {
    /// What every deck is studied with in the endless mode.
    fn endless(caps: EndlessCaps, order: CardOrder) -> Self {
        Self {
            minutes: 0,
            max_passes_per_card: 0,
            max_total_reviews_per_card: caps.later_days,
            max_reviews_first_day: Some(caps.first_day),
            order,
            endless: true,
            ..Default::default()
        }
    }

    fn budget_secs(&self) -> i64 {
        self.minutes as i64 * 60
    }

    /// The ideal band, held inside [min_dr, max_dr] and in order, so the
    /// shading on the Retention Over Time graph stays coherent however the
    /// settings were left.
    pub(crate) fn ideal_band(&self) -> (u32, u32) {
        let low = self.min_dr.min(self.max_dr);
        let ideal_min = self.ideal_min.clamp(low, self.max_dr);
        let ideal_max = self.ideal_max.clamp(ideal_min, self.max_dr);
        (ideal_min, ideal_max)
    }

    /// The recall below which cards are shown, given the time left.
    fn threshold(&self, remaining_secs: i64) -> f32 {
        let percent = if remaining_secs > 0 {
            self.max_dr
        } else {
            self.min_dr.min(self.max_dr)
        };
        percent.min(100) as f32 / 100.0
    }
}

/// The budget that applies to a deck: its own, or its nearest configured
/// ancestor's.
#[derive(Debug, Clone)]
pub(crate) struct ActiveTimeBudget {
    pub root: Deck,
    pub budget: DeckTimeBudget,
}

/// Cards scored together and shown in turn, without scoring again.
const BATCH_SIZE: usize = 10;
/// The next batch is scored once this many cards of the current one are left
/// (after five of ten have been answered).
const REFILL_AT: usize = 5;
/// Answers after which a deck without a budget picks its due cards again:
/// as often as a batch is scored.
const REFRESH_AFTER: usize = BATCH_SIZE - REFILL_AT;

/// The next cards of a time-budget session, lowest predicted recall first.
/// Answered cards are removed; the batch is dropped whenever Anki's study
/// queues would be rebuilt (edits, undo, setting changes).
#[derive(Debug, Clone)]
pub(crate) struct TimeBudgetBatch {
    study_deck: DeckId,
    budget: DeckTimeBudget,
    day: u32,
    cards: Vec<Candidate>,
    /// The reviews with the lowest predicted recall when scored, lowest
    /// first, minus those answered since. Unlike `cards`, whatever their group.
    lowest_recalls: Vec<(CardId, f32)>,
    /// Cards eligible when scored, minus those answered since.
    new_count: usize,
    learning_count: usize,
    review_count: usize,
}

impl TimeBudgetBatch {
    fn serves(&self, study_deck: DeckId, budget: &DeckTimeBudget, day: u32) -> bool {
        self.study_deck == study_deck && &self.budget == budget && self.day == day
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct Candidate {
    card_id: CardId,
    /// Unused for new cards.
    retrievability: f32,
    learning: bool,
    group: CardGroup,
}

impl Candidate {
    /// Whether the card may be shown, given the recall threshold and whether
    /// new cards may be introduced.
    fn eligible(&self, threshold: f32, new_allowed: bool) -> bool {
        match self.group {
            CardGroup::New => new_allowed,
            CardGroup::FirstReview | CardGroup::ReReview | CardGroup::RePassed => {
                self.retrievability < threshold
            }
        }
    }
}

/// Cards to show, by their rank in `order`; reviews lowest recall first, new
/// cards in the order given. The card answered last is not repeated
/// straight away when another card can be shown instead.
fn select_candidates(
    candidates: Vec<Candidate>,
    threshold: f32,
    new_allowed: bool,
    order: CardOrder,
    last_answered: Option<CardId>,
) -> Vec<Candidate> {
    let (mut selected, mut reviews): (Vec<Candidate>, Vec<Candidate>) = candidates
        .into_iter()
        .filter(|candidate| candidate.eligible(threshold, new_allowed))
        .partition(|candidate| candidate.group == CardGroup::New);
    reviews.sort_by(|a, b| {
        a.retrievability
            .total_cmp(&b.retrievability)
            .then(a.card_id.cmp(&b.card_id))
    });
    selected.append(&mut reviews);
    // stable, so the cards of each rank stay sorted as above
    selected.sort_by_key(|card| order.rank(card.group));
    if selected.len() > 1 && Some(selected[0].card_id) == last_answered {
        selected.swap(0, 1);
    }
    selected
}

/// How a session stands today.
struct SessionState {
    /// Negative once the budget is used up.
    remaining_secs: i64,
    /// Continued past the goal today.
    continued: bool,
}

impl SessionState {
    /// The deck is given no time today, so no card is shown unless the user
    /// continues.
    fn skipped(&self, budget: &DeckTimeBudget) -> bool {
        budget.minutes == 0 && !self.continued
    }

    /// New cards are introduced while time is left, and once continued.
    fn new_allowed(&self) -> bool {
        self.remaining_secs > 0 || self.continued
    }

    /// The recall below which reviews are shown: any recall once continued,
    /// and none on a skipped day.
    fn threshold(&self, budget: &DeckTimeBudget) -> f32 {
        if self.continued {
            f32::INFINITY
        } else if self.skipped(budget) {
            0.0
        } else {
            budget.threshold(self.remaining_secs)
        }
    }
}

/// Remaining new card limits of a deck tree; see
/// [Collection::time_budget_new_limits].
struct NewLimits {
    remaining: HashMap<DeckId, u32>,
    /// The decks whose limits a card in the key deck counts against.
    chains: HashMap<DeckId, Vec<DeckId>>,
}

/// The cards, in order, that fit within the limits of their deck and its
/// ancestors.
fn within_new_limits(cards: Vec<(CardId, DeckId)>, mut limits: NewLimits) -> Vec<CardId> {
    let mut out = vec![];
    for (card_id, deck_id) in cards {
        let Some(chain) = limits.chains.get(&deck_id) else {
            continue;
        };
        if chain
            .iter()
            .all(|deck| limits.remaining.get(deck).copied().unwrap_or(0) > 0)
        {
            for deck in chain {
                if let Some(left) = limits.remaining.get_mut(deck) {
                    *left -= 1;
                }
            }
            out.push(card_id);
        }
    }
    out
}

impl Collection {
    pub(crate) fn time_budget_config(&self) -> TimeBudgetConfig {
        TimeBudgetConfig {
            setup: self
                .get_config_optional(STUDY_SETUP_KEY)
                .unwrap_or_default(),
            ..self
                .get_config_optional(TIME_BUDGET_CONFIG_KEY)
                .unwrap_or_default()
        }
    }

    /// Every deck with a budget on `weekday` (0 is Monday), its own or the
    /// default.
    fn active_time_budgets(
        &self,
        config: &TimeBudgetConfig,
        weekday: usize,
    ) -> Result<Vec<ActiveTimeBudget>> {
        let decks = if config.setup.default_minutes.is_some() {
            self.storage.get_all_decks()?
        } else {
            let mut decks = vec![];
            for deck_id in config.active_deck_ids(weekday) {
                decks.extend(self.storage.get_deck(deck_id)?);
            }
            decks
        };
        Ok(decks
            .into_iter()
            .filter_map(|deck| {
                let budget = config.budget_or_default(&deck, weekday)?;
                Some(ActiveTimeBudget { root: deck, budget })
            })
            .collect())
    }

    /// Whether the endless mode is on.
    pub(crate) fn endless_mode(&self) -> bool {
        self.get_config_optional::<bool, _>(ENDLESS_MODE_KEY)
            .unwrap_or_default()
    }

    fn endless_caps(&self) -> EndlessCaps {
        self.get_config_optional(ENDLESS_CAPS_KEY)
            .unwrap_or_default()
    }

    /// Whether the endless mode has nothing left to show in a deck because its
    /// reviews are all at their cap, rather than because it has none.
    pub(crate) fn endless_caps_reached(&mut self, deck_id: DeckId) -> Result<bool> {
        if !self.endless_mode() {
            return Ok(false);
        }
        let Some(active) = self.active_time_budget(deck_id)? else {
            return Ok(false);
        };
        let deck_ids = self.storage.deck_id_with_children(&active.root)?;
        let mut cards = self.cards_in_queues(&deck_ids, &REVIEW_QUEUES)?;
        if cards.is_empty() {
            return Ok(false);
        }
        self.drop_cards_at_cap(&mut cards, &active.budget)?;
        Ok(cards.is_empty())
    }

    /// What the deck is studied with, if not Anki's own queues: its time
    /// budget, or the endless mode in place of any budget.
    pub(crate) fn active_time_budget(
        &mut self,
        deck_id: DeckId,
    ) -> Result<Option<ActiveTimeBudget>> {
        if self.endless_mode() {
            let Some(root) = self
                .storage
                .get_deck(deck_id)?
                .filter(|deck| !deck.is_filtered())
            else {
                return Ok(None);
            };
            // a deck with a budget may have an order of its own
            let order = match self.configured_time_budget(deck_id)? {
                Some(active) => active.budget.order,
                None => self.time_budget_config().shared_order(),
            };
            let budget = DeckTimeBudget::endless(self.endless_caps(), order);
            return Ok(Some(ActiveTimeBudget { root, budget }));
        }
        self.configured_time_budget(deck_id)
    }

    /// The budget set for a deck, even if the endless mode overrides it.
    pub(crate) fn configured_time_budget(
        &mut self,
        deck_id: DeckId,
    ) -> Result<Option<ActiveTimeBudget>> {
        let config = self.time_budget_config();
        let weekday = self.time_budget_weekday()?;
        if config.setup.default_minutes.is_none()
            && config.active_deck_ids(weekday).next().is_none()
        {
            return Ok(None);
        }
        let Some(deck) = self.storage.get_deck(deck_id)? else {
            return Ok(None);
        };
        if deck.is_filtered() {
            return Ok(None);
        }
        let parents = self.storage.parent_decks(&deck)?;
        for deck in std::iter::once(deck).chain(parents) {
            if let Some(budget) = config.budget_or_default(&deck, weekday) {
                return Ok(Some(ActiveTimeBudget { root: deck, budget }));
            }
        }
        Ok(None)
    }

    fn day_start_millis(&mut self) -> Result<i64> {
        Ok((self.timing_today()?.next_day_at.0 - 86_400) * 1000)
    }

    /// The day of the week the current scheduler day falls on, 0 for
    /// Monday. Taken from the day's start, so a session that runs past
    /// midnight keeps the weekday it began on, as the rollover hour says.
    pub(crate) fn time_budget_weekday(&mut self) -> Result<usize> {
        use chrono::Datelike;
        let day_start = TimestampSecs(self.timing_today()?.next_day_at.0 - 86_400);
        let offset = day_start.local_utc_offset()?;
        Ok(day_start.datetime(offset)?.weekday().num_days_from_monday() as usize)
    }

    /// Seconds spent today answering cards whose home deck is in `deck_ids`.
    fn secs_studied_today(&mut self, deck_ids: &[DeckId]) -> Result<i64> {
        let day_start = self.day_start_millis()?;
        let mut ids = String::new();
        ids_to_string(&mut ids, deck_ids);
        let millis: i64 = self.storage.db.query_row(
            &format!(
                "select coalesce(sum(r.time), 0) from revlog r join cards c on c.id = r.cid
                 where r.id >= ? and {STUDIED_CONDITION}
                 and (case when c.odid != 0 then c.odid else c.did end) in {ids}"
            ),
            [day_start],
            |row| row.get(0),
        )?;
        Ok(millis / 1000)
    }

    fn remaining_budget_secs(&mut self, active: &ActiveTimeBudget) -> Result<i64> {
        let deck_ids = self.storage.deck_id_with_children(&active.root)?;
        Ok(active.budget.budget_secs() - self.secs_studied_today(&deck_ids)?)
    }

    fn time_budget_continued_days(&self) -> HashMap<String, u32> {
        self.get_config_optional(TIME_BUDGET_CONTINUED_KEY)
            .unwrap_or_default()
    }

    /// Whether the budget of `root` was continued past its goal today.
    fn time_budget_continued(&mut self, root: DeckId) -> Result<bool> {
        let today = self.timing_today()?.days_elapsed;
        Ok(self.time_budget_continued_days().get(&root.0.to_string()) == Some(&today))
    }

    fn time_budget_session(&mut self, active: &ActiveTimeBudget) -> Result<SessionState> {
        if active.budget.endless {
            // as if always continued: any recall will do
            return Ok(SessionState {
                remaining_secs: 0,
                continued: true,
            });
        }
        Ok(SessionState {
            remaining_secs: self.remaining_budget_secs(active)?,
            continued: self.time_budget_continued(active.root.id)?,
        })
    }

    /// Keeps studying the current deck's budget for the rest of the day:
    /// reviews are shown whatever their recall, lowest first; new cards stay
    /// within their limits.
    pub(crate) fn continue_time_budget(&mut self) -> Result<()> {
        let deck_id = self.get_current_deck_id();
        let Some(active) = self.configured_time_budget(deck_id)? else {
            return Ok(());
        };
        let today = self.timing_today()?.days_elapsed;
        let mut days = self.time_budget_continued_days();
        // only today's entries matter
        days.retain(|_, day| *day == today);
        days.insert(active.root.id.0.to_string(), today);
        self.transact_no_undo(|col| col.set_config(TIME_BUDGET_CONTINUED_KEY, &days).map(|_| ()))?;
        self.clear_study_queues();
        Ok(())
    }

    /// What the congrats screen shows for a deck studied with a budget.
    pub(crate) fn time_budget_congrats(
        &mut self,
        deck_id: DeckId,
    ) -> Result<Option<anki_proto::scheduler::TimeBudgetCongrats>> {
        let Some(active) = self.active_time_budget(deck_id)? else {
            return Ok(None);
        };
        if active.budget.endless {
            // there is no goal to reach, only a deck without reviews
            return Ok(None);
        }
        let session = self.time_budget_session(&active)?;
        let skipped = session.skipped(&active.budget);
        // only shown before continuing, and it scores every card
        let (lowest_recall, retention_over_time) = if session.continued {
            (None, None)
        } else {
            (
                // on a skipped day, the cards below it were not reviewed
                if skipped {
                    None
                } else {
                    self.time_budget_lowest_recall(&active, deck_id)?
                },
                // a year, as the stats screen shows by default
                Some(self.current_deck_retention_over_time(365)?),
            )
        };
        Ok(Some(anki_proto::scheduler::TimeBudgetCongrats {
            // a skipped day had no time to use up: nothing is left to study
            time_used_up: session.remaining_secs <= 0 && !skipped,
            continued: session.continued,
            lowest_recall,
            retention_over_time,
        }))
    }

    /// The lowest predicted recall of the review cards the budget could
    /// still show: the weakest card continuing would show. Every card below
    /// it was studied (or answered as often as allowed today). Uses FSRS if
    /// RWKV-Instant cannot predict.
    fn time_budget_lowest_recall(
        &mut self,
        active: &ActiveTimeBudget,
        study_deck: DeckId,
    ) -> Result<Option<f32>> {
        let (cards, _) = self.time_budget_review_cards(active, study_deck)?;
        if cards.is_empty() {
            return Ok(None);
        }
        let recall = match self.predict_recall(&cards) {
            Ok(recall) => recall,
            Err(_) => self.fsrs_recall(&cards)?,
        };
        Ok(recall.into_iter().min_by(f32::total_cmp))
    }

    /// Whether RWKV predicts the cards of any deck studied today. The model is
    /// then loaded in the background, to keep the first card of a session from
    /// waiting on it.
    pub(crate) fn instant_history_wanted(&mut self) -> Result<bool> {
        if self.endless_mode() || self.state.rwkv_always_on {
            return Ok(true);
        }
        let config = self.time_budget_config();
        let weekday = self.time_budget_weekday()?;
        Ok(!self.active_time_budgets(&config, weekday)?.is_empty())
    }

    /// Time left for each deck with a budget. With `check_done`, also
    /// whether anything is left to study, which needs the RWKV model, so only
    /// call that in the background. [Backend::refresh_instant_history] is
    /// called first, to not hold the collection during a replay.
    ///
    /// [Backend::refresh_instant_history]: crate::backend::Backend::refresh_instant_history
    pub(crate) fn time_budget_status(
        &mut self,
        check_done: bool,
    ) -> Result<TimeBudgetStatusResponse> {
        if self.endless_mode() {
            return self.endless_status(check_done);
        }
        let config = self.time_budget_config();
        let weekday = self.time_budget_weekday()?;
        let budgets = self.active_time_budgets(&config, weekday)?;
        if check_done && self.instant_history_wanted()? {
            // loaded even if no card needs it yet, as while only new cards
            // are left
            self.instant_history()?;
        }
        let mut decks = vec![];
        for active in budgets {
            let deck_id = active.root.id;
            let session = self.time_budget_session(&active)?;
            let threshold = session.threshold(&active.budget);
            let new_allowed = session.new_allowed();
            let done = check_done
                && (session.skipped(&active.budget)
                    || !self
                        .time_budget_candidates(&active, deck_id)?
                        .iter()
                        .any(|candidate| candidate.eligible(threshold, new_allowed)));
            decks.push(time_budget_status_response::Deck {
                deck_id: deck_id.0,
                budget_secs: active.budget.budget_secs() as u32,
                remaining_secs: session
                    .remaining_secs
                    .clamp(i32::MIN as i64, i32::MAX as i64) as i32,
                done,
                continued: session.continued,
                ..Default::default()
            });
        }
        decks.sort_by_key(|deck| deck.deck_id);
        Ok(TimeBudgetStatusResponse { decks })
    }

    /// Every normal deck, and with `check_recall`, the lowest predicted recall
    /// of the reviews in it and its subdecks that are not at their cap.
    fn endless_status(&mut self, check_recall: bool) -> Result<TimeBudgetStatusResponse> {
        let mut normal_decks = self.storage.get_all_decks()?;
        normal_decks.retain(|deck| !deck.is_filtered());
        let mut lowest: HashMap<DeckId, f32> = HashMap::new();
        if check_recall {
            let ids_by_name: HashMap<String, DeckId> = normal_decks
                .iter()
                .map(|deck| (deck.name.as_native_str().to_string(), deck.id))
                .collect();
            let names_by_id: HashMap<DeckId, &str> = normal_decks
                .iter()
                .map(|deck| (deck.id, deck.name.as_native_str()))
                .collect();
            let deck_ids: Vec<DeckId> = normal_decks.iter().map(|deck| deck.id).collect();
            let mut cards = self.cards_in_queues(&deck_ids, &REVIEW_QUEUES)?;
            // the order makes no difference to the lowest
            let budget = DeckTimeBudget::endless(self.endless_caps(), CardOrder::default());
            self.drop_cards_at_cap(&mut cards, &budget)?;
            let recalls = if cards.is_empty() {
                vec![]
            } else {
                self.predict_recall(&cards)?
            };
            let mut lowest_own: HashMap<DeckId, f32> = HashMap::new();
            for (card, recall) in cards.iter().zip(recalls) {
                let entry = lowest_own.entry(card.deck_id).or_insert(recall);
                *entry = entry.min(recall);
            }
            // each deck counts towards its parents as well
            for (deck_id, recall) in lowest_own {
                let mut name = names_by_id.get(&deck_id).copied();
                while let Some(current) = name {
                    if let Some(id) = ids_by_name.get(current) {
                        let entry = lowest.entry(*id).or_insert(recall);
                        *entry = entry.min(recall);
                    }
                    name = immediate_parent_name(current);
                }
            }
        }
        let mut decks: Vec<_> = normal_decks
            .iter()
            .map(|deck| time_budget_status_response::Deck {
                deck_id: deck.id.0,
                endless: true,
                lowest_recall: lowest.get(&deck.id).copied(),
                ..Default::default()
            })
            .collect();
        decks.sort_by_key(|deck| deck.deck_id);
        Ok(TimeBudgetStatusResponse { decks })
    }

    /// The study queue of a deck covered by a time budget. Cards are scored
    /// in batches: see [TimeBudgetBatch].
    pub(crate) fn get_time_budget_queued_cards(
        &mut self,
        active: &ActiveTimeBudget,
        study_deck: DeckId,
        fetch_limit: usize,
        intraday_learning_only: bool,
    ) -> Result<QueuedCards> {
        // Anki's own queues are not used while a budget applies; answering
        // without them is supported.
        self.state.card_queues = None;
        let session = self.time_budget_session(active)?;
        let threshold = session.threshold(&active.budget);
        let new_allowed = session.new_allowed();
        let day = self.timing_today()?.days_elapsed;

        let mut refilled = false;
        if !self
            .state
            .time_budget_batch
            .as_ref()
            .is_some_and(|batch| batch.serves(study_deck, &active.budget, day))
        {
            self.refill_time_budget_batch(active, study_deck, &session, day)?;
            refilled = true;
        }
        // A batch scored before the time ran out may hold cards that are no
        // longer eligible.
        let mut usable = self.usable_batch_cards(threshold, new_allowed);
        if usable.is_empty() && !refilled {
            self.refill_time_budget_batch(active, study_deck, &session, day)?;
            usable = self.usable_batch_cards(threshold, new_allowed);
        }
        let batch = self.state.time_budget_batch.as_ref().expect("filled above");
        let (mut new_count, mut learning_count, mut review_count) = if usable.is_empty() {
            (0, 0, 0)
        } else {
            (batch.new_count, batch.learning_count, batch.review_count)
        };
        let lowest_recall = batch.lowest_recalls.first().map(|(_, recall)| *recall);
        // cards whose answers were undone are shown again first, as in Anki's
        // own queues. Inserting in reverse keeps the most recently undone
        // card at the front.
        for undone in self
            .time_budget_undone_candidates(study_deck)?
            .into_iter()
            .rev()
        {
            if let Some(index) = usable
                .iter()
                .position(|card| card.card_id == undone.card_id)
            {
                usable.remove(index);
            } else if undone.group == CardGroup::New {
                new_count += 1;
            } else if undone.learning {
                learning_count += 1;
            } else {
                review_count += 1;
            }
            usable.insert(0, undone);
        }

        let cards = if intraday_learning_only {
            vec![]
        } else {
            usable
                .iter()
                .take(fetch_limit)
                .map(|candidate| self.time_budget_queued_card(candidate))
                .collect::<Result<_>>()?
        };
        Ok(QueuedCards {
            cards,
            new_count,
            learning_count,
            review_count,
            lowest_recall,
        })
    }

    fn usable_batch_cards(&self, threshold: f32, new_allowed: bool) -> Vec<Candidate> {
        self.state
            .time_budget_batch
            .as_ref()
            .map(|batch| {
                batch
                    .cards
                    .iter()
                    .filter(|card| card.eligible(threshold, new_allowed))
                    .copied()
                    .collect()
            })
            .unwrap_or_default()
    }

    /// Scores every card and keeps the best [BATCH_SIZE].
    fn refill_time_budget_batch(
        &mut self,
        active: &ActiveTimeBudget,
        study_deck: DeckId,
        session: &SessionState,
        day: u32,
    ) -> Result<()> {
        let candidates = if session.skipped(&active.budget) {
            // nothing would be shown, so don't score the cards
            vec![]
        } else {
            self.time_budget_candidates(active, study_deck)?
        };
        let last_answered = self.card_answered_last_today()?;
        let selected = select_candidates(
            candidates,
            session.threshold(&active.budget),
            session.new_allowed(),
            active.budget.order,
            last_answered,
        );
        let new_count = selected
            .iter()
            .filter(|c| c.group == CardGroup::New)
            .count();
        let learning_count = selected.iter().filter(|c| c.learning).count();
        let mut lowest_recalls: Vec<_> = selected
            .iter()
            .filter(|card| card.group != CardGroup::New)
            .map(|card| (card.card_id, card.retrievability))
            .collect();
        lowest_recalls.sort_by(|a, b| a.1.total_cmp(&b.1));
        // one more than can be answered before the next batch
        lowest_recalls.truncate(BATCH_SIZE + 1);
        self.state.time_budget_batch = Some(TimeBudgetBatch {
            study_deck,
            budget: active.budget.clone(),
            day,
            review_count: selected.len() - learning_count - new_count,
            new_count,
            learning_count,
            cards: selected.into_iter().take(BATCH_SIZE).collect(),
            lowest_recalls,
        });
        Ok(())
    }

    /// After an undo: the undone card is shown again first.
    ///
    /// The batch is kept, so going back does not pause the reviewer while
    /// every card is scored again; the undone answer changes the other
    /// cards' predictions very little, just as an answer does, and the next
    /// refill scores them again. The model itself takes the answer back
    /// exactly, without a replay (see [Collection::instant_history]). An
    /// undo of anything but an answer may have changed the cards
    /// themselves, so the batch is dropped then (as it already is for the
    /// equivalent forward operations).
    pub(crate) fn time_budget_after_undo(&mut self, undone_answer: Option<CardId>) {
        let Some(card_id) = undone_answer else {
            self.state.time_budget_batch = None;
            self.state.time_budget_undone_cards.clear();
            return;
        };
        let undone = &mut self.state.time_budget_undone_cards;
        undone.retain(|id| *id != card_id);
        undone.insert(0, card_id);
        undone.truncate(BATCH_SIZE);
    }

    /// The cards whose answers were undone, in the order they are shown
    /// again: only those still in the study deck's tree and able to be
    /// studied.
    fn time_budget_undone_candidates(&mut self, study_deck: DeckId) -> Result<Vec<Candidate>> {
        if self.state.time_budget_undone_cards.is_empty() {
            return Ok(vec![]);
        }
        let study_deck = self
            .storage
            .get_deck(study_deck)?
            .or_not_found(study_deck)?;
        let deck_ids = self.storage.deck_id_with_children(&study_deck)?;
        let answers_today = self.answers_today_by_card()?;
        let mut out = vec![];
        for card_id in self.state.time_budget_undone_cards.clone() {
            let Some(card) = self.storage.get_card(card_id)? else {
                continue;
            };
            if !deck_ids.contains(&card.deck_id) {
                continue;
            }
            let group = match card.queue {
                CardQueue::New => CardGroup::New,
                CardQueue::Learn | CardQueue::Review | CardQueue::DayLearn => {
                    CardGroup::of_review(answers_today.get(&card_id))
                }
                _ => continue,
            };
            out.push(Candidate {
                card_id,
                retrievability: 0.0,
                learning: matches!(card.queue, CardQueue::Learn | CardQueue::DayLearn),
                group,
            });
        }
        Ok(out)
    }

    pub(crate) fn remove_from_time_budget_batch(&mut self, card_id: CardId) {
        self.state
            .time_budget_undone_cards
            .retain(|id| *id != card_id);
        if let Some(batch) = self.state.time_budget_batch.as_mut() {
            batch.lowest_recalls.retain(|(id, _)| *id != card_id);
            if let Some(index) = batch.cards.iter().position(|card| card.card_id == card_id) {
                let card = batch.cards.remove(index);
                if card.group == CardGroup::New {
                    batch.new_count = batch.new_count.saturating_sub(1);
                } else if card.learning {
                    batch.learning_count = batch.learning_count.saturating_sub(1);
                } else {
                    batch.review_count = batch.review_count.saturating_sub(1);
                }
            }
        }
    }

    /// Scores the next batch ahead of time once [REFILL_AT] cards of the
    /// current one are left, or if there is none yet. Called in the
    /// background after each answer, so the reviewer rarely waits on
    /// scoring. Returns true if a batch was scored.
    pub(crate) fn prefetch_time_budget_cards(&mut self) -> Result<bool> {
        let study_deck = self.get_current_deck_id();
        let Some(active) = self.active_time_budget(study_deck)? else {
            return self.prefetch_pulled_cards();
        };
        // A full replay (after a Forget, say) happens here, off the
        // reviewer's thread; the batch scored with the stale model is
        // replaced.
        let rebuilt = self.rebuild_stale_instant_history()?;
        let day = self.timing_today()?.days_elapsed;
        let needed = rebuilt
            || match self.state.time_budget_batch.as_ref() {
                Some(batch) if batch.serves(study_deck, &active.budget, day) => {
                    batch.cards.len() <= REFILL_AT
                }
                _ => true,
            };
        if needed {
            let session = self.time_budget_session(&active)?;
            self.refill_time_budget_batch(&active, study_deck, &session, day)?;
        }
        Ok(needed)
    }

    /// As [Self::prefetch_time_budget_cards], for a deck whose due cards are
    /// picked by predicted recall without a budget.
    fn prefetch_pulled_cards(&mut self) -> Result<bool> {
        let deck_id = self.get_current_deck_id();
        if self.recall_pull(deck_id)?.is_none() {
            return Ok(false);
        }
        let rebuilt = self.rebuild_stale_instant_history()?;
        let needed =
            self.state.card_queues.as_ref().is_some_and(|queues| {
                queues.wants_refresh(if rebuilt { 0 } else { REFRESH_AFTER })
            });
        if needed {
            self.refresh_pulled_queue()?;
        }
        Ok(needed)
    }

    fn time_budget_queued_card(&mut self, candidate: &Candidate) -> Result<QueuedCard> {
        let card = self
            .storage
            .get_card(candidate.card_id)?
            .or_not_found(candidate.card_id)?;
        let states = self.get_scheduling_states(card.id)?;
        Ok(QueuedCard {
            context: super::queue::new_scheduling_context(self, &card)?,
            kind: if candidate.group == CardGroup::New {
                QueueEntryKind::New
            } else if candidate.learning {
                QueueEntryKind::Learning
            } else {
                QueueEntryKind::Review
            },
            states,
            card,
        })
    }

    /// Learning, review and relearning cards of the study deck and its
    /// subdecks, with their predicted recall, and the new cards the deck may
    /// introduce today. Cards at today's review cap are left out.
    fn time_budget_candidates(
        &mut self,
        active: &ActiveTimeBudget,
        study_deck: DeckId,
    ) -> Result<Vec<Candidate>> {
        let (cards, answers_today) = self.time_budget_review_cards(active, study_deck)?;
        let study_deck = self
            .storage
            .get_deck(study_deck)?
            .or_not_found(study_deck)?;
        let deck_ids = self.storage.deck_id_with_children(&study_deck)?;
        let mut ids = String::new();
        ids_to_string(&mut ids, &deck_ids);
        let new_cards = self.time_budget_new_cards(&study_deck, &ids)?;
        if cards.is_empty() {
            return Ok(new_cards);
        }
        let retrievabilities = self.predict_recall(&cards)?;
        Ok(cards
            .iter()
            .zip(retrievabilities)
            .map(|(card, retrievability)| Candidate {
                card_id: card.id,
                retrievability,
                learning: matches!(card.queue, CardQueue::Learn | CardQueue::DayLearn),
                group: CardGroup::of_review(answers_today.get(&card.id)),
            })
            .chain(new_cards)
            .collect())
    }

    /// The cards a session picks from by predicted recall: learning, review
    /// and relearning cards of the study deck and its subdecks, leaving out
    /// those at today's review cap, with the number of times each card was
    /// answered today.
    fn time_budget_review_cards(
        &mut self,
        active: &ActiveTimeBudget,
        study_deck: DeckId,
    ) -> Result<(Vec<Card>, HashMap<CardId, AnswersToday>)> {
        let study_deck = self
            .storage
            .get_deck(study_deck)?
            .or_not_found(study_deck)?;
        let deck_ids = self.storage.deck_id_with_children(&study_deck)?;
        let mut cards = self.cards_in_queues(&deck_ids, &REVIEW_QUEUES)?;
        let answers_today = self.drop_cards_at_cap(&mut cards, &active.budget)?;
        Ok((cards, answers_today))
    }

    /// Removes the cards that were answered or passed as often as the budget
    /// allows today, and returns how often each card was answered today.
    fn drop_cards_at_cap(
        &mut self,
        cards: &mut Vec<Card>,
        budget: &DeckTimeBudget,
    ) -> Result<HashMap<CardId, AnswersToday>> {
        let answers_today = self.answers_today_by_card()?;
        let later_days = budget.max_total_reviews_per_card;
        let first_day = budget.max_reviews_first_day.unwrap_or(later_days);
        let introduced_today = if first_day == later_days {
            HashSet::new()
        } else {
            self.cards_introduced_today()?
        };
        cards.retain(|card| {
            let max_reviews = if introduced_today.contains(&card.id) {
                first_day
            } else {
                later_days
            };
            let answers = answers_today.get(&card.id).copied().unwrap_or_default();
            (max_reviews == 0 || answers.total < max_reviews)
                && (budget.max_passes_per_card == 0 || answers.passes < budget.max_passes_per_card)
        });
        Ok(answers_today)
    }

    /// The cards answered today that were never answered before today.
    fn cards_introduced_today(&mut self) -> Result<HashSet<CardId>> {
        let day_start = self.day_start_millis()?;
        self.storage
            .db
            .prepare(&format!(
                "select distinct today.cid from revlog today where today.id >= ?1
                 and not exists (
                   select 1 from revlog r
                   where r.cid = today.cid and r.id < ?1 and {STUDIED_CONDITION}
                 )"
            ))?
            .query_map([day_start], |row| row.get(0))?
            .collect::<std::result::Result<_, _>>()
            .map_err(Into::into)
    }

    fn cards_in_queues(&mut self, deck_ids: &[DeckId], queues: &[CardQueue]) -> Result<Vec<Card>> {
        let queues = queues
            .iter()
            .map(|queue| (*queue as i8).to_string())
            .collect::<Vec<_>>()
            .join(", ");
        let mut ids = String::new();
        ids_to_string(&mut ids, deck_ids);
        let card_ids: Vec<CardId> = self
            .storage
            .db
            .prepare(&format!(
                "select id from cards where did in {ids} and queue in ({queues})"
            ))?
            .query_map([], |row| row.get(0))?
            .collect::<std::result::Result<_, _>>()?;
        if card_ids.is_empty() {
            return Ok(vec![]);
        }
        self.all_cards_for_ids(&card_ids, false)
    }

    /// The FSRS probability of recall of each card if shown now. A card FSRS
    /// has no memory state for is taken to be at 90% when its interval ends.
    fn fsrs_recall(&mut self, cards: &[Card]) -> Result<Vec<f32>> {
        let timing = self.timing_today()?;
        Ok(cards
            .iter()
            .map(|card| {
                let state = card.memory_state.unwrap_or(FsrsMemoryState {
                    stability: card.interval.max(1) as f32,
                    difficulty: 5.0,
                });
                let seconds = card.seconds_since_last_review(&timing).unwrap_or(0);
                fsrs::current_retrievability(
                    state.into(),
                    seconds as f32 / 86_400.0,
                    card.decay.unwrap_or(FSRS5_DEFAULT_DECAY),
                )
            })
            .collect())
    }

    /// The RWKV-Instant probability of recall of each card if shown now, in
    /// the order the cards were given in.
    pub(crate) fn predict_recall(&mut self, cards: &[Card]) -> Result<Vec<f32>> {
        let presets: HashMap<DeckId, i64> = self
            .storage
            .get_all_decks()?
            .into_iter()
            .filter_map(|deck| deck.config_id().map(|config| (deck.id, config.0)))
            .collect();
        let timing = self.timing_today()?;
        let queries: Vec<_> = cards
            .iter()
            .map(|card| QueryCard {
                card,
                preset_id: presets.get(&card.original_or_current_deck_id()).copied(),
            })
            .collect();
        self.instant_history()?.predict(&queries, &timing)
    }

    /// New cards of the study deck's tree in due (position) order: as
    /// many as the daily new card limits of the study deck and of each
    /// subdeck allow (the review limit does not apply).
    fn time_budget_new_cards(
        &mut self,
        study_deck: &Deck,
        deck_ids_sql: &str,
    ) -> Result<Vec<Candidate>> {
        let cards: Vec<(CardId, DeckId)> = self
            .storage
            .db
            .prepare(&format!(
                "select id, did from cards where did in {deck_ids_sql} and queue = {}
                 order by due, ord, id",
                CardQueue::New as i8
            ))?
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?
            .collect::<std::result::Result<_, _>>()?;
        let limits = self.time_budget_new_limits(study_deck)?;
        Ok(within_new_limits(cards, limits)
            .into_iter()
            .map(|card_id| Candidate {
                card_id,
                retrievability: 0.0,
                learning: false,
                group: CardGroup::New,
            })
            .collect())
    }

    /// The remaining new card limit of the study deck and each of its
    /// subdecks today, with the decks each limit applies to: the deck itself
    /// and its ancestors up to the study deck.
    fn time_budget_new_limits(&mut self, study_deck: &Deck) -> Result<NewLimits> {
        let today = self.timing_today()?.days_elapsed;
        let mut remaining = HashMap::new();
        let mut chains = HashMap::new();
        let tree = self.storage.child_decks(study_deck)?;
        for deck in std::iter::once(study_deck.clone()).chain(tree) {
            let config = match deck.config_id() {
                Some(id) => self.get_deck_config(id, true)?,
                None => None,
            };
            remaining.insert(
                deck.id,
                RemainingLimits::new(&deck, config.as_ref(), today, true).new,
            );
            let mut chain = vec![deck.id];
            if deck.id != study_deck.id {
                for parent in self.storage.parent_decks(&deck)? {
                    chain.push(parent.id);
                    if parent.id == study_deck.id {
                        break;
                    }
                }
            }
            chains.insert(deck.id, chain);
        }
        Ok(NewLimits { remaining, chains })
    }

    pub(crate) fn answers_today_by_card(&mut self) -> Result<HashMap<CardId, AnswersToday>> {
        let day_start = self.day_start_millis()?;
        // with max(), sqlite takes the bare `r.ease` from the latest answer
        self.storage
            .db
            .prepare(&format!(
                "select r.cid, count(), sum(r.ease > 1), r.ease = 1, max(r.id) from revlog r
                 where r.id >= ? and {STUDIED_CONDITION} group by r.cid"
            ))?
            .query_map([day_start], |row| {
                let answers = AnswersToday {
                    total: row.get(1)?,
                    passes: row.get(2)?,
                    failed_last: row.get(3)?,
                };
                Ok((row.get(0)?, answers))
            })?
            .collect::<std::result::Result<_, _>>()
            .map_err(Into::into)
    }

    pub(crate) fn card_answered_last_today(&mut self) -> Result<Option<CardId>> {
        let day_start = self.day_start_millis()?;
        self.storage
            .db
            .query_row(
                &format!(
                    "select r.cid from revlog r where r.id >= ? and {STUDIED_CONDITION}
                     order by r.id desc limit 1"
                ),
                [day_start],
                |row| row.get(0),
            )
            .map(Some)
            .or_else(|err| match err {
                rusqlite::Error::QueryReturnedNoRows => Ok(None),
                err => Err(err.into()),
            })
    }
}

#[cfg(test)]
mod test {
    use super::*;
    use crate::revlog::RevlogEntry;
    use crate::revlog::RevlogReviewKind;
    use crate::tests::CardAdder;
    use crate::tests::DeckAdder;

    const DAY_MILLIS: i64 = 86_400_000;

    /// A review card in `deck` with answers (days ago, button, kind).
    fn review_card(
        col: &mut Collection,
        deck: DeckId,
        answers: &[(i64, u8, RevlogReviewKind)],
    ) -> CardId {
        let card = CardAdder::new()
            .deck(deck)
            .due_dates(["5"])
            .add(col)
            .remove(0);
        // Revlog ids must not collide: on a collision the id is moved to the
        // current time, which would count as study time today.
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

    fn set_budget(col: &mut Collection, deck: DeckId, budget: DeckTimeBudget) {
        let config = TimeBudgetConfig {
            decks: [(
                deck.0.to_string(),
                DeckBudgetEntry {
                    enabled: budget.enabled,
                    minutes: budget.minutes,
                    overrides: None,
                },
            )]
            .into(),
            max_passes_per_card: budget.max_passes_per_card,
            max_total_reviews_per_card: budget.max_total_reviews_per_card,
            min_dr: budget.min_dr,
            max_dr: budget.max_dr,
            ideal_min: budget.ideal_min,
            ideal_max: budget.ideal_max,
            order: match budget.order {
                CardOrder::Groups(groups) => groups.to_vec(),
                CardOrder::NewThenRecall => DEFAULT_ORDER.to_vec(),
            },
            new_then_by_recall: budget.order == CardOrder::NewThenRecall,
            ..Default::default()
        };
        col.set_config(TIME_BUDGET_CONFIG_KEY, &config).unwrap();
    }

    fn queued_ids(col: &mut Collection) -> Vec<CardId> {
        col.get_queued_cards(100, false)
            .unwrap()
            .cards
            .into_iter()
            .map(|queued| queued.card.id)
            .collect()
    }

    fn set_endless(col: &mut Collection, on: bool) {
        col.set_config(ENDLESS_MODE_KEY, &on).unwrap();
    }

    fn rwkv_recall(col: &mut Collection, id: CardId) -> f32 {
        let card = col.storage.get_card(id).unwrap().unwrap();
        col.predict_recall(&[card]).unwrap()[0]
    }

    #[test]
    fn endless_mode_never_runs_out() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Deck").add(&mut col);
        // more than fit in a batch, none of them due
        let ids: Vec<_> = (0..12)
            .map(|i| {
                review_card(
                    &mut col,
                    deck.id,
                    &[(60, 3, Learning), (2 * i + 1, 3, Review)],
                )
            })
            .collect();
        let new_card = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        col.set_current_deck(deck.id)?;
        assert_eq!(queued_ids(&mut col), vec![new_card]);

        set_endless(&mut col, true);
        let queued = queued_ids(&mut col);
        assert_eq!(queued.len(), BATCH_SIZE);
        assert_eq!(queued[0], new_card);
        let recalls: Vec<_> = queued[1..]
            .iter()
            .map(|id| rwkv_recall(&mut col, *id))
            .collect();
        assert!(recalls.windows(2).all(|pair| pair[0] <= pair[1]));
        let lowest = ids
            .iter()
            .map(|id| rwkv_recall(&mut col, *id))
            .fold(1.0, f32::min);
        assert!((recalls[0] - lowest).abs() < 0.001);

        // the new card, then every review once, then whatever is lowest
        let mut shown = vec![];
        for _ in 0..ids.len() * 5 {
            let next = queued_ids(&mut col)[0];
            assert_ne!(Some(&next), shown.last());
            shown.push(next);
            std::thread::sleep(std::time::Duration::from_millis(2));
            col.answer_good();
            col.prefetch_time_budget_cards()?;
        }
        assert_eq!(shown[0], new_card);
        let first_reviews: HashSet<_> = shown[1..=ids.len()].iter().copied().collect();
        assert_eq!(first_reviews, ids.iter().copied().collect());

        // the usual queue is back once it is off
        set_endless(&mut col, false);
        assert!(col.active_time_budget(deck.id)?.is_none());
        assert!(!col.congrats_info()?.endless);
        Ok(())
    }

    #[test]
    fn endless_mode_follows_the_card_order_and_new_card_limit() -> Result<()> {
        use CardGroup::*;
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let mut deck = DeckAdder::new("Deck").add(&mut col);
        deck.normal_mut()?.new_limit = Some(2);
        col.add_or_update_deck(&mut deck)?;
        let unseen = review_card(&mut col, deck.id, &[(60, 3, Learning), (1, 4, Review)]);
        // failed today, so its recall is the lowest
        let failed = review_card(&mut col, deck.id, &[(60, 1, Learning), (0, 1, Review)]);
        let new: Vec<_> = (0..3)
            .map(|_| CardAdder::new().deck(deck.id).add(&mut col)[0].id)
            .collect();
        col.set_current_deck(deck.id)?;
        set_endless(&mut col, true);
        let lowest = rwkv_recall(&mut col, failed);
        assert!(lowest < rwkv_recall(&mut col, unseen));

        // the third new card is over the limit
        for (order, shown) in [
            (
                vec![FirstReview, New, ReReview],
                vec![unseen, new[0], new[1], failed],
            ),
            (
                vec![New, FirstReview, ReReview],
                vec![new[0], new[1], unseen, failed],
            ),
        ] {
            let config = TimeBudgetConfig {
                order,
                ..Default::default()
            };
            col.set_config(TIME_BUDGET_CONFIG_KEY, &config)?;
            assert_eq!(queued_ids(&mut col), shown);
            // reported though it is shown last
            let queued = col.get_queued_cards(1, false)?;
            assert!((queued.lowest_recall.unwrap() - lowest).abs() < 0.001);
        }

        // a deck with a budget may have an order of its own
        let mut config = TimeBudgetConfig::default();
        let entry = DeckBudgetEntry {
            overrides: Some(DeckOverrides {
                order: Some(vec![ReReview, New, FirstReview]),
                ..Default::default()
            }),
            ..Default::default()
        };
        config.decks.insert(deck.id.0.to_string(), entry);
        col.set_config(TIME_BUDGET_CONFIG_KEY, &config)?;
        // the card answered last is not repeated straight away
        assert_eq!(queued_ids(&mut col), vec![new[0], failed, new[1], unseen]);

        // introducing a card uses up the limit
        col.answer_good();
        assert!(!queued_ids(&mut col).contains(&new[2]));
        Ok(())
    }

    #[test]
    fn endless_caps_limit_the_answers_per_card_and_day() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Deck").add(&mut col);
        let old = review_card(&mut col, deck.id, &[(60, 3, Learning), (0, 3, Review)]);
        // introduced today
        let fresh = review_card(&mut col, deck.id, &[(0, 1, Learning), (0, 3, Learning)]);
        col.set_current_deck(deck.id)?;
        set_endless(&mut col, true);

        // (cap on the first day, cap on later days, the cards still shown)
        for (first_day, later_days, shown) in [
            (NO_ENDLESS_CAP, NO_ENDLESS_CAP, vec![old, fresh]),
            (2, NO_ENDLESS_CAP, vec![old]),
            (3, 1, vec![fresh]),
            (NO_ENDLESS_CAP, 1, vec![fresh]),
            // stored for no limit by older versions
            (0, 0, vec![old, fresh]),
            (3, 2, vec![old, fresh]),
            (2, 1, vec![]),
            (1, 1, vec![]),
        ] {
            let caps = EndlessCaps {
                first_day,
                later_days,
            };
            col.set_config(ENDLESS_CAPS_KEY, &caps)?;
            let mut ids = queued_ids(&mut col);
            ids.sort();
            assert_eq!(ids, shown, "{caps:?}");
            assert_eq!(col.congrats_info()?.endless_caps_reached, shown.is_empty());
            let status = col.time_budget_status(true)?.decks;
            let status = status.iter().find(|d| d.deck_id == deck.id.0).unwrap();
            assert_eq!(status.lowest_recall.is_some(), !shown.is_empty());
        }

        // answering runs the reviews out, and undoing brings the card back
        let caps = EndlessCaps {
            first_day: 2,
            later_days: 2,
        };
        col.set_config(ENDLESS_CAPS_KEY, &caps)?;
        assert_eq!(queued_ids(&mut col), vec![old]);
        col.answer_good();
        assert!(queued_ids(&mut col).is_empty());
        col.undo()?;
        assert_eq!(queued_ids(&mut col), vec![old]);
        Ok(())
    }

    #[test]
    fn endless_mode_overrides_a_used_up_budget() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        let id = review_card(&mut col, deck.id, &[(20, 3, Learning), (10, 3, Review)]);
        let budget = DeckTimeBudget {
            minutes: 0,
            ..Default::default()
        };
        set_budget(&mut col, deck.id, budget);
        col.set_current_deck(deck.id)?;
        assert!(queued_ids(&mut col).is_empty());

        set_endless(&mut col, true);
        assert_eq!(queued_ids(&mut col), vec![id]);
        let rwkv = rwkv_recall(&mut col, id);
        assert!((col.card_retrievability(id)?.unwrap() - rwkv).abs() < 0.001);
        let congrats = col.congrats_info()?;
        assert!(congrats.endless && congrats.time_budget.is_none());

        set_endless(&mut col, false);
        assert!(queued_ids(&mut col).is_empty());
        assert!(!col.congrats_info()?.endless);
        assert!(!col.time_budget_status(false)?.decks[0].endless);
        Ok(())
    }

    #[test]
    fn endless_status_has_the_lowest_recall_of_each_deck_and_its_subdecks() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let parent = DeckAdder::new("Parent").add(&mut col);
        let child = DeckAdder::new("Parent::Child").add(&mut col);
        let empty = DeckAdder::new("Empty").add(&mut col);
        let filtered = DeckAdder::new("Filtered").filtered(true).add(&mut col);
        let strong = review_card(&mut col, parent.id, &[(60, 3, Learning), (1, 4, Review)]);
        let weak = review_card(&mut col, child.id, &[(60, 1, Learning), (30, 1, Review)]);
        CardAdder::new().deck(empty.id).add(&mut col);
        set_endless(&mut col, true);
        let weak = rwkv_recall(&mut col, weak);
        assert!(weak < rwkv_recall(&mut col, strong));

        let decks = col.time_budget_status(true)?.decks;
        let lowest = |id: DeckId| {
            let deck = decks.iter().find(|deck| deck.deck_id == id.0).unwrap();
            assert!(deck.endless);
            deck.lowest_recall
        };
        assert!((lowest(child.id).unwrap() - weak).abs() < 0.001);
        assert_eq!(lowest(parent.id), lowest(child.id));
        assert_eq!(lowest(empty.id), None);
        assert!(decks.iter().all(|deck| deck.deck_id != filtered.id.0));

        // not scored unless asked to
        let decks = col.time_budget_status(false)?.decks;
        assert!(decks.iter().all(|deck| deck.lowest_recall.is_none()));
        Ok(())
    }

    #[test]
    fn budget_queue_orders_by_rwkv_recall() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let parent = DeckAdder::new("Parent").add(&mut col);
        let child = DeckAdder::new("Parent::Child").add(&mut col);
        let weak = review_card(
            &mut col,
            child.id,
            &[
                (40, 1, Learning),
                (40, 1, Learning),
                (40, 3, Learning),
                (30, 1, Review),
                (20, 1, Review),
                (6, 1, Review),
            ],
        );
        let strong = review_card(
            &mut col,
            child.id,
            &[
                (90, 3, Learning),
                (80, 3, Review),
                (60, 4, Review),
                (30, 3, Review),
                (1, 4, Review),
            ],
        );
        let history = col.instant_history()?;
        assert!(format!("{history:?}").contains("cards: 2"));

        // without a budget, the normal queue applies (nothing due)
        col.set_current_deck(child.id)?;
        assert!(queued_ids(&mut col).is_empty());

        set_budget(
            &mut col,
            parent.id,
            DeckTimeBudget {
                max_dr: 100,
                ..Default::default()
            },
        );
        let queue = col.get_queued_cards(100, false)?;
        let ids: Vec<_> = queue.cards.iter().map(|queued| queued.card.id).collect();
        assert_eq!(ids, vec![weak, strong]);
        assert_eq!(queue.review_count, 2);
        // the remaining time is shown for the configured deck
        let status = col.time_budget_status(true)?;
        assert_eq!(status.decks.len(), 1);
        assert_eq!(status.decks[0].deck_id, parent.id.0);
        assert_eq!(status.decks[0].remaining_secs, 30 * 60);

        // answering is scheduled normally, and the cap removes the card
        set_budget(
            &mut col,
            parent.id,
            DeckTimeBudget {
                max_dr: 100,
                max_passes_per_card: 1,
                ..Default::default()
            },
        );
        col.answer_good();
        let card = col.storage.get_card(weak)?.unwrap();
        assert!(card.due > col.timing_today()?.days_elapsed as i32);
        assert_eq!(queued_ids(&mut col), vec![strong]);
        Ok(())
    }

    #[test]
    fn fails_count_towards_the_total_cap_but_not_the_passes() -> Result<()> {
        use RevlogReviewKind::*;
        // the cards left once one has been failed and then passed today
        let left = |max_passes_per_card, max_total_reviews_per_card| -> Result<usize> {
            let mut col = Collection::new();
            let deck = DeckAdder::new("Passes").add(&mut col);
            let card = review_card(
                &mut col,
                deck.id,
                &[(30, 3, Learning), (0, 1, Review), (0, 3, Relearning)],
            );
            let answers = col.answers_today_by_card()?[&card];
            assert_eq!((answers.total, answers.passes), (2, 1));
            let budget = DeckTimeBudget {
                max_passes_per_card,
                max_total_reviews_per_card,
                ..Default::default()
            };
            let mut cards = col.cards_in_queues(&[deck.id], &REVIEW_QUEUES)?;
            assert_eq!(cards.len(), 1);
            col.drop_cards_at_cap(&mut cards, &budget)?;
            Ok(cards.len())
        };
        assert_eq!(left(2, NO_REVIEW_CAP)?, 1);
        assert_eq!(left(1, NO_REVIEW_CAP)?, 0);
        assert_eq!(left(2, 3)?, 1);
        assert_eq!(left(2, 2)?, 0);
        Ok(())
    }

    #[test]
    fn review_limits_saved_by_older_versions_are_reset() {
        let config: TimeBudgetConfig = serde_json::from_str(
            r#"{"decks": {"1": {"minutes": 5, "overrides": {"maxReviewsPerCard": 3,
                                "maxPassesPerCard": 1, "limitNewCards": false, "minDr": 50}}},
                "maxReviewsPerCard": 3, "maxPassesPerCard": 2, "maxTotalReviewsPerCard": 4,
                "limitNewCards": false, "maxDr": 90}"#,
        )
        .unwrap();
        assert_eq!(
            config.budget_for(DeckId(1), 0).unwrap(),
            DeckTimeBudget {
                minutes: 5,
                max_passes_per_card: NO_REVIEW_CAP,
                max_total_reviews_per_card: NO_REVIEW_CAP,
                // other settings are kept
                min_dr: 50,
                max_dr: 90,
                ..config.budget_for(DeckId(1), 0).unwrap()
            }
        );
    }

    #[test]
    fn limits_are_shared_by_all_decks() {
        let config: TimeBudgetConfig = serde_json::from_str(
            r#"{"decks": {"1": {"minutes": 65, "minDr": 10}, "2": {"enabled": false}},
                "dailyPassLimit": 2, "dailyReviewLimit": 4, "maxDr": 90}"#,
        )
        .unwrap();
        let budget = config.budget_for(DeckId(1), 0).unwrap();
        assert_eq!(
            budget,
            DeckTimeBudget {
                enabled: true,
                minutes: 65,
                max_passes_per_card: 2,
                max_total_reviews_per_card: 4,
                max_reviews_first_day: None,
                // unset shared values use the defaults; older per-deck values
                // are ignored
                min_dr: 60,
                max_dr: 90,
                ideal_min: 80,
                ideal_max: 90,
                order: CardOrder::default(),
                endless: false,
            }
        );
        assert_eq!(config.budget_for(DeckId(2), 0), None);
        assert_eq!(
            config.active_deck_ids(0).collect::<Vec<_>>(),
            vec![DeckId(1)]
        );
    }

    #[test]
    fn deck_overrides_replace_the_shared_limits() {
        let config: TimeBudgetConfig = serde_json::from_str(
            r#"{"decks": {
                  "1": {"minutes": 30, "overrides": {
                          "dailyPassLimit": 1, "minDr": 50, "idealMax": 85,
                          "order": ["new", "reReview"],
                          "weekdayMinutes": [13, 20, 20, 20, 20, 30, 30]}},
                  "2": {"minutes": 30}},
                "dailyPassLimit": 2, "minDr": 60, "maxDr": 90}"#,
        )
        .unwrap();
        // Monday: the deck's own limits, and Monday's time
        let budget = config.budget_for(DeckId(1), 0).unwrap();
        assert_eq!(
            budget,
            DeckTimeBudget {
                enabled: true,
                minutes: 13,
                max_passes_per_card: 1,
                max_total_reviews_per_card: NO_REVIEW_CAP,
                max_reviews_first_day: None,
                min_dr: 50,
                // unset: the shared maximum still applies
                max_dr: 90,
                // unset: the shared (here default) ideal minimum applies
                ideal_min: 80,
                ideal_max: 85,
                // the deck's own order, with the group it leaves out last
                order: CardOrder::Groups([
                    CardGroup::New,
                    CardGroup::ReReview,
                    CardGroup::RePassed,
                    CardGroup::FirstReview,
                ]),
                endless: false,
            }
        );
        // Saturday has its own time
        assert_eq!(config.budget_for(DeckId(1), 5).unwrap().minutes, 30);
        // a deck without overrides is unaffected
        let plain = config.budget_for(DeckId(2), 0).unwrap();
        assert_eq!(
            (plain.minutes, plain.max_passes_per_card, plain.min_dr),
            (30, 2, 60)
        );
        assert_eq!(plain.ideal_band(), (80, 90));
        assert_eq!(plain.order, CardOrder::default());
        // a week with fewer days than expected falls back to the deck's time
        let short: TimeBudgetConfig = serde_json::from_str(
            r#"{"decks": {"1": {"minutes": 45, "overrides": {"weekdayMinutes": [10]}}}}"#,
        )
        .unwrap();
        assert_eq!(short.budget_for(DeckId(1), 0).unwrap().minutes, 10);
        assert_eq!(short.budget_for(DeckId(1), 3).unwrap().minutes, 45);
        // a day set to 0 keeps the budget, with no time in it
        let skipped: TimeBudgetConfig = serde_json::from_str(
            r#"{"decks": {"1": {"minutes": 45, "overrides": {"weekdayMinutes": [0, 20]}}}}"#,
        )
        .unwrap();
        assert_eq!(skipped.budget_for(DeckId(1), 0).unwrap().minutes, 0);
        assert_eq!(skipped.active_deck_ids(0).count(), 1);
        assert_eq!(skipped.budget_for(DeckId(1), 1).unwrap().minutes, 20);
    }

    #[test]
    fn stored_order_keeps_the_place_of_passed_cards_unless_outdated() {
        use CardGroup::*;
        let order = |json: &str| {
            serde_json::from_str::<TimeBudgetConfig>(json)
                .unwrap()
                .shared_order()
        };
        // stored before passed cards were a group: they follow the failed ones
        assert_eq!(
            order(r#"{"order": ["reReview", "new", "firstReview"]}"#),
            CardOrder::Groups([ReReview, RePassed, New, FirstReview])
        );
        assert_eq!(
            order(
                r#"{"order": ["firstReview", "new", "reReview"],
                    "orderWithPassed": ["rePassed", "firstReview", "new", "reReview"]}"#
            ),
            CardOrder::Groups([RePassed, FirstReview, New, ReReview])
        );
        // an older version moved the new cards first since
        assert_eq!(
            order(
                r#"{"order": ["new", "firstReview", "reReview"],
                    "orderWithPassed": ["rePassed", "firstReview", "new", "reReview"]}"#
            ),
            CardOrder::Groups([New, FirstReview, ReReview, RePassed])
        );
    }

    #[test]
    fn new_then_by_recall_replaces_the_shared_order_only() {
        let config: TimeBudgetConfig = serde_json::from_str(
            r#"{"decks": {"1": {}, "2": {"overrides": {"order": ["new"]}}},
                "order": ["reReview"], "newThenByRecall": true}"#,
        )
        .unwrap();
        let order = |deck| config.budget_for(DeckId(deck), 0).unwrap().order;
        assert_eq!(config.shared_order(), CardOrder::NewThenRecall);
        assert_eq!(order(1), CardOrder::NewThenRecall);
        assert_eq!(order(2), stored_order(&[CardGroup::New], None));
    }

    #[test]
    fn answers_today_tell_failed_from_passed_by_the_latest_answer() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Deck").add(&mut col);
        let unseen = review_card(&mut col, deck.id, &[(1, 1, Review)]);
        let recovered = review_card(&mut col, deck.id, &[(0, 1, Review), (0, 3, Review)]);
        let failed = review_card(&mut col, deck.id, &[(0, 3, Review), (0, 1, Review)]);
        let answers = col.answers_today_by_card()?;
        let group = |id| CardGroup::of_review(answers.get(&id));
        assert_eq!(group(unseen), CardGroup::FirstReview);
        assert_eq!(group(recovered), CardGroup::RePassed);
        assert_eq!(group(failed), CardGroup::ReReview);
        Ok(())
    }

    #[test]
    fn the_ideal_band_is_held_inside_the_target() {
        let band = |min_dr, max_dr, ideal_min, ideal_max| {
            DeckTimeBudget {
                min_dr,
                max_dr,
                ideal_min,
                ideal_max,
                ..Default::default()
            }
            .ideal_band()
        };
        // the defaults sit inside the default target
        assert_eq!(band(60, 95, 80, 90), (80, 90));
        // a band wider than the target is pulled in at both ends
        assert_eq!(band(70, 85, 50, 99), (70, 85));
        // a band entirely above the target collapses onto its top
        assert_eq!(band(40, 60, 80, 90), (60, 60));
        // out of order: the maximum follows the minimum
        assert_eq!(band(60, 95, 90, 80), (90, 90));
        // a target in the wrong order still gives a band inside it
        assert_eq!(band(95, 60, 80, 90), (60, 60));
    }

    #[test]
    fn overrides_are_kept_when_the_settings_are_written_back() {
        let json = r#"{"decks": {"1": {"enabled": true, "minutes": 30,
                       "overrides": {"minDr": 50, "weekdayMinutes": [13, 30]}}},
                       "dailyPassLimit": 3, "minDr": 60, "maxDr": 95,
                       "order": ["firstReview", "new", "reReview"]}"#;
        let config: TimeBudgetConfig = serde_json::from_str(json).unwrap();
        let written: TimeBudgetConfig =
            serde_json::from_str(&serde_json::to_string(&config).unwrap()).unwrap();
        assert_eq!(written, config);
        // unset fields are left out rather than written as null
        let text = serde_json::to_string(&config).unwrap();
        assert!(text.contains(r#""minDr":50"#) && text.contains(r#""weekdayMinutes":[13,30]"#));
        assert!(!text.contains("null"));
        // a deck with no overrides does not grow an empty object
        let plain: TimeBudgetConfig =
            serde_json::from_str(r#"{"decks": {"1": {"minutes": 30}}}"#).unwrap();
        assert!(!serde_json::to_string(&plain).unwrap().contains("overrides"));
    }

    #[test]
    fn the_weekday_comes_from_the_start_of_the_scheduler_day() -> Result<()> {
        use chrono::Datelike;
        let mut col = Collection::new();
        let timing = col.timing_today()?;
        let day_start = TimestampSecs(timing.next_day_at.0 - 86_400);
        let expected = day_start
            .datetime(day_start.local_utc_offset()?)?
            .weekday()
            .num_days_from_monday() as usize;
        assert_eq!(col.time_budget_weekday()?, expected);
        assert!(col.time_budget_weekday()? < 7);
        Ok(())
    }

    #[test]
    fn cards_are_scored_in_batches_and_refilled_ahead() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Batch").add(&mut col);
        for index in 0..16 {
            let button = if index % 2 == 0 { 1 } else { 3 };
            review_card(
                &mut col,
                deck.id,
                &[(30 + index, 3, Learning), (10, button, Review)],
            );
        }
        col.set_current_deck(deck.id)?;
        set_budget(
            &mut col,
            deck.id,
            DeckTimeBudget {
                max_dr: 100,
                max_passes_per_card: 1,
                ..Default::default()
            },
        );
        let batch_len =
            |col: &Collection| col.state.time_budget_batch.as_ref().unwrap().cards.len();

        // one batch of ten is scored; the counts cover every eligible card
        let queue = col.get_queued_cards(100, false)?;
        let first: Vec<_> = queue.cards.iter().map(|queued| queued.card.id).collect();
        assert_eq!(first.len(), 10);
        assert_eq!(queue.review_count, 16);

        // answers are served from the batch without scoring again
        col.answer_good();
        assert_eq!(batch_len(&col), 9);
        assert_eq!(queued_ids(&mut col), first[1..]);
        for _ in 0..3 {
            col.answer_good();
        }
        assert!(!col.prefetch_time_budget_cards()?);
        assert_eq!(batch_len(&col), 6);

        // after the fifth answer, the next batch is scored ahead of time
        col.answer_good();
        assert_eq!(batch_len(&col), 5);
        assert!(col.prefetch_time_budget_cards()?);
        assert_eq!(batch_len(&col), 10);
        assert_eq!(col.get_queued_cards(1, false)?.review_count, 11);

        // without a prefetch, a used-up batch is refilled when needed
        for _ in 0..10 {
            col.answer_good();
        }
        assert_eq!(batch_len(&col), 0);
        assert_eq!(queued_ids(&mut col).len(), 1);
        col.answer_good();
        assert!(queued_ids(&mut col).is_empty());
        Ok(())
    }

    #[test]
    fn new_cards_follow_the_deck_limit_and_order() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Mixed")
            .with_config(|config| config.inner.new_per_day = 2)
            .add(&mut col);
        let review = review_card(&mut col, deck.id, &[(20, 3, Learning), (10, 1, Review)]);
        let new_cards: Vec<CardId> = (0..3)
            .map(|_| CardAdder::new().deck(deck.id).add(&mut col)[0].id)
            .collect();
        col.set_current_deck(deck.id)?;
        let mut budget = DeckTimeBudget {
            max_dr: 100,
            ..Default::default()
        };
        set_budget(&mut col, deck.id, budget.clone());
        // at most two new cards in deck order, then first reviews
        let queue = col.get_queued_cards(100, false)?;
        let ids: Vec<_> = queue.cards.iter().map(|queued| queued.card.id).collect();
        assert_eq!(ids, vec![new_cards[0], new_cards[1], review]);
        assert_eq!((queue.new_count, queue.review_count), (2, 1));
        assert_eq!(queue.cards[0].kind, QueueEntryKind::New);

        budget.order = CardOrder::Groups([
            CardGroup::FirstReview,
            CardGroup::New,
            CardGroup::ReReview,
            CardGroup::RePassed,
        ]);
        set_budget(&mut col, deck.id, budget);
        assert_eq!(
            queued_ids(&mut col),
            vec![review, new_cards[0], new_cards[1]]
        );
        Ok(())
    }

    #[test]
    fn new_card_limit_applies_to_subdecks() -> Result<()> {
        let mut col = Collection::new();
        let parent = DeckAdder::new("Parent")
            .with_config(|config| config.inner.new_per_day = 3)
            .add(&mut col);
        let child = DeckAdder::new("Parent::Child")
            .with_config(|config| config.inner.new_per_day = 1)
            .add(&mut col);
        let in_child: Vec<CardId> = (0..2)
            .map(|_| CardAdder::new().deck(child.id).add(&mut col)[0].id)
            .collect();
        let in_parent: Vec<CardId> = (0..3)
            .map(|_| CardAdder::new().deck(parent.id).add(&mut col)[0].id)
            .collect();
        col.set_current_deck(parent.id)?;
        set_budget(
            &mut col,
            parent.id,
            DeckTimeBudget {
                ..Default::default()
            },
        );
        // one from the child (its limit), then the parent's up to its limit
        assert_eq!(
            queued_ids(&mut col),
            vec![in_child[0], in_parent[0], in_parent[1]]
        );
        Ok(())
    }

    #[test]
    fn answers_can_be_undone() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        let first = review_card(&mut col, deck.id, &[(20, 3, Learning), (10, 1, Review)]);
        let second = review_card(&mut col, deck.id, &[(30, 3, Learning), (10, 1, Review)]);
        col.set_current_deck(deck.id)?;
        set_budget(
            &mut col,
            deck.id,
            DeckTimeBudget {
                max_dr: 100,
                ..Default::default()
            },
        );
        let shown = queued_ids(&mut col)[0];
        col.answer_good();
        col.prefetch_time_budget_cards()?;
        let scored = col.state.time_budget_batch.clone().unwrap().cards;
        col.undo()?;
        // the batch is kept, so going back does not pause while every card
        // is scored again
        assert_eq!(col.state.time_budget_batch.as_ref().unwrap().cards, scored);
        // and the model takes the answer back without a full replay
        assert!(!col.instant_history()?.stale);
        // the undone card is shown again, first
        assert_eq!(queued_ids(&mut col)[0], shown);
        col.answer_good();
        col.prefetch_time_budget_cards()?;
        col.undo()?;
        col.redo()?;
        col.prefetch_time_budget_cards()?;
        col.undo()?;
        assert_eq!(queued_ids(&mut col)[0], shown);
        assert!(!col.instant_history()?.stale);
        assert!(queued_ids(&mut col).contains(&first) && queued_ids(&mut col).contains(&second));
        Ok(())
    }

    #[test]
    fn going_back_twice_shows_both_cards_without_scoring_again() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        for index in 0..4 {
            review_card(
                &mut col,
                deck.id,
                &[(30 + index, 3, Learning), (10, 1, Review)],
            );
        }
        col.set_current_deck(deck.id)?;
        set_budget(
            &mut col,
            deck.id,
            DeckTimeBudget {
                max_dr: 100,
                ..Default::default()
            },
        );
        let order = queued_ids(&mut col);
        assert_eq!(order.len(), 4);
        col.answer_good();
        col.answer_good();
        let scored = col.state.time_budget_batch.clone().unwrap().cards;

        col.undo()?;
        col.undo()?;
        assert_eq!(col.state.time_budget_batch.as_ref().unwrap().cards, scored);
        // both cards are shown again, the one answered first at the front
        let queue = col.get_queued_cards(100, false)?;
        let ids: Vec<_> = queue.cards.iter().map(|queued| queued.card.id).collect();
        assert_eq!(ids[..2], order[..2]);
        assert_eq!(ids.len(), 4);
        assert_eq!(queue.review_count, 4);
        // answering them again picks up where it left off
        col.answer_good();
        assert_eq!(queued_ids(&mut col)[0], order[1]);
        Ok(())
    }

    #[test]
    fn new_card_answers_can_be_undone() -> Result<()> {
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        let new_cards: Vec<CardId> = (0..3)
            .map(|_| CardAdder::new().deck(deck.id).add(&mut col)[0].id)
            .collect();
        col.set_current_deck(deck.id)?;
        set_budget(&mut col, deck.id, DeckTimeBudget::default());
        // the deck list warms the model before studying, so answers are
        // picked up one at a time and can be taken back
        assert!(!col.time_budget_status(true)?.decks[0].done);
        for _ in 0..3 {
            assert_eq!(queued_ids(&mut col)[0], new_cards[0]);
            col.answer_again();
            col.prefetch_time_budget_cards()?;
            col.get_queued_cards(1, false)?;
            col.undo()?;
            let queue = col.get_queued_cards(100, false)?;
            assert_eq!(queue.cards[0].card.id, new_cards[0]);
            assert_eq!(queue.cards[0].kind, QueueEntryKind::New);
            assert!(!col.instant_history()?.stale);
        }
        // answering after the undo works, with the model rebuilt or not
        col.answer_good();
        col.answer_good();
        col.prefetch_time_budget_cards()?;
        col.answer_good();
        Ok(())
    }

    #[test]
    fn continuing_shows_reviews_at_any_recall() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        let review = review_card(
            &mut col,
            deck.id,
            &[
                (90, 3, Learning),
                (80, 3, Review),
                (60, 4, Review),
                (2, 4, Review),
            ],
        );
        let new_card = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        col.set_current_deck(deck.id)?;
        // the review is well above the maximum: only the new card is shown
        let budget = DeckTimeBudget {
            minutes: 1,
            min_dr: 10,
            max_dr: 20,
            ..Default::default()
        };
        set_budget(&mut col, deck.id, budget.clone());
        assert_eq!(queued_ids(&mut col), vec![new_card]);
        // a minute and a half studied today: the goal is reached
        col.storage.add_revlog_entry(
            &RevlogEntry {
                id: RevlogId(TimestampMillis::now().0 - 1000),
                cid: new_card,
                button_chosen: 3,
                taken_millis: 90_000,
                review_kind: Learning,
                ..Default::default()
            },
            true,
        )?;
        assert!(queued_ids(&mut col).is_empty());
        let congrats = col.congrats_info()?.time_budget.unwrap();
        assert!(congrats.time_used_up && !congrats.continued);
        // the review left is the weakest card, at or above the minimum
        let review_card = col.storage.get_card(review)?.unwrap();
        let recall = col.predict_recall(&[review_card])?[0];
        assert_eq!(congrats.lowest_recall, Some(recall));
        assert!(recall >= 0.1);
        // with the retention graph and the budget's target band
        let retention = congrats.retention_over_time.unwrap();
        assert_eq!(
            (retention.target_min, retention.target_max),
            (Some(0.1), Some(0.2))
        );

        // continuing shows the review whatever its recall, and new cards
        // within the deck's limit
        col.continue_time_budget()?;
        assert_eq!(queued_ids(&mut col), vec![review, new_card]);
        let congrats = col.congrats_info()?.time_budget.unwrap();
        assert!(congrats.continued && congrats.lowest_recall.is_none());
        assert!(congrats.retention_over_time.is_none());
        let status = col.time_budget_status(true)?;
        assert!(status.decks[0].continued && !status.decks[0].done);
        Ok(())
    }

    #[test]
    fn stats_show_target_band_of_current_deck_budget() -> Result<()> {
        let mut col = Collection::new();
        let parent = DeckAdder::new("Parent").add(&mut col);
        let child = DeckAdder::new("Parent::Child").add(&mut col);
        col.set_current_deck(child.id)?;
        let band = |col: &mut Collection, search| -> Result<_> {
            let retention = col
                .graph_data_for_search(search, 30)?
                .retention_over_time
                .unwrap();
            Ok((
                retention.target_min,
                retention.target_max,
                retention.ideal_min,
                retention.ideal_max,
            ))
        };
        assert_eq!(band(&mut col, "deck:current")?, (None, None, None, None));

        set_budget(
            &mut col,
            parent.id,
            DeckTimeBudget {
                min_dr: 70,
                max_dr: 90,
                ..Default::default()
            },
        );
        assert_eq!(
            band(&mut col, "deck:current")?,
            (Some(0.7), Some(0.9), Some(0.8), Some(0.9))
        );
        // an ideal band outside the target is held inside it
        set_budget(
            &mut col,
            parent.id,
            DeckTimeBudget {
                min_dr: 70,
                max_dr: 85,
                ideal_min: 60,
                ideal_max: 95,
                ..Default::default()
            },
        );
        assert_eq!(
            band(&mut col, "deck:current")?,
            (Some(0.7), Some(0.85), Some(0.7), Some(0.85))
        );
        // the whole collection is not covered by one budget
        assert_eq!(band(&mut col, "")?, (None, None, None, None));
        Ok(())
    }

    #[test]
    fn used_budget_falls_back_to_minimum_recall() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        let card = review_card(&mut col, deck.id, &[(20, 3, Learning), (10, 3, Review)]);
        col.set_current_deck(deck.id)?;
        let budget = DeckTimeBudget {
            minutes: 1,
            max_dr: 100,
            min_dr: 0,
            ..Default::default()
        };
        set_budget(&mut col, deck.id, budget.clone());
        assert_eq!(queued_ids(&mut col), vec![card]);
        assert!(!col.time_budget_status(true)?.decks[0].done);

        // a minute and a half studied today: only cards below the minimum
        col.storage.add_revlog_entry(
            &RevlogEntry {
                id: RevlogId(TimestampMillis::now().0 - 1000),
                cid: card,
                button_chosen: 3,
                ease_factor: 2500,
                taken_millis: 90_000,
                review_kind: Review,
                ..Default::default()
            },
            true,
        )?;
        assert!(queued_ids(&mut col).is_empty());
        // time is up and nothing is below the minimum: done for today
        assert!(col.time_budget_status(true)?.decks[0].done);
        set_budget(
            &mut col,
            deck.id,
            DeckTimeBudget {
                min_dr: 100,
                ..budget
            },
        );
        assert_eq!(queued_ids(&mut col), vec![card]);
        let status = col.time_budget_status(true)?;
        assert_eq!(status.decks[0].remaining_secs, -30);
        assert!(!status.decks[0].done);
        Ok(())
    }

    #[test]
    fn zero_minutes_skips_the_deck_until_continued() -> Result<()> {
        use RevlogReviewKind::*;
        let mut col = Collection::new();
        let deck = DeckAdder::new("Budget").add(&mut col);
        let review = review_card(&mut col, deck.id, &[(20, 3, Learning), (10, 3, Review)]);
        // due today, so Anki's own queue would show it
        let due = CardAdder::new()
            .deck(deck.id)
            .due_dates(["0"])
            .add(&mut col)[0]
            .id;
        let new_card = CardAdder::new().deck(deck.id).add(&mut col)[0].id;
        col.set_current_deck(deck.id)?;
        assert!(queued_ids(&mut col).contains(&due));

        // every card is below the minimum, but the day is skipped
        set_budget(
            &mut col,
            deck.id,
            DeckTimeBudget {
                minutes: 0,
                min_dr: 100,
                max_dr: 100,
                ..Default::default()
            },
        );
        let queue = col.get_queued_cards(100, false)?;
        assert!(queue.cards.is_empty());
        assert_eq!(
            (queue.new_count, queue.learning_count, queue.review_count),
            (0, 0, 0)
        );
        // the deck is still listed, with no time left
        let status = col.time_budget_status(false)?;
        assert_eq!(status.decks.len(), 1);
        assert_eq!(status.decks[0].remaining_secs, 0);
        assert!(col.time_budget_status(true)?.decks[0].done);
        let congrats = col.congrats_info()?.time_budget.unwrap();
        assert!(!congrats.continued && !congrats.time_used_up);
        assert!(congrats.lowest_recall.is_none());

        // the user may still choose to study
        col.continue_time_budget()?;
        let ids = queued_ids(&mut col);
        assert_eq!(ids.len(), 3);
        assert!([review, due, new_card].iter().all(|id| ids.contains(id)));
        assert!(!col.time_budget_status(true)?.decks[0].done);
        Ok(())
    }

    fn set_setup(col: &mut Collection, default_minutes: Option<u32>) {
        col.set_config(STUDY_SETUP_KEY, &StudySetup { default_minutes })
            .unwrap();
    }

    #[test]
    fn default_time_covers_decks_without_settings() -> Result<()> {
        let mut col = Collection::new();
        let own = DeckAdder::new("Own").add(&mut col);
        let plain = DeckAdder::new("Plain").add(&mut col);
        let child = DeckAdder::new("Plain::Child").add(&mut col);
        let off = DeckAdder::new("Off").add(&mut col);
        set_budget(
            &mut col,
            own.id,
            DeckTimeBudget {
                minutes: 10,
                ..Default::default()
            },
        );
        assert!(col.active_time_budget(plain.id)?.is_none());

        set_setup(&mut col, Some(45));
        let mut config = col.time_budget_config();
        config.decks.insert(
            off.id.0.to_string(),
            DeckBudgetEntry {
                enabled: false,
                ..Default::default()
            },
        );
        col.set_config(TIME_BUDGET_CONFIG_KEY, &config)?;

        let minutes = |col: &mut Collection, id| {
            col.active_time_budget(id)
                .unwrap()
                .map(|active| (active.root.id, active.budget.minutes))
        };
        assert_eq!(minutes(&mut col, own.id), Some((own.id, 10)));
        assert_eq!(minutes(&mut col, plain.id), Some((plain.id, 45)));
        // a subdeck shares its parent's time instead of getting its own
        assert_eq!(minutes(&mut col, child.id), Some((plain.id, 45)));
        assert_eq!(minutes(&mut col, off.id), None);
        let listed: Vec<_> = col
            .time_budget_status(false)?
            .decks
            .iter()
            .map(|deck| deck.deck_id)
            .collect();
        assert!(listed.contains(&own.id.0) && listed.contains(&plain.id.0));
        assert!(!listed.contains(&child.id.0) && !listed.contains(&off.id.0));
        // decks added later are covered too
        let later = DeckAdder::new("Later").add(&mut col);
        assert_eq!(minutes(&mut col, later.id), Some((later.id, 45)));
        Ok(())
    }

    fn candidate(id: i64, retrievability: f32) -> Candidate {
        grouped(id, retrievability, CardGroup::FirstReview)
    }

    fn grouped(id: i64, retrievability: f32, group: CardGroup) -> Candidate {
        Candidate {
            card_id: CardId(id),
            retrievability,
            learning: false,
            group,
        }
    }

    fn select(candidates: Vec<Candidate>, last_answered: Option<CardId>) -> Vec<Candidate> {
        select_candidates(candidates, 0.95, true, CardOrder::default(), last_answered)
    }

    #[test]
    fn selection_orders_by_recall_and_applies_threshold() {
        let selected = select(
            vec![candidate(1, 0.9), candidate(2, 0.5), candidate(3, 0.97)],
            None,
        );
        assert_eq!(selected, vec![candidate(2, 0.5), candidate(1, 0.9)]);
    }

    #[test]
    fn last_answered_card_is_not_repeated_immediately() {
        let selected = select(vec![candidate(1, 0.4), candidate(2, 0.5)], Some(CardId(1)));
        assert_eq!(selected[0].card_id, CardId(2));
        // ...unless it is the only card left
        let selected = select(vec![candidate(1, 0.4)], Some(CardId(1)));
        assert_eq!(selected[0].card_id, CardId(1));
    }

    #[test]
    fn groups_follow_the_configured_order() {
        use CardGroup::*;
        let cards = vec![
            grouped(1, 0.3, ReReview),
            grouped(2, 0.8, FirstReview),
            grouped(3, 0.0, New),
            grouped(4, 0.5, FirstReview),
            grouped(5, 0.0, New),
            grouped(6, 0.99, ReReview),
            grouped(7, 0.2, RePassed),
        ];
        let ids = |selected: Vec<Candidate>| -> Vec<i64> {
            selected.iter().map(|card| card.card_id.0).collect()
        };
        // default: new cards in deck order, first reviews by recall, then re-reviews
        assert_eq!(ids(select(cards.clone(), None)), vec![3, 5, 4, 2, 1, 7]);
        assert_eq!(
            ids(select_candidates(
                cards.clone(),
                0.95,
                true,
                CardOrder::Groups([RePassed, New, FirstReview, ReReview]),
                None
            )),
            vec![7, 3, 5, 4, 2, 1]
        );
        // an incomplete order falls back to the default for the rest
        assert_eq!(
            ids(select_candidates(
                cards.clone(),
                0.95,
                true,
                stored_order(&[FirstReview], None),
                None
            )),
            vec![4, 2, 3, 5, 1, 7]
        );
        // new cards, then every review by recall
        assert_eq!(
            ids(select_candidates(
                cards.clone(),
                0.95,
                true,
                CardOrder::NewThenRecall,
                None
            )),
            vec![3, 5, 7, 1, 4, 2]
        );
        // no new cards once the time is used up
        assert_eq!(
            ids(select_candidates(
                cards,
                0.95,
                false,
                CardOrder::default(),
                None
            )),
            vec![4, 2, 1, 7]
        );
    }

    #[test]
    fn threshold_drops_to_minimum_once_budget_is_used() {
        let budget = DeckTimeBudget::default();
        assert_eq!(budget.threshold(1), 0.95);
        assert_eq!(budget.threshold(0), 0.60);
        assert_eq!(budget.threshold(-30), 0.60);
    }

    /// What the reviewer waits on between one answer and the next card, and
    /// what the background prefetch then costs.
    ///
    /// cargo test --release -p anki --lib time_budget_answer_speed --
    /// --ignored --nocapture
    #[test]
    #[ignore]
    fn time_budget_answer_speed() -> Result<()> {
        use crate::scheduler::answering::CardAnswer;
        use crate::scheduler::answering::Rating;

        let mut col = Collection::new();
        let deck = DeckAdder::new("Bench").add(&mut col);
        let cards = 5_000;
        let reviews_per_card = 40;
        let now = TimestampMillis::now().0;
        col.transact_no_undo(|col| {
            for index in 0..cards {
                let mut card = Card::new(NoteId(index + 1), 0, deck.id, 0);
                card.ctype = crate::card::CardType::Review;
                card.queue = CardQueue::Review;
                card.interval = 10;
                card.ease_factor = 2500;
                col.storage.add_card(&mut card)?;
                for review in 0..reviews_per_card {
                    col.storage.add_revlog_entry(
                        &RevlogEntry {
                            id: RevlogId(
                                now - (reviews_per_card - review) * DAY_MILLIS + index * 10,
                            ),
                            cid: card.id,
                            button_chosen: if review % 7 == 0 { 1 } else { 3 },
                            interval: 10,
                            ease_factor: 2500,
                            taken_millis: 4_000,
                            review_kind: if review == 0 {
                                RevlogReviewKind::Learning
                            } else {
                                RevlogReviewKind::Review
                            },
                            ..Default::default()
                        },
                        false,
                    )?;
                }
            }
            Ok(())
        })?;
        col.set_current_deck(deck.id)?;
        set_budget(
            &mut col,
            deck.id,
            DeckTimeBudget {
                minutes: 30,
                max_dr: 100,
                ..Default::default()
            },
        );

        // the deck list warms the model up before the first card
        let started = std::time::Instant::now();
        col.instant_history()?;
        println!(
            "replayed {} reviews in {:?}",
            cards * reviews_per_card,
            started.elapsed()
        );
        let started = std::time::Instant::now();
        col.prefetch_time_budget_cards()?;
        println!("first batch scored in {:?}", started.elapsed());

        for answer in 0..12 {
            let started = std::time::Instant::now();
            let queued = col.get_queued_cards(1, false)?;
            let fetch = started.elapsed();
            let card = queued.cards.first().expect("a card to answer");
            let mut card_answer = CardAnswer {
                card_id: card.card.id,
                current_state: card.states.current,
                new_state: card.states.good,
                rating: Rating::Good,
                answered_at: TimestampMillis::now(),
                milliseconds_taken: 4_000,
                custom_data: None,
                from_queue: true,
            };
            let started = std::time::Instant::now();
            col.answer_card(&mut card_answer)?;
            let answered = started.elapsed();
            let started = std::time::Instant::now();
            let scored = col.prefetch_time_budget_cards()?;
            let prefetch = started.elapsed();
            println!(
                "answer {answer}: next card in {fetch:?}, answer in {answered:?}, \
                 prefetch in {prefetch:?}{}",
                if scored { " (scored a batch)" } else { "" }
            );
        }

        // going back: the background work after the card is shown again
        // holds the collection, so the answer side waits on it
        let started = std::time::Instant::now();
        col.undo()?;
        let undone = started.elapsed();
        let started = std::time::Instant::now();
        col.get_queued_cards(1, false)?;
        let fetch = started.elapsed();
        let started = std::time::Instant::now();
        col.prefetch_time_budget_cards()?;
        println!(
            "undo in {undone:?}: next card in {fetch:?}, prefetch in {:?}",
            started.elapsed()
        );
        Ok(())
    }
}
