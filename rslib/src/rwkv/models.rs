// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! A thin wrapper around the RWKV engine that serves the bundled models:
//! RWKV-Instant recall predictions, and RWKV-Curve intervals. Both models see
//! the same answers, so they are replayed, taken back and saved together.

use std::io;
use std::io::Read;
use std::io::Write;

use super::ReviewInput;
use super::ReviewStateOwned;
use super::RwkvInference;
use super::RwkvInferenceState;
use super::RwkvWarmUpSnapshot;
use super::StatePrecision;

/// The show-time instant-only small model (SM98) from the JSchoreels/anki
/// fork: trained only to predict the next answer at the moment a card is
/// shown. It has no trained forgetting curve.
static SM98_WEIGHTS: &[u8] = include_bytes!("sm98.weights.bin");

/// The show-time two-head small model (SM118) from the same fork: its curve
/// head predicts how recall falls after an answer.
static SM118_WEIGHTS: &[u8] = include_bytes!("sm118.weights.bin");

/// Used if a query does not give its own.
const DEFAULT_TARGET_RETENTION: f32 = 0.9;
/// The scheduler applies the maximum interval of the deck options.
const MAX_INTERVAL_DAYS: u32 = 36_500;

/// Both models, with the same answers replayed.
pub(crate) struct RwkvModels {
    instant: Model,
    curve: Model,
}

/// Everything replaying one answer changes in the models, as it was before.
/// See [RwkvModels::checkpoint].
pub(crate) struct AnswerCheckpoint {
    instant: ModelCheckpoint,
    curve: ModelCheckpoint,
}

/// For each answer button, in days.
pub(crate) struct CurveIntervals {
    /// Until recall falls to the desired retention.
    pub intervals: [Option<f32>; 4],
    /// Until recall falls to 90%, which is what FSRS calls stability.
    pub s90s: [Option<f32>; 4],
}

impl RwkvModels {
    pub(crate) fn load() -> io::Result<Self> {
        Ok(Self {
            instant: Model::load(SM98_WEIGHTS)?,
            curve: Model::load(SM118_WEIGHTS)?,
        })
    }

    /// Feed answered reviews (oldest first) into the recurrent states.
    pub(crate) fn replay(&mut self, reviews: Vec<ReviewInput>) -> io::Result<()> {
        self.instant.replay(reviews.clone())?;
        self.curve.replay(reviews)
    }

    /// The parts of the models that replaying `review` next will change.
    /// Restoring it after the replay takes the answer back exactly.
    pub(crate) fn checkpoint(&self, review: &ReviewInput) -> AnswerCheckpoint {
        AnswerCheckpoint {
            instant: self.instant.checkpoint(review),
            curve: self.curve.checkpoint(review),
        }
    }

    /// Puts back what [Self::checkpoint] saved. With several answers
    /// replayed since, their checkpoints must be restored newest first.
    pub(crate) fn restore(&mut self, checkpoint: AnswerCheckpoint) -> io::Result<()> {
        self.instant.restore(checkpoint.instant)?;
        self.curve.restore(checkpoint.curve)
    }

    /// RWKV-Instant's probability of recall if each card were shown now.
    /// Queries do not change the state.
    pub(crate) fn predict(&mut self, queries: Vec<ReviewInput>) -> io::Result<Vec<f32>> {
        if queries.is_empty() {
            return Ok(vec![]);
        }
        self.instant
            .engine
            .predict_retrievability_many_from_warm_up(queries)
    }

    /// RWKV-Curve's intervals if the card were answered now.
    pub(crate) fn answer_intervals(&mut self, query: &ReviewInput) -> CurveIntervals {
        let (intervals, s90s) = self
            .curve
            .engine
            .predict_answer_intervals_from_warm_up(query);
        CurveIntervals { intervals, s90s }
    }

    /// RWKV-Curve's days from the card's last answer until its recall falls to
    /// `retention`. None if none of its answers were replayed.
    pub(crate) fn interval_since_last_answer(&self, card_id: i64, retention: f32) -> Option<f32> {
        self.curve
            .engine
            .interval_since_last_answer(card_id, retention)
    }

    /// Identifies the weights of both models, so saved state is only restored
    /// into the models that produced it.
    pub(crate) fn fingerprint() -> [u8; 32] {
        let mut hasher = blake3::Hasher::new();
        hasher.update(SM98_WEIGHTS);
        hasher.update(SM118_WEIGHTS);
        *hasher.finalize().as_bytes()
    }

    /// Writes the recurrent states and feature caches.
    pub(crate) fn write_state(&self, out: &mut impl Write) -> io::Result<()> {
        self.instant.write_state(out)?;
        self.curve.write_state(out)
    }

    /// Restores state written by [Self::write_state].
    pub(crate) fn read_state(&mut self, input: &mut impl Read) -> io::Result<()> {
        self.instant.read_state(input)?;
        self.curve.read_state(input)
    }
}

