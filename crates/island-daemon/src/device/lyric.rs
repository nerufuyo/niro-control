// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! The words of the song that plays, for a Niro Device: the line being sung with the ones around it, sent as each comes, so the
//! device needs neither the song nor its clock.

use std::time::Duration;

use island_core::lrc::LyricLine;
use serde::{Deserialize, Serialize};

use super::info::{MOST, read};
use crate::media::MediaService;

/// As many as fit on the screen when they are short.
const BEFORE: usize = 2;
const AFTER: usize = 3;
/// The longest line, in bytes (the buffers of `lyric_t` in the firmware's `screen.h`).
const TEXT: usize = 120;
/// Stands for a line without words: the singing pauses.
const PAUSE: &str = "…";
/// Sent this much ahead: the way over Wi-Fi (about 0.1 s), and the glide into its place.
const EARLY_US: i64 = 350_000;
/// Looked at again at least this often: a pause or a seek comes unannounced.
const LOOK: Duration = Duration::from_secs(1);
/// And no sooner than this.
const REST: Duration = Duration::from_millis(50);

/// No lines: nothing to sing along to.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Lyric {
    pub lines: Vec<String>,
    /// Which of them is sung now.
    at: usize,
}

/// What is sung now, and how long until the next look at it.
pub async fn look(bus: &zbus::Connection) -> (Lyric, Duration) {
    read(bus, |media: &MediaService| {
        let lines = media.synced_lines();
        if lines.is_empty() || !writable(lines) {
            return (Lyric::default(), LOOK);
        }
        media.reread();
        let (song, at_us) = media.playing();
        let (lyric, left_ms) = around(lines, (at_us + EARLY_US) / 1000);
        let wait = left_ms.map_or(LOOK, |ms| Duration::from_secs_f64(ms as f64 / 1000.0 / song.rate.max(0.1)));
        (lyric, wait.clamp(REST, LOOK))
    })
    .await
    .unwrap_or((Lyric::default(), LOOK))
}

/// The line sung at `at_ms` among its neighbours, and how long until the next one.
fn around(lines: &[LyricLine], at_ms: i64) -> (Lyric, Option<i64>) {
    let next = lines.partition_point(|line| line.time_ms <= at_ms);
    let with_words = |line: &LyricLine| Some(words(&line.text)).filter(|text| !text.is_empty());
    let now = next.saturating_sub(1);
    let mut all: Vec<_> = lines[..now].iter().rev().filter_map(with_words).take(BEFORE).collect();
    all.reverse();
    let at = all.len();
    all.push(lines[now..next].first().and_then(with_words).unwrap_or_else(|| PAUSE.into()));
    all.extend(lines[next..].iter().filter_map(with_words).take(AFTER));
    let mut lyric = Lyric { lines: all, at };
    // Quotes grow in JSON: what is over goes from the end, which is the farthest from being sung.
    while serde_json::to_vec(&super::proto::ToDevice::Lyric(lyric.clone())).is_ok_and(|json| json.len() > MOST) {
        lyric.lines.pop();
    }
    (lyric, lines.get(next).map(|line| line.time_ms - at_ms))
}

/// A line on one row, cut to size; empty when it has no words (a pause, or only a note sign).
fn words(text: &str) -> String {
    if !text.contains(char::is_alphanumeric) {
        return String::new();
    }
    let line = text.split_whitespace().collect::<Vec<_>>().join(" ").replace(char::is_control, "");
    line[..line.floor_char_boundary(TEXT)].to_owned()
}

