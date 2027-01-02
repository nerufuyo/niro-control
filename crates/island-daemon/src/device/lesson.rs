// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! The user's own "Momo Niro", said ten times close to a device and ten times from a metre away, to see what its microphone
//! makes of it. The user asks for it (`island-daemon --momo record`), and then nothing is recorded until they hold VOL− on
//! the device itself. Only the twenty clips are kept, in a folder nobody else can read, and `--momo forget` deletes them.

use std::collections::VecDeque;
use std::io::Write;
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{Context, bail};
use futures_util::StreamExt;
use log::warn;
use serde_json::{Value, json};

use super::proto::Face;
use super::spot::Spotter;
use super::wake::{CALLED, FRAME, LOUD, Room};

/// Where the clips are, in Island's data folder.
pub const FOLDER: &str = "momo-niro";
/// How long the user has to hold the button after asking.
pub const ARMED: Duration = Duration::from_secs(120);
/// The clips of each half, and the two halves as the files are named.
const EACH: usize = 10;
const PLACES: [&str; 2] = ["near", "far"];
/// Three times nothing, or nothing like it, and the lesson ends.
const MISSES: usize = 3;
/// In frames of 20 ms: how long the room is listened to, waited for, the count shown, the smile, and the walk to a metre away.
const LOOK: usize = 50;
const WAIT: usize = 3000;
const COUNT: usize = 60;
const SMILE: usize = 30;
const WALK: usize = 500;
/// A clip: 0.3 s before the voice, at least 0.25 s and at most 2.5 s of it, 0.5 s of quiet after; it starts within 5 s.
const BEFORE: usize = 15;
const VOICED: usize = 12;
const LONGEST: usize = 125;
const QUIET: usize = 25;
const START: usize = 250;

/// What the lesson wants: a face or words on the device, and a line for the terminal.
#[derive(Debug, PartialEq)]
pub enum Step {
    Face(Face),
    Words(String),
    Report(Value),
    Over,
}

enum Phase {
    /// The room must be quiet first.
    Room { frames: usize, told: bool },
    /// Something is shown for this many frames.
    Show(usize, Next),
    /// "Say it now."
    Say(Clip),
}

#[derive(Clone, Copy, PartialEq)]
enum Next {
    Count,
    Say,
}

#[derive(Default)]
struct Clip {
    before: VecDeque<Vec<i16>>,
    sound: Vec<i16>,
    frames: usize,
    voiced: usize,
    quiet: usize,
    best: Option<f32>,
    power: f32,
}

pub struct Lesson {
    folder: PathBuf,
    rest: Vec<i16>,
    room: Room,
    /// The room as it was before the first clip.
    quiet: f32,
    spotter: Spotter,
    phase: Phase,
    at: usize,
    misses: usize,
}

impl Lesson {
    pub fn new(folder: PathBuf) -> Self {
        Self {
            folder,
            rest: Vec::new(),
            room: Room::default(),
            quiet: 0.0,
            spotter: Spotter::default(),
            phase: Phase::Room { frames: 0, told: false },
            at: 0,
            misses: 0,
        }
    }

    /// Hears a piece of the microphone; what to show for it.
    pub fn push(&mut self, samples: &[i16]) -> Vec<Step> {
        self.rest.extend_from_slice(samples);
        let mut steps = Vec::new();
        while self.rest.len() >= FRAME && steps.last() != Some(&Step::Over) {
            let frame: Vec<i16> = self.rest.drain(..FRAME).collect();
            self.frame(frame, &mut steps);
        }
        steps
    }

