// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! A device that waits for "Momo Niro" sends its microphone, and here it is listened to as it comes. Once the name is said,
//! what follows is cut out as a question and goes the way of one asked by button. Nothing is kept: the last 0.2 s, and the
//! question until it is words.

use std::collections::VecDeque;
use std::time::Instant;

use log::debug;

use super::spot::Spotter;

/// 20 ms of 16 kHz audio.
pub const FRAME: usize = 320;
/// The score that is a call, and the one that was close to it (see `scripts/momo-niro` for what they let through).
pub const CALLED: f32 = 4.0;
const ALMOST: f32 = 2.5;
/// Nothing is a second call for this long after one (2 s).
const AGAIN: usize = 100;
/// What was almost the name may still become it for this long (0.3 s).
const SURE: usize = 15;
/// How long it looks puzzled by what was almost the name (1.5 s).
const PUZZLED: usize = 75;
/// Sound kept from before the call (0.2 s): a question in the same breath starts at once.
const KEPT: usize = 10;
/// The question: it must start within 6 s, has at least 0.3 s of voice, ends with 0.8 s of quiet and is at most 10 s.
const START: usize = 300;
const VOICED: usize = 15;
const HANG: usize = 40;
const LONGEST: usize = 500;
/// The least a voice is, whatever the room's own level, and how far above that level it must be.
const VOICE: f32 = 50.0;
const ABOVE: f32 = 1.6;
/// A room at this level has something playing in it, which a question does not stand out from.
pub const LOUD: f32 = 150.0;
/// The room's level is the middle one of this many half seconds: a name said now does not move it.
const HALVES: usize = 9;
const HALF: usize = 25;
/// How often the log is told how the microphone does (a minute).
const MINUTE: usize = 3000;

/// What the sound came to.
#[derive(Debug, PartialEq)]
pub enum Said {
    /// The name was said.
    Called,
    /// Something was close to the name.
    Almost,
    /// That was a while ago.
    Calm,
    /// What was said after the name.
    Question(Vec<i16>),
    /// Nothing was, or not so that it stood out from a loud room.
    Nothing { loud: bool },
}

/// The question being said.
#[derive(Default)]
struct Question {
    sound: Vec<i16>,
    gate: f32,
    frames: usize,
    voiced: usize,
    quiet: usize,
}

/// How the microphone did, for the log: numbers only.
struct Health {
    since: Instant,
    frames: usize,
    clipped: usize,
    sum: i64,
    top: u16,
    best: f32,
}

impl Default for Health {
    fn default() -> Self {
        Self { since: Instant::now(), frames: 0, clipped: 0, sum: 0, top: 0, best: f32::MIN }
    }
}

#[derive(Default)]
pub struct Listener {
    rest: Vec<i16>,
    spotter: Spotter,
    room: Room,
    kept: VecDeque<Vec<i16>>,
    question: Option<Question>,
    /// The highest score of something that is almost the name, and for how long it has been over.
    close: Option<(f32, usize)>,
    deaf: usize,
    puzzled: usize,
    health: Health,
}

impl Listener {
    /// Hears a piece of the microphone; what it came to, if anything.
    pub fn push(&mut self, samples: &[i16]) -> Option<Said> {
        self.rest.extend_from_slice(samples);
        let mut said = None;
        while self.rest.len() >= FRAME {
            let frame: Vec<i16> = self.rest.drain(..FRAME).collect();
            said = self.frame(frame).or(said);
        }
        said
    }

