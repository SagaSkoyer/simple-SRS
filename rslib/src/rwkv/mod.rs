// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! RWKV inference engine, ported from the JSchoreels/anki fork
//! (rslib/src/rwkv). Only the small-model engine is included, together with
//! two bundled models: the show-time instant-only model (SM98), which predicts
//! the probability of recall when a card is shown ("RWKV-Instant"), and the
//! show-time two-head model (SM118), whose forgetting curves give the
//! intervals of the answer buttons ("RWKV-Curve"). The weights are not covered
//! by the code's license: see WEIGHTS-NOTICE.md.

// Engine code is kept close to upstream to ease future syncs.
#![allow(dead_code)]

const SMALL_MODEL: bool = true;
mod answer_time;
mod api;
pub(crate) mod models;
mod paired;
include!("engine.rs");