    fn frame(&mut self, frame: Vec<i16>, steps: &mut Vec<Step>) {
        let level = self.room.hear(&frame);
        let score = self.spotter.push(&frame);
        match &mut self.phase {
            Phase::Room { frames, told } => {
                *frames += 1;
                if !frames.is_multiple_of(LOOK) {
                    return;
                }
                if self.room.level() <= LOUD {
                    self.quiet = self.room.level();
                    steps.push(Step::Report(json!({"ready": true, "room": self.quiet.round()})));
                    self.show(Next::Count, steps);
                } else if *frames >= WAIT {
                    steps.extend([Step::Report(json!({"stopped": "it stayed too loud here"})), Step::Over]);
                } else if !*told {
                    *told = true;
                    steps.push(Step::Words("Too loud here. Pause what is playing.".into()));
                    steps.push(Step::Report(json!({"loud": self.room.level().round()})));
                }
            }
            Phase::Show(left, next) => {
                *left = left.saturating_sub(1);
                if *left > 0 {
                    return;
                }
                if *next == Next::Count {
                    self.show(Next::Say, steps);
                } else {
                    steps.push(Step::Face(Face::Listening));
                    self.phase = Phase::Say(Clip::default());
                }
            }
            Phase::Say(clip) => {
                clip.frames += 1;
                clip.best = [clip.best, score].into_iter().flatten().reduce(f32::max);
                let loud = level > (self.quiet * 1.6).max(50.0);
                if clip.sound.is_empty() && !loud {
                    clip.before.push_back(frame);
                    if clip.before.len() > BEFORE {
                        clip.before.pop_front();
                    }
                    if clip.frames >= START {
                        self.missed("nothing was heard", steps);
                    }
                    return;
                }
                clip.sound.extend(clip.before.drain(..).flatten());
                clip.sound.extend(frame);
                if loud {
                    clip.voiced += 1;
                    clip.quiet = 0;
                    clip.power += level * level;
                } else {
                    clip.quiet += 1;
                }
                if clip.quiet >= QUIET && clip.voiced < VOICED {
                    // A click: still waiting.
                    *clip = Clip { frames: clip.frames, ..Clip::default() };
                } else if clip.quiet >= QUIET {
                    self.keep(steps);
                } else if clip.sound.len() > (BEFORE + LONGEST + QUIET) * FRAME {
                    self.missed("that was longer than the name", steps);
                }
            }
        }
    }

    /// Shows what comes next: first a smile or a word about a miss stays a moment, then the count, then it listens.
    fn show(&mut self, next: Next, steps: &mut Vec<Step>) {
        if next == Next::Count {
            self.phase = Phase::Show(SMILE, Next::Count);
            return;
        }
        let (place, number) = (self.at / EACH, self.at % EACH + 1);
        let walk = place == 1 && number == 1 && self.misses == 0;
        let place = ["Close by", "From 1 metre"][place];
        steps.push(Step::Words(if walk { "Now go 1 metre away. It goes on in 10 seconds.".into() } else { format!("{number} of {EACH}. {place}: Momo Niro") }));
        if walk {
            steps.push(Step::Report(json!({"walk": 10})));
        }
        self.phase = Phase::Show(if walk { WALK } else { COUNT }, Next::Say);
    }

    fn missed(&mut self, why: &str, steps: &mut Vec<Step>) {
        self.misses += 1;
        steps.push(Step::Face(Face::Curious));
        steps.push(Step::Report(json!({"missed": why})));
        if self.misses >= MISSES {
            steps.extend([Step::Report(json!({"stopped": "three times nothing like it"})), Step::Over]);
        }
        self.show(Next::Count, steps);
    }

    fn keep(&mut self, steps: &mut Vec<Step>) {
        let Phase::Say(clip) = std::mem::replace(&mut self.phase, Phase::Show(1, Next::Count)) else { return };
        let (place, number) = (PLACES[self.at / EACH], self.at % EACH + 1);
        if let Err(err) = save(&self.folder, &format!("{place}-{number:02}.wav"), &clip.sound) {
            warn!("could not keep a clip: {err}");
            steps.extend([Step::Report(json!({"stopped": format!("the clip could not be kept: {err}")})), Step::Over]);
            return;
        }
        let score = clip.best.unwrap_or(f32::MIN);
        steps.push(Step::Face(Face::Happy));
        steps.push(Step::Report(json!({
            "place": place,
            "number": number,
            "of": EACH,
            "seconds": clip.voiced as f32 * 0.02,
            "level": (clip.power / clip.voiced as f32).sqrt().round(),
            "score": score,
            "called": score >= CALLED,
        })));
        (self.at, self.misses) = (self.at + 1, 0);
        if self.at == EACH * PLACES.len() {
            steps.extend([Step::Words("Done. Thank you!".into()), Step::Report(json!({"done": true})), Step::Over]);
        }
        self.show(Next::Count, steps);
    }
}

