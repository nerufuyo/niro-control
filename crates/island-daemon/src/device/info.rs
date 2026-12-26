// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! What a Niro Device's own pages show: the time, what comes next, the AI limits, the music and the focus timer, all from what
//! the daemon already holds. Sent whole every few seconds; every time in it is counted from the moment it is sent, so the
//! device needs no clock of its own.

use std::time::Duration;

use chrono::{DateTime, Local, NaiveDateTime, NaiveTime};
use island_core::pomodoro::Phase;
use serde::{Deserialize, Serialize};
use zbus::object_server::Interface;

use crate::calendar::CalendarService;
use crate::media::MediaService;
use crate::pomodoro::PomodoroService;
use crate::reminders::RemindersService;
use crate::usage::UsageService;

/// How often a connected device is told.
pub const EVERY: Duration = Duration::from_secs(5);
/// The most a message may be: `LINK_PAYLOAD_MAX` in the firmware's `link.h`.
pub(super) const MOST: usize = 1024;
/// A line of three fits on a page.
const ROWS: usize = 3;
/// The longest text, in bytes (the buffers of `info_t` in the firmware's `screen.h`).
const TEXT: usize = 48;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Info {
    /// The local time in seconds since 1970, as if it were UTC.
    now: i64,
    next: Vec<Next>,
    ai: Vec<Limit>,
    #[serde(skip_serializing_if = "Option::is_none")]
    music: Option<Music>,
    #[serde(skip_serializing_if = "Option::is_none")]
    timer: Option<Timer>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
struct Next {
    title: String,
    when: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
struct Limit {
    name: String,
    percent: u8,
    /// Seconds until it starts over; 0 when unknown.
    resets: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
struct Music {
    title: String,
    artist: String,
    playing: bool,
    /// Seconds.
    position: i64,
    length: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
struct Timer {
    label: String,
    running: bool,
    /// Seconds.
    left: i64,
}

/// Reads one of the daemon's services; `None` where it is not served (a test's bus).
pub(super) async fn read<S: Interface, T>(bus: &zbus::Connection, read: impl FnOnce(&S) -> T) -> Option<T> {
    let service = bus.object_server().interface::<_, S>(crate::OBJECT_PATH).await.ok()?;
    let service = service.get().await;
    Some(read(&service))
}

pub async fn gather(bus: &zbus::Connection) -> Info {
    let now = Local::now();
    let mut next: Vec<(NaiveDateTime, bool, String)> = Vec::new();
    next.extend(
        read(bus, |calendar: &CalendarService| {
            let calendar = calendar.calendar();
            calendar
                .events()
                .iter()
                .filter_map(|event| {
                    let day = event.date.parse().ok()?;
                    let start = event.start.as_deref().and_then(|at| NaiveTime::parse_from_str(at, "%H:%M").ok());
                    Some((NaiveDateTime::new(day, start.unwrap_or_default()), start.is_some(), event.title.clone()))
                })
                .collect::<Vec<_>>()
        })
        .await
        .unwrap_or_default(),
    );
    next.extend(
        read(bus, |reminders: &RemindersService| {
            let due = |ms| DateTime::from_timestamp_millis(ms).map(|at| at.with_timezone(&Local).naive_local());
            reminders.reminders().items().iter().filter_map(|r| Some((due(r.due_ms)?, true, r.text.clone()))).collect::<Vec<_>>()
        })
        .await
        .unwrap_or_default(),
    );
    let ai = read(bus, |usage: &UsageService| {
        let many = usage.plans().iter().filter(|plan| !plan.windows.is_empty()).count() > 1;
        // The tightest limits of every plan first, each plan once before any comes twice.
        let mut limits: Vec<(usize, Limit)> = Vec::new();
        for plan in usage.plans() {
            let mut windows: Vec<_> = plan.windows.iter().collect();
            windows.sort_by(|a, b| b.percent.total_cmp(&a.percent));
            for (nth, window) in windows.into_iter().enumerate() {
                limits.push((
                    if many { nth } else { 0 },
                    Limit {
                        name: short(&format!("{} {}", plan.name, window.label)),
                        percent: window.percent.clamp(0.0, 100.0).round() as u8,
                        resets: if window.resets_at_ms > 0 { ((window.resets_at_ms - now.timestamp_millis()) / 1000).max(0) } else { 0 },
                    },
                ));
            }
        }
        limits.sort_by_key(|(nth, limit)| (*nth, std::cmp::Reverse(limit.percent)));
        limits.into_iter().map(|(_, limit)| limit).take(ROWS).collect()
    })
    .await
    .unwrap_or_default();
    let music = read(bus, |media: &MediaService| {
        let (song, at) = media.playing();
        (song.available && !song.resting && !song.title.is_empty() && song.status != "Stopped").then(|| Music {
            title: short(&song.title),
            artist: short(&song.artist),
            playing: song.status == "Playing",
            position: at / 1_000_000,
            length: song.length_us.max(0) / 1_000_000,
        })
    })
    .await
    .flatten();
    let timer = read(bus, |pomodoro: &PomodoroService| {
        let view = pomodoro.view();
        let label = match view.phase {
            Phase::Idle => return None,
            Phase::Focus => "Focus",
            Phase::ShortBreak | Phase::LongBreak => "Break",
        };
        Some(Timer { label: label.into(), running: view.running, left: view.remaining_ms.max(0) / 1000 })
    })
    .await
    .flatten();
    fitted(Info { now: now.naive_local().and_utc().timestamp(), next: upcoming(next, now.naive_local()), ai, music, timer })
}

/// The next few, soonest first, with their time in words. An event without an hour counts for its whole day.
fn upcoming(mut all: Vec<(NaiveDateTime, bool, String)>, now: NaiveDateTime) -> Vec<Next> {
    all.retain(|(at, timed, _)| if *timed { *at >= now } else { at.date() >= now.date() });
    all.sort_by_key(|(at, ..)| *at);
    all.into_iter()
        .take(ROWS)
        .map(|(at, timed, title)| {
            let day = match (at.date() - now.date()).num_days() {
                0 => "Today".to_owned(),
                1 => "Tomorrow".to_owned(),
                _ => at.format("%a %-d %b").to_string(),
            };
            Next { title: short(&title), when: if timed { format!("{day} {}", at.format("%H:%M")) } else { day } }
        })
        .collect()
}

/// At most [`TEXT`] bytes, whole characters, on one line.
fn short(text: &str) -> String {
    let line = text.split_whitespace().collect::<Vec<_>>().join(" ");
    line[..line.floor_char_boundary(TEXT)].to_owned()
}

/// A message the device can take: quotes and the like grow in JSON, so what is over goes from the end of the lists.
fn fitted(mut info: Info) -> Info {
    while serde_json::to_vec(&super::proto::ToDevice::Info(info.clone())).is_ok_and(|json| json.len() > MOST) {
        if info.next.pop().is_none() && info.ai.pop().is_none() {
            info.music = None;
            break;
        }
    }
    info
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::device::proto::ToDevice;

    fn at(text: &str) -> NaiveDateTime {
        NaiveDateTime::parse_from_str(text, "%Y-%m-%d %H:%M").unwrap()
    }

    #[test]
    fn what_is_over_is_left_out_and_the_rest_comes_in_order() {
        let all = vec![
            (at("2026-12-28 00:00"), false, "Backup".to_owned()),
            (at("2026-12-25 09:00"), true, "Over".to_owned()),
            (at("2026-12-26 09:00"), true, "Call\n the  workshop".to_owned()),
            (at("2026-12-25 00:00"), false, "All day".to_owned()),
            (at("2027-01-02 10:00"), true, "Fourth".to_owned()),
            (at("2026-12-24 00:00"), false, "Yesterday".to_owned()),
        ];
        let next: Vec<_> = upcoming(all, at("2026-12-25 22:41")).into_iter().map(|n| (n.when, n.title)).collect();
        let want = [("Today", "All day"), ("Tomorrow 09:00", "Call the workshop"), ("Mon 28 Dec", "Backup")];
        assert_eq!(next, want.map(|(a, b)| (a.to_owned(), b.to_owned())));
    }

    #[test]
    fn a_message_always_fits_the_device() {
        let worst = short(&"\"\\é\u{1}".repeat(40));
        assert!(worst.len() <= TEXT);
        let info = fitted(Info {
            now: i64::MAX,
            next: vec![Next { title: worst.clone(), when: "Tomorrow 09:00".into() }; ROWS],
            ai: vec![Limit { name: worst.clone(), percent: 100, resets: i64::MAX }; ROWS],
            music: Some(Music { title: worst.clone(), artist: worst, playing: true, position: i64::MAX, length: i64::MAX }),
            timer: Some(Timer { label: "Focus".into(), running: true, left: i64::MAX }),
        });
        let json = serde_json::to_string(&ToDevice::Info(info)).unwrap();
        assert!(json.len() <= MOST && json.starts_with(r#"{"t":"info","now":"#), "{json}");
        let calm = Info { now: 5, ..Info::default() };
        assert_eq!(serde_json::to_string(&ToDevice::Info(calm)).unwrap(), r#"{"t":"info","now":5,"next":[],"ai":[]}"#);
    }
}