    fn frame(&mut self, frame: Vec<i16>) -> Option<Said> {
        let level = self.room.hear(&frame);
        let score = self.spotter.push(&frame).unwrap_or(f32::MIN);
        self.health(&frame, score);
        let mut heard = self.name(score, level);
        if heard == Some(Said::Called) {
            let sound = self.kept.iter().flatten().copied().collect();
            self.question = Some(Question { sound, gate: (self.room.level() * ABOVE).max(VOICE), ..Question::default() });
        }
        if let Some(question) = &mut self.question {
            question.sound.extend_from_slice(&frame);
            question.frames += 1;
            if level > question.gate {
                question.voiced += 1;
                question.quiet = 0;
            } else {
                question.quiet += 1;
            }
            let said = question.voiced >= VOICED;
            if (said && question.quiet >= HANG) || question.frames >= if said { LONGEST } else { START } {
                let question = self.question.take().unwrap_or_default();
                let seconds = question.sound.len() as f32 / 16_000.0;
                debug!("after the name: {seconds:.1} s, {:.1} s of it above {:.0}", question.voiced as f32 * 0.02, question.gate);
                heard = Some(if said { Said::Question(question.sound) } else { Said::Nothing { loud: question.gate > LOUD * ABOVE } });
            }
        }
        self.kept.push_back(frame);
        if self.kept.len() > KEPT {
            self.kept.pop_front();
        }
        heard
    }

    /// Whether this score is the name, or was close to it.
    fn name(&mut self, score: f32, level: f32) -> Option<Said> {
        self.deaf = self.deaf.saturating_sub(1);
        if self.deaf > 0 || self.question.is_some() {
            return None;
        }
        if score >= CALLED {
            debug!("the name was said: score {score:.1}, level {level:.0}, room {:.0}", self.room.level());
            (self.deaf, self.close, self.puzzled) = (AGAIN, None, 0);
            return Some(Said::Called);
        }
        if score >= ALMOST {
            self.close = Some((self.close.map_or(score, |(close, _)| close.max(score)), 0));
        } else if let Some((close, over)) = &mut self.close {
            *over += 1;
            if *over == SURE {
                debug!("almost the name: score {close:.1} of {CALLED}, level {level:.0}, room {:.0}", self.room.level());
                (self.close, self.puzzled) = (None, PUZZLED);
                return Some(Said::Almost);
            }
        }
        if self.puzzled > 0 {
            self.puzzled -= 1;
            return (self.puzzled == 0).then_some(Said::Calm);
        }
        None
    }

    fn health(&mut self, frame: &[i16], score: f32) {
        let health = &mut self.health;
        health.frames += 1;
        health.best = health.best.max(score);
        for sample in frame {
            health.sum += i64::from(*sample);
            health.top = health.top.max(sample.unsigned_abs());
            health.clipped += usize::from(sample.unsigned_abs() >= 32_767);
        }
        if health.frames >= MINUTE {
            debug!(
                "the microphone: {} s of sound in {:.1} s, {} samples at the limit, top {}, middle {}, room {:.0}, best score {:.1}",
                health.frames / 50,
                health.since.elapsed().as_secs_f32(),
                health.clipped,
                health.top,
                health.sum / (health.frames * FRAME) as i64,
                self.room.level(),
                health.best,
            );
            *health = Health::default();
        }
    }
}

/// How loud the room is without what lies below 300 Hz (a second-order Butterworth high-pass at 16 kHz): a fan's rumble and a
/// microphone whose samples sit to one side are not speech, and come and go.
#[derive(Default)]
pub struct Room {
    high: (f32, f32),
    halves: VecDeque<f32>,
    half: (f32, usize),
}

impl Room {
    /// The level (RMS) of one frame.
    pub fn hear(&mut self, samples: &[i16]) -> f32 {
        let mut power = 0.0;
        for x in samples.iter().map(|s| f32::from(*s)) {
            let y = 0.920_068 * x + self.high.0;
            self.high.0 = -1.840_136 * x + 1.833_738 * y + self.high.1;
            self.high.1 = 0.920_068 * x - 0.846_534 * y;
            power += y * y;
        }
        let level = (power / samples.len() as f32).sqrt();
        self.half = (self.half.0 + level, self.half.1 + 1);
        if self.half.1 == HALF {
            self.halves.push_back(self.half.0 / HALF as f32);
            self.half = (0.0, 0);
            if self.halves.len() > HALVES {
                self.halves.pop_front();
            }
        }
        level
    }