/// One clip, as a WAV file for the user alone.
fn save(folder: &Path, name: &str, sound: &[i16]) -> std::io::Result<()> {
    std::fs::DirBuilder::new().recursive(true).mode(0o700).create(folder)?;
    let size = (sound.len() * 2) as u32;
    let mut bytes = Vec::with_capacity(44 + sound.len() * 2);
    for part in [&b"RIFF"[..], &(36 + size).to_le_bytes(), b"WAVEfmt ", &16u32.to_le_bytes(), &1u16.to_le_bytes(), &1u16.to_le_bytes()] {
        bytes.extend_from_slice(part);
    }
    for part in [&16_000u32.to_le_bytes()[..], &32_000u32.to_le_bytes(), &2u16.to_le_bytes(), &16u16.to_le_bytes(), b"data", &size.to_le_bytes()] {
        bytes.extend_from_slice(part);
    }
    bytes.extend(sound.iter().flat_map(|sample| sample.to_le_bytes()));
    let mut file = std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(folder.join(name))?;
    file.write_all(&bytes)
}

/// `island-daemon --momo record | check | forget`, for the user in a terminal.
pub async fn command(what: Option<&str>) -> anyhow::Result<()> {
    let folder = crate::store::data_dir().join(FOLDER);
    match what {
        Some("record") => record(&folder).await,
        Some("check") => check(&folder),
        Some("forget") => {
            match std::fs::remove_dir_all(&folder) {
                Err(err) if err.kind() != std::io::ErrorKind::NotFound => return Err(err).context(format!("could not delete {}", folder.display())),
                _ => println!("Your clips are deleted: {} is gone.", folder.display()),
            }
            Ok(())
        }
        _ => bail!("--momo needs record, check or forget"),
    }
}

/// How the detector hears the clips that are kept, in numbers.
fn check(folder: &Path) -> anyhow::Result<()> {
    let mut files: Vec<PathBuf> = std::fs::read_dir(folder).context("there are no clips yet")?.flatten().map(|entry| entry.path()).filter(|path| path.extension().is_some_and(|ext| ext == "wav")).collect();
    files.sort();
    let mut called = 0;
    for file in &files {
        let bytes = std::fs::read(file)?;
        let sound: Vec<i16> = bytes.get(44..).unwrap_or_default().as_chunks::<2>().0.iter().map(|pair| i16::from_le_bytes(*pair)).collect();
        let score = score(&sound);
        called += usize::from(score >= CALLED);
        println!("{}  {:.1} s  score {score:5.1}  {}", file.file_stem().unwrap_or_default().to_string_lossy(), sound.len() as f32 / 16_000.0, if score >= CALLED { "heard" } else { "NOT heard" });
    }
    println!("{called} of {} heard (a call is {CALLED} or more).", files.len());
    Ok(())
}

/// The best score of a clip, with a second of its own first sound before it and quiet after.
fn score(sound: &[i16]) -> f32 {
    let mut spotter = Spotter::default();
    let edge = &sound[..sound.len().min(BEFORE * FRAME / 2)];
    let around: Vec<i16> = edge.iter().copied().cycle().take(if edge.is_empty() { 0 } else { 16_000 }).collect();
    [&around[..], sound, &around[..]].iter().filter_map(|part| spotter.push(part)).fold(f32::MIN, f32::max)
}

/// Asks the running daemon for a lesson and tells how it goes.
async fn record(folder: &Path) -> anyhow::Result<()> {
    let bus = zbus::Connection::session().await?;
    let daemon = zbus::Proxy::new(&bus, crate::BUS_NAME, crate::OBJECT_PATH, "org.niro.island.Devices1").await?;
    let mut lines = daemon.receive_signal("Lesson").await?;
    daemon.call_method("StartLesson", &()).await.context("the lesson cannot start")?;
    println!("You will say \"Momo Niro\" 10 times close to the board (10 to 20 cm) and 10 times from 1 metre away.");
    println!("The clips stay on this computer, in {}. Delete them with: --momo forget", folder.display());
    println!("\nPause music and films. Then HOLD VOL− ON THE BOARD for a second. Nothing is recorded before that.");
    let asked = tokio::time::Instant::now();
    let mut begun = false;
    loop {
        let line = tokio::select! {
            line = lines.next() => line,
            () = tokio::time::sleep_until(asked + ARMED), if !begun => bail!("VOL− was not held for two minutes, so nothing was recorded. Run this again to start."),
            _ = tokio::signal::ctrl_c() => {
                daemon.call_method("StopLesson", &()).await?;
                println!("\nStopped. What was said so far is kept; --momo forget deletes it.");
                return Ok(());
            }
        };
        let Some(line) = line else { bail!("the daemon is gone") };
        begun = true;
        let line: Value = serde_json::from_str(line.body().deserialize::<&str>()?)?;
        if let Some(level) = line.get("loud") {
            println!("It is too loud here (level {level}, at most {LOUD}). Pause what is playing; it goes on by itself.");
        } else if line.get("ready").is_some() {
            println!("\nClose to the board, 10 to 20 cm. Say \"Momo Niro\" each time it listens:");
        } else if line.get("walk").is_some() {
            println!("\nNow go 1 metre away. It goes on in 10 seconds:");
        } else if let Some(why) = line.get("missed").and_then(Value::as_str) {
            println!("  again: {why}");
        } else if let Some(number) = line.get("number") {
            println!("  {number:>2} of {EACH}   {}   score {:.1}, level {}", if line["called"] == true { "heard    " } else { "NOT heard" }, line["score"].as_f64().unwrap_or_default(), line["level"]);
        } else if let Some(why) = line.get("stopped").and_then(Value::as_str) {
            bail!("it stopped: {why}");
        } else if line.get("done").is_some() {
            println!("\nDone. Thank you!");
            return Ok(());
        }
    }
}