/// Whether the device has the letters: its font is Latin, and leaves out what it lacks. A stray one does not matter.
fn writable(lines: &[LyricLine]) -> bool {
    let letters = lines.iter().flat_map(|line| line.text.chars()).filter(|c| c.is_alphabetic());
    let (all, missing) = letters.fold((0, 0), |(all, missing), c| (all + 1, missing + usize::from(c > '\u{ff}')));
    missing * 20 <= all
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::device::proto::ToDevice;

    fn song(lines: &[(i64, &str)]) -> Vec<LyricLine> {
        lines.iter().map(|(time_ms, text)| LyricLine { time_ms: *time_ms, text: (*text).into() }).collect()
    }

    #[test]
    fn the_line_sung_comes_with_those_around_it() {
        let song = song(&[(5_000, "One"), (7_000, "Two"), (9_000, ""), (12_000, "Three"), (14_000, "Four"), (16_000, "Five"), (18_000, "♪")]);
        let at = |ms| {
            let (lyric, left) = around(&song, ms);
            (lyric.lines.join("|"), lyric.at, left)
        };
        // Before the first line, at it, in a pause (which is no neighbour), and after the last.
        assert_eq!(at(0), ("…|One|Two|Three".into(), 0, Some(5_000)));
        assert_eq!(at(5_000), ("One|Two|Three|Four".into(), 0, Some(2_000)));
        assert_eq!(at(8_999), ("One|Two|Three|Four|Five".into(), 1, Some(1)));
        assert_eq!(at(10_000), ("One|Two|…|Three|Four|Five".into(), 2, Some(2_000)));
        assert_eq!(at(17_000), ("Three|Four|Five".into(), 2, Some(1_000)));
        assert_eq!(at(60_000), ("Four|Five|…".into(), 2, None));
    }

    #[tokio::test]
    async fn each_line_comes_just_before_it_is_sung() {
        let Some(bus) = crate::caller::test_bus::Bus::start() else {
            eprintln!("no dbus-daemon: skipped");
            return;
        };
        let bus = bus.connect().await;
        assert_eq!(look(&bus).await, (Lyric::default(), LOOK));
        let sung_at = [600, 1_000, 2_600];
        let began = tokio::time::Instant::now();
        bus.object_server().at(crate::OBJECT_PATH, MediaService::singing(song(&sung_at.map(|ms| (ms, "La la"))))).await.unwrap();
        let mut came = Vec::new();
        while came.len() < sung_at.len() {
            let (lyric, wait) = look(&bus).await;
            // Each has one more line behind it.
            if lyric.lines[lyric.at] != PAUSE && lyric.at == came.len() {
                came.push(began.elapsed().as_millis() as i64);
            }
            assert!(began.elapsed() < Duration::from_secs(5), "{came:?}");
            tokio::time::sleep(wait).await;
        }
        for (at, came) in sung_at.iter().zip(&came) {
            assert!((at - EARLY_US / 1000 - 10..*at).contains(came), "sung at {at} ms, came at {came} ms");
        }
    }

    #[test]
    fn a_message_always_fits_the_device() {
        let worst = "\"\\é\u{1} ".repeat(60);
        let (lyric, _) = around(&song(&[(0, &worst), (1, &worst), (2, &worst), (3, &worst), (4, &worst), (5, &worst)]), 2);
        assert!(lyric.lines.len() > lyric.at && lyric.lines.iter().all(|line| line.len() <= TEXT && !line.is_empty()));
        let json = serde_json::to_string(&ToDevice::Lyric(lyric)).unwrap();
        assert!(json.len() <= MOST && json.starts_with(r#"{"t":"lyric","lines":["#), "{} {json}", json.len());
        assert_eq!(serde_json::to_string(&ToDevice::Lyric(Lyric::default())).unwrap(), r#"{"t":"lyric","lines":[],"at":0}"#);
    }

    #[test]
    fn a_song_in_letters_the_device_lacks_is_left_out() {
        assert!(writable(&song(&[(0, "Où est la plage, señor?"), (1, "♪")])));
        // A stray look-alike letter in an English song.
        assert!(writable(&song(&[(0, "There is a hous\u{435} in New Orleans they call the Rising Sun")])));
        assert!(!writable(&song(&[(0, "夜の歌"), (1, "oh yeah")])));
    }
}
