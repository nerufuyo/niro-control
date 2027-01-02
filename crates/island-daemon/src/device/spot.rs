// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Finds "Momo Niro" in a device's microphone as it is said: a small network made for this name alone, which looks at the
//! last 1.6 s fifty times a second. It does not wait for quiet, so other talk, music or a film does not hide a call, and it
//! knows no other word. How it was made, and with which voices, is in `scripts/momo-niro`.

use std::collections::VecDeque;
use std::f32::consts::PI;
use std::sync::LazyLock;

/// 25 ms of sound every 10 ms, at 16 kHz.
const FRAME: usize = 400;
const HOP: usize = 160;
const FFT: usize = 512;
/// The bands a frame is heard in, from 100 to 7000 Hz.
const BANDS: usize = 40;
/// The network: this many numbers wide, and each layer looks this many of its steps (20 ms) back, four times.
const WIDE: usize = 64;
const BACK: [usize; 5] = [1, 2, 4, 8, 4];
const TAPS: usize = 5;
/// How fast a band's own level is followed (about 0.4 s): each band is heard against it, so a voice from afar looks like one
/// from close by, and a steady noise like none.
const FOLLOW: f32 = 0.025;

/// The trained numbers: the first layer, then each layer's look back and its mix, then the score.
static NET: LazyLock<Vec<f32>> = LazyLock::new(|| {
    include_bytes!("momo-niro.bin").as_chunks::<4>().0.iter().map(|bytes| f32::from_le_bytes(*bytes)).collect()
});

/// The parts of the sum that turns a frame into bands, made once.
struct Tables {
    window: [f32; FRAME],
    turns: Vec<(f32, f32)>,
    /// Each band's first bin and its weights from there.
    bands: Vec<(usize, Vec<f32>)>,
}

static TABLES: LazyLock<Tables> = LazyLock::new(|| {
    let mel = |f: f32| 2595.0 * (1.0 + f / 700.0).log10();
    let (low, high) = (mel(100.0), mel(7000.0));
    let edge = |i: usize| 700.0 * (10f32.powf((low + (high - low) * i as f32 / (BANDS + 1) as f32) / 2595.0) - 1.0);
    let bands = (0..BANDS)
        .map(|band| {
            let (from, top, to) = (edge(band), edge(band + 1), edge(band + 2));
            let weight = |bin: usize| {
                let f = bin as f32 * 16_000.0 / FFT as f32;
                ((f - from) / (top - from)).min((to - f) / (to - top)).max(0.0)
            };
            let first = (0..=FFT / 2).find(|bin| weight(*bin) > 0.0).unwrap_or(0);
            (first, (first..=FFT / 2).map(weight).take_while(|w| *w > 0.0).collect())
        })
        .collect();
    Tables {
        window: std::array::from_fn(|i| 0.5 - 0.5 * (2.0 * PI * i as f32 / FRAME as f32).cos()),
        turns: (0..FFT / 2).map(|i| (2.0 * PI * i as f32 / FFT as f32).sin_cos()).map(|(sin, cos)| (cos, -sin)).collect(),
        bands,
    }
});

/// The power in each band of one frame.
fn bands(frame: &[f32]) -> [f32; BANDS] {
    let tables = &*TABLES;
    let mut x = [(0f32, 0f32); FFT];
    for (i, sample) in frame.iter().enumerate() {
        x[i.reverse_bits() >> (usize::BITS - FFT.trailing_zeros())].0 = sample * tables.window[i];
    }
    let mut half = 1;
    while half < FFT {
        for start in (0..FFT).step_by(half * 2) {
            for i in 0..half {
                let (cos, sin) = tables.turns[i * (FFT / 2 / half)];
                let (a, b) = (x[start + i], x[start + i + half]);
                let b = (b.0 * cos - b.1 * sin, b.0 * sin + b.1 * cos);
                x[start + i] = (a.0 + b.0, a.1 + b.1);
                x[start + i + half] = (a.0 - b.0, a.1 - b.1);
            }
        }
        half *= 2;
    }
    std::array::from_fn(|band| {
        let (first, weights) = &tables.bands[band];
        weights.iter().zip(&x[*first..]).map(|(weight, bin)| weight * (bin.0 * bin.0 + bin.1 * bin.1)).sum()
    })
}