#[cfg(test)]
mod tests {
    use std::os::unix::fs::PermissionsExt;

    use super::*;

    fn sound(frames: usize, level: f32) -> Vec<i16> {
        (0..frames * FRAME).map(|i| ((i as f32 * 0.3).sin() * level * 1.414) as i16).collect()
    }

    /// Hears `level` until a step is `wanted`, for at most half a minute.
    fn until(lesson: &mut Lesson, level: f32, wanted: impl Fn(&Step) -> bool) -> Vec<Step> {
        let mut all = Vec::new();
        for _ in 0..1500 {
            let steps = lesson.push(&sound(1, level));
            let found = steps.iter().any(&wanted);
            all.extend(steps);
            if found {
                return all;
            }
        }
        panic!("it never came: {all:?}");
    }

    fn report(key: &'static str) -> impl Fn(&Step) -> bool {
        move |step| matches!(step, Step::Report(report) if report.get(key).is_some())
    }

    #[test]
    fn twenty_clips_are_kept_for_the_user_alone() {
        let folder = std::env::temp_dir().join(format!("niro-lesson-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&folder);
        let mut lesson = Lesson::new(folder.clone());
        // Something plays: nothing begins until it is quiet.
        until(&mut lesson, 400.0, report("loud"));
        until(&mut lesson, 10.0, report("ready"));
        for clip in 0..20 {
            let shown = until(&mut lesson, 10.0, |step| *step == Step::Face(Face::Listening));
            assert_eq!(shown.iter().any(report("walk")), clip == 10, "{shown:?}");
            // A moment to draw breath, then the name.
            assert!(lesson.push(&sound(20, 10.0)).is_empty());
            assert!(lesson.push(&sound(30, 300.0)).is_empty());
            let kept = until(&mut lesson, 10.0, report("number"));
            assert_eq!(kept[0], Step::Face(Face::Happy));
            assert_eq!(kept.last() == Some(&Step::Over), clip == 19);
        }
        let files: Vec<_> = std::fs::read_dir(&folder).unwrap().flatten().collect();
        assert_eq!(files.len(), 20);
        assert_eq!(std::fs::metadata(&folder).unwrap().permissions().mode() & 0o777, 0o700);
        for file in files {
            assert_eq!(file.metadata().unwrap().permissions().mode() & 0o777, 0o600);
            // 0.6 s of voice, 0.3 s before it and 0.5 s after, and nothing else of the room.
            assert_eq!(file.metadata().unwrap().len() as usize, 44 + 2 * FRAME * (BEFORE + 30 + QUIET));
        }
        std::fs::remove_dir_all(&folder).unwrap();
    }

    #[test]
    fn it_ends_by_itself_when_nobody_speaks_and_keeps_nothing() {
        let folder = std::env::temp_dir().join(format!("niro-no-lesson-{}", std::process::id()));
        let mut lesson = Lesson::new(folder.clone());
        let steps = until(&mut lesson, 10.0, |step| *step == Step::Over);
        assert_eq!(steps.iter().filter(|step| report("missed")(step)).count(), MISSES);
        assert!(!folder.exists());
    }
}