struct Model {
    engine: RwkvInference,
}

/// The recurrent states of an answer's card, note, deck and preset and the
/// global state, and the card's feature counters, ID encodings and curve.
struct ModelCheckpoint {
    card_id: i64,
    note_id: Option<i64>,
    deck_id: Option<i64>,
    preset_id: Option<i64>,
    states: ReviewStateOwned,
    features: RwkvInferenceState,
}

impl Model {
    fn load(weights: &[u8]) -> io::Result<Self> {
        let engine = RwkvInference::load_from_bytes(
            weights,
            DEFAULT_TARGET_RETENTION,
            MAX_INTERVAL_DAYS,
            StatePrecision::F32,
        )?
        // Both models were trained without the deleted-card signal.
        .with_leak_free_inputs()?;
        Ok(Self { engine })
    }

    fn replay(&mut self, reviews: Vec<ReviewInput>) -> io::Result<()> {
        if reviews.is_empty() {
            return Ok(());
        }
        self.engine.warm_up_reviews(reviews, false).map(|_| ())
    }

    fn checkpoint(&self, review: &ReviewInput) -> ModelCheckpoint {
        ModelCheckpoint {
            card_id: review.card_id,
            note_id: review.note_id,
            deck_id: review.deck_id,
            preset_id: review.preset_id,
            states: self.engine.warm_up_state(review),
            features: self.engine.state_for_review(
                review.card_id,
                review.note_id,
                review.deck_id,
                review.preset_id,
            ),
        }
    }

    fn restore(&mut self, checkpoint: ModelCheckpoint) -> io::Result<()> {
        self.engine.restore_warm_up_state(
            checkpoint.card_id,
            checkpoint.note_id,
            checkpoint.deck_id,
            checkpoint.preset_id,
            checkpoint.states,
        )?;
        self.engine.restore_state(&checkpoint.features);
        Ok(())
    }

    fn write_state(&self, out: &mut impl Write) -> io::Result<()> {
        write_blob(out, &self.engine.cache_state())?;
        let snapshot = self.engine.warm_up_snapshot();
        for states in [
            &snapshot.card_states,
            &snapshot.note_states,
            &snapshot.deck_states,
            &snapshot.preset_states,
        ] {
            write_u64(out, states.len() as u64)?;
            for (id, state) in states {
                out.write_all(&id.to_le_bytes())?;
                write_blob(out, state)?;
            }
        }
        match &snapshot.global_state {
            Some(state) => {
                out.write_all(&[1])?;
                write_blob(out, state)
            }
            None => out.write_all(&[0]),
        }
    }

    fn read_state(&mut self, input: &mut impl Read) -> io::Result<()> {
        let cache = read_blob(input)?;
        let mut maps: Vec<Vec<(i64, Vec<u8>)>> = Vec::with_capacity(4);
        for _ in 0..4 {
            let count = read_u64(input)?;
            let mut states = Vec::with_capacity(count.min(1 << 20) as usize);
            for _ in 0..count {
                states.push((read_i64(input)?, read_blob(input)?));
            }
            maps.push(states);
        }
        let mut has_global = [0u8];
        input.read_exact(&mut has_global)?;
        let global_state = match has_global[0] {
            0 => None,
            1 => Some(read_blob(input)?),
            _ => return Err(invalid("bad RWKV global state flag")),
        };
        let mut maps = maps.into_iter();
        let snapshot = RwkvWarmUpSnapshot {
            card_states: maps.next().unwrap(),
            note_states: maps.next().unwrap(),
            deck_states: maps.next().unwrap(),
            preset_states: maps.next().unwrap(),
            global_state,
        };
        self.engine.restore_cache_state(&cache)?;
        self.engine.restore_warm_up_snapshot(snapshot)
    }
}

fn invalid(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}

pub(crate) fn write_u64(out: &mut impl Write, value: u64) -> io::Result<()> {
    out.write_all(&value.to_le_bytes())
}

pub(crate) fn read_u64(input: &mut impl Read) -> io::Result<u64> {
    let mut bytes = [0; 8];
    input.read_exact(&mut bytes)?;
    Ok(u64::from_le_bytes(bytes))
}

pub(crate) fn read_i64(input: &mut impl Read) -> io::Result<i64> {
    read_u64(input).map(|value| value as i64)
}

fn write_blob(out: &mut impl Write, bytes: &[u8]) -> io::Result<()> {
    write_u64(out, bytes.len() as u64)?;
    out.write_all(bytes)
}

fn read_blob(input: &mut impl Read) -> io::Result<Vec<u8>> {
    let len = read_u64(input)?;
    if len > 1 << 32 {
        return Err(invalid("RWKV state blob too large"));
    }
    let mut bytes = vec![0; len as usize];
    input.read_exact(&mut bytes)?;
    Ok(bytes)
}