/// Listens on and on.
pub struct Spotter {
    samples: Vec<f32>,
    level: Option<[f32; BANDS]>,
    /// The last frames the first layer looks at, and what each layer saw before.
    frames: VecDeque<[f32; BANDS]>,
    past: [VecDeque<[f32; WIDE]>; BACK.len()],
    odd: bool,
}

impl Default for Spotter {
    fn default() -> Self {
        Self {
            samples: Vec::with_capacity(FRAME + 2 * HOP),
            level: None,
            frames: VecDeque::from([[0.0; BANDS]; TAPS]),
            past: BACK.map(|back| VecDeque::from(vec![[0.0; WIDE]; back * (TAPS - 1) + 1])),
            odd: false,
        }
    }
}

impl Spotter {
    /// Hears a piece of sound; the highest score in it, if it was long enough for one. Above 0 the name is likelier than not.
    pub fn push(&mut self, sound: &[i16]) -> Option<f32> {
        self.samples.extend(sound.iter().map(|sample| f32::from(*sample)));
        let mut best: Option<f32> = None;
        while self.samples.len() >= FRAME {
            let power = bands(&self.samples[..FRAME]);
            self.samples.drain(..HOP);
            let level = self.level.get_or_insert(power);
            self.frames.pop_front();
            self.frames.push_back(std::array::from_fn(|band| {
                level[band] += FOLLOW * (power[band] - level[band]);
                // As it was taught: in steps of 1/64, and never over 255 of them.
                let heard = (power[band] / (1000.0 + level[band]).powf(0.98) + 2.0).sqrt() - 2f32.sqrt();
                (heard * 64.0).clamp(0.0, 255.0).floor() / 64.0
            }));
            self.odd = !self.odd;
            if self.odd {
                let score = self.step();
                best = Some(best.map_or(score, |best| best.max(score)));
            }
        }
        best
    }

    /// One step of the network.
    fn step(&mut self) -> f32 {
        let mut net = NET.as_slice();
        let mut take = |count: usize| {
            let (taken, rest) = net.split_at(count);
            net = rest;
            taken
        };
        let (weights, bias) = (take(TAPS * BANDS * WIDE), take(WIDE));
        let mut x: [f32; WIDE] = std::array::from_fn(|out| bias[out]);
        for (frame, weights) in self.frames.iter().zip(weights.as_chunks::<{ BANDS * WIDE }>().0) {
            for (value, weights) in frame.iter().zip(weights.as_chunks::<WIDE>().0) {
                add(&mut x, *value, weights);
            }
        }
        x = x.map(|value| value.max(0.0));
        for (past, back) in self.past.iter_mut().zip(BACK) {
            past.pop_front();
            past.push_back(x);
            let (look, weights, bias) = (take(TAPS * WIDE), take(WIDE * WIDE), take(WIDE));
            let seen: [f32; WIDE] = std::array::from_fn(|i| (0..TAPS).map(|tap| past[tap * back][i] * look[tap * WIDE + i]).sum());
            let mut mixed: [f32; WIDE] = std::array::from_fn(|out| bias[out]);
            for (value, weights) in seen.iter().zip(weights.as_chunks::<WIDE>().0) {
                add(&mut mixed, *value, weights);
            }
            for (x, mixed) in x.iter_mut().zip(mixed) {
                *x += mixed.max(0.0);
            }
        }
        let (weights, bias) = (take(WIDE), take(1));
        x.iter().zip(weights).map(|(x, weight)| x * weight).sum::<f32>() + bias[0]
    }
}

/// Adds `value` times a row of weights.
fn add(sum: &mut [f32; WIDE], value: f32, weights: &[f32; WIDE]) {
    for (sum, weight) in sum.iter_mut().zip(weights) {
        *sum += value * weight;
    }
}