    /// The room's own level, lately.
    pub fn level(&self) -> f32 {
        let mut halves: Vec<f32> = self.halves.iter().copied().collect();
        halves.sort_by(f32::total_cmp);
        halves.get(halves.len() / 2).copied().unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// "Momo Niro" by a made voice that is free to use (Piper's `ro_RO-mihai`, CC0).
    fn name() -> Vec<f32> {
        include_bytes!("momo-niro.s16").as_chunks::<2>().0.iter().map(|pair| f32::from(i16::from_le_bytes(*pair))).collect()
    }

    fn at_level(sound: &[f32], level: f32) -> Vec<f32> {
        let own = (sound.iter().map(|x| x * x).sum::<f32>() / sound.len() as f32).sqrt();
        sound.iter().map(|x| x * level / own).collect()
    }

    /// A chord that swells and fades, for so many seconds.
    fn music(seconds: f32) -> Vec<f32> {
        let sample = |i: usize| {
            let t = i as f32 / 16_000.0;
            let tone = |f: f32| (2.0 * std::f32::consts::PI * f * t).sin();
            (tone(220.0) + tone(277.2) + tone(329.6) + 0.5 * tone(880.0)) * (1.0 + 0.5 * tone(1.5))
        };
        (0..(seconds * 16_000.0) as usize).map(sample).collect()
    }

    /// A room with a listener in it: hears sounds one after another, over its own hiss and whatever plays.
    struct Heard {
        listener: Listener,
        seed: u32,
        playing: Vec<f32>,
        at: usize,
        said: Vec<Said>,
    }

    impl Heard {
        fn new(playing: Vec<f32>) -> Self {
            Self { listener: Listener::default(), seed: 1, playing, at: 0, said: Vec::new() }.then(&[0.0; 3 * 16_000])
        }

        fn then(mut self, sound: &[f32]) -> Self {
            for part in sound.chunks(FRAME) {
                let mut samples = Vec::with_capacity(FRAME);
                for x in part {
                    self.seed = self.seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                    let hiss = ((self.seed >> 16) as f32 / 65_536.0 - 0.5) * 60.0;
                    let playing = if self.playing.is_empty() { 0.0 } else { self.playing[self.at % self.playing.len()] };
                    self.at += 1;
                    samples.push((x + hiss + playing) as i16);
                }
                self.said.extend(self.listener.push(&samples));
            }
            self
        }

        fn quiet(self, seconds: f32) -> Self {
            self.then(&vec![0.0; (seconds * 16_000.0) as usize])
        }
    }

    #[test]
    fn a_call_from_a_metre_away_is_heard_and_what_follows_is_the_question() {
        let heard = Heard::new(Vec::new()).then(&at_level(&name(), 165.0)).quiet(0.5).then(&at_level(&music(1.5), 165.0)).quiet(1.0);
        let [Said::Called, Said::Question(question)] = &heard.said[..] else { panic!("{:?}", heard.said.len()) };
        // The 1.5 s, the pauses around them, and no more than a moment of the name.
        let seconds = question.len() as f32 / 16_000.0;
        assert!((2.6..3.4).contains(&seconds), "{seconds}");
    }

    #[test]
    fn a_call_is_heard_while_something_plays_without_a_pause() {
        let heard = Heard::new(at_level(&music(2.0), 150.0)).then(&at_level(&name(), 550.0)).quiet(1.0);
        assert_eq!(heard.said, [Said::Called]);
    }

    #[test]
    fn a_call_with_nothing_after_it_ends_by_itself() {
        let heard = Heard::new(Vec::new()).then(&at_level(&name(), 330.0)).quiet(7.0);
        assert_eq!(heard.said, [Said::Called, Said::Nothing { loud: false }]);
    }

    #[test]
    fn half_the_name_or_the_name_backwards_is_no_call() {
        let name = at_level(&name(), 330.0);
        let backwards: Vec<f32> = name.iter().rev().copied().collect();
        let (momo, niro) = name.split_at(name.len() / 2);
        let heard = Heard::new(Vec::new()).then(momo).quiet(2.5).then(niro).quiet(2.5).then(&backwards).quiet(2.5).then(momo).then(momo).quiet(2.5);
        assert!(!heard.said.contains(&Said::Called), "{:?}", heard.said);
    }
}
