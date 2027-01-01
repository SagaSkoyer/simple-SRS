// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

use crate::prelude::*;

#[derive(Debug)]
pub(crate) struct CongratsInfo {
    pub learn_count: u32,
    pub next_learn_due: u32,
    pub review_remaining: bool,
    pub new_remaining: bool,
    pub have_sched_buried: bool,
    pub have_user_buried: bool,
}

impl Collection {
    pub fn congrats_info(&mut self) -> Result<anki_proto::scheduler::CongratsInfoResponse> {
        let deck = self.get_current_deck()?;
        let today = self.timing_today()?.days_elapsed;
        let info = self.storage.congrats_info(&deck, today)?;
        // with cards due by predicted recall, one due by date may not be
        let pulled = self.pull_cards_for_queue(deck.id)?;
        let review_remaining = match &pulled {
            Some(pulled) => !pulled.cards.is_empty(),
            None => info.review_remaining,
        };
        // they can't be shown ahead of time either, as their recall is too high
        let learn_ahead_secs = if pulled.is_some() {
            0
        } else {
            self.learn_ahead_secs() as i64
        };
        let is_filtered_deck = deck.is_filtered();
        let deck_description = deck.rendered_description();
        let secs_until_next_learn = if info.next_learn_due == 0 {
            // signal to the frontend that no learning cards are due later
            86_400
        } else {
            ((info.next_learn_due as i64) - learn_ahead_secs - TimestampSecs::now().0).max(60)
                as u32
        };
        Ok(anki_proto::scheduler::CongratsInfoResponse {
            learn_remaining: info.learn_count,
            review_remaining,
            new_remaining: info.new_remaining,
            have_sched_buried: info.have_sched_buried,
            have_user_buried: info.have_user_buried,
            is_filtered_deck,
            secs_until_next_learn,
            bridge_commands_supported: true,
            deck_description,
            time_budget: self.time_budget_congrats(deck.id)?,
            endless: self.endless_mode() && !is_filtered_deck,
            endless_caps_reached: self.endless_caps_reached(deck.id)?,
        })
    }
}

#[cfg(test)]
mod test {
    use super::*;

    #[test]
    fn empty() {
        let mut col = Collection::new();
        let info = col.congrats_info().unwrap();
        assert_eq!(
            info,
            anki_proto::scheduler::CongratsInfoResponse {
                learn_remaining: 0,
                review_remaining: false,
                new_remaining: false,
                have_sched_buried: false,
                have_user_buried: false,
                is_filtered_deck: false,
                secs_until_next_learn: 86_400,
                bridge_commands_supported: true,
                deck_description: "".to_string(),
                time_budget: None,
                endless: false,
                endless_caps_reached: false,
            }
        )
    }
}
