// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! Checks the bundled two-head model against the reference predictions
//! published with its weights, as the JSchoreels/anki fork does.

use std::io::Read;

use super::*;

#[derive(serde::Deserialize)]
struct Vectors {
    name: String,
    /// Elapsed days the forgetting curve is evaluated at.
    sweep: Vec<f32>,
    rows: Vec<VectorRow>,
}

#[derive(serde::Deserialize)]
struct VectorRow {
    features: Vec<f32>,
    ids: [i64; 5],
    skip: bool,
    elapsed: f32,
    fp32: Vec<f32>,
}

fn vector_input(row: &VectorRow) -> ReviewInput {
    ReviewInput {
        card_id: row.ids[0],
        deck_id: Some(row.ids[1]),
        note_id: Some(row.ids[2]),
        preset_id: Some(row.ids[3]),
        is_query: row.skip,
        ease: None,
        duration_millis: None,
        card_type: None,
        day_offset: None,
        current_elapsed_days: None,
        current_elapsed_seconds: None,
        target_retentions: [None; 4],
        enforce_grade_order: true,
    }
}

#[test]
fn curve_model_matches_the_published_vectors() {
    let mut data = Vec::new();
    flate2::read::GzDecoder::new(&include_bytes!("testdata/sm118-vectors.json.gz")[..])
        .read_to_end(&mut data)
        .unwrap();
    let vectors: Vec<Vectors> = serde_json::from_slice(&data).unwrap();
    assert!(!vectors.is_empty());
    let mut model = SrsModel::from_bytes(include_bytes!("sm118.weights.bin")).unwrap();
    model.leak_free_inputs = true;
    for user in &vectors {
        let mut states = ReviewStateMaps::default();
        for (index, row) in user.rows.iter().enumerate() {
            let input = vector_input(row);
            let heads = model.review(&row.features, states.state_ref(&input));
            let mut actual = vec![heads.retrievability.clamp(1e-5, 1.0 - 1e-5)];
            actual.extend(heads.button_probabilities);
            actual.push(predict_curve(&heads.curve, row.elapsed));
            let sweep = user.sweep.iter();
            actual.extend(sweep.map(|&elapsed| predict_curve(&heads.curve, elapsed)));
            assert_eq!(actual.len(), row.fp32.len());
            for (head, (actual, expected)) in actual.iter().zip(&row.fp32).enumerate() {
                assert!(
                    (actual - expected).abs() <= 1e-5,
                    "{} row {index} head {head}: {actual} != {expected}",
                    user.name
                );
            }
            if !row.skip {
                states.store(&input, heads.next_state);
            }
        }
    }
}
