// SPDX-License-Identifier: GPL-3.0-or-later

//! Commands run through `niro-run` (crates/niro-run), for the island: each says on a socket that it started, how far along it is,
//! and how it ended. Nothing is asked and nothing is polled. One that ends at once is never shown; one that ended is kept for an
//! hour, for who was away.
//! shortcut: a command still running when island-daemon is restarted is not known until it ends; have niro-run say it again if
//! that is missed.

use std::io;
use std::os::fd::{FromRawFd, OwnedFd};
use std::time::Duration;

use chrono::Utc;
use log::warn;
use serde::Serialize;
use tokio::io::unix::AsyncFd;
use tokio::net::UnixDatagram;
use tokio::sync::mpsc;
use zbus::message::Header;
use zbus::object_server::{InterfaceRef, SignalEmitter};
use zbus::{Connection, fdo, interface};

use crate::caller::{shell_only, tell_shell};

/// What ran shorter than this is not worth a word.
const SHORTEST_MS: i64 = 2000;
const KEPT_MS: i64 = 3600 * 1000;
/// As many that ended, and as many in all: a script that starts hundreds does not fill the island.
const KEPT: usize = 6;
const MOST: usize = 30;
const LONGEST_NAME: usize = 120;
/// As a shell says it of what a SIGKILL ended: niro-run went without a word.
const KILLED: i32 = 137;

#[derive(Clone, Debug, PartialEq, Serialize)]
struct Run {
    id: String,
    name: String,
    started_ms: i64,
    ended_ms: Option<i64>,
    /// 0 to 100, once the command has said it.
    percent: Option<u8>,
    /// Its exit code, as a shell has it: 128 and the signal for one ended by a signal.
    code: Option<i32>,
    /// Whether the user was told how it ended.
    seen: bool,
    #[serde(skip)]
    pid: i32,
}

#[derive(Default)]
struct Runs(Vec<Run>);

impl Runs {
    /// Takes in one message of niro-run's (see its `tell`); the process to watch, for one that starts.
    fn hear(&mut self, message: &[u8], now: i64) -> Option<i32> {
        let text = String::from_utf8_lossy(message);
        let words: Vec<&str> = text.split('\0').collect();
        let pid: i32 = words.get(1)?.parse().ok().filter(|pid| *pid > 0)?;
        let started = |ms: &str| ms.parse::<i64>().ok().filter(|ms| (0..=now + 1000).contains(ms));
        match words[..] {
            ["run", _, ms, name] => {
                if self.0.len() >= MOST {
                    return None;
                }
                self.gone(pid, now);
                self.0.push(Run::new(pid, started(ms)?, name));
                return Some(pid);
            }
            ["percent", _, percent] => {
                let percent = percent.parse::<u8>().ok()?.min(100);
                self.running(pid)?.percent = Some(percent);
            }
            ["end", _, ms, name, code] => {
                let code = code.parse().ok()?;
                // Not known if island-daemon was started after it.
                if self.running(pid).is_none() {
                    self.0.push(Run::new(pid, started(ms)?, name));
                }
                let run = self.running(pid)?;
                (run.ended_ms, run.code) = (Some(now), Some(code));
            }
            _ => {}
        }
        None
    }

    fn running(&mut self, pid: i32) -> Option<&mut Run> {
        self.0.iter_mut().find(|r| r.pid == pid && r.ended_ms.is_none())
    }

    /// The process is gone; if it said how it ended, that stands.
    fn gone(&mut self, pid: i32, now: i64) {
        if let Some(run) = self.running(pid) {
            (run.ended_ms, run.code) = (Some(now), Some(KILLED));
        }
    }

    /// Drops what ended too soon or too long ago; those to show, running ones first, each newest first; and in how long that
    /// changes by itself.
    fn shown(&mut self, now: i64) -> (Vec<Run>, Option<i64>) {
        self.0.retain(|r| r.ended_ms.is_none_or(|end| end - r.started_ms >= SHORTEST_MS && now - end < KEPT_MS));
        self.0.sort_by_key(|r| (r.ended_ms.is_some(), -r.ended_ms.unwrap_or(r.started_ms)));
        let running = self.0.iter().filter(|r| r.ended_ms.is_none()).count();
        self.0.truncate(running + KEPT);
        let next = self
            .0
            .iter()
            .map(|r| r.ended_ms.map_or(r.started_ms + SHORTEST_MS, |end| end + KEPT_MS) - now)
            .filter(|ms| *ms > 0)
            .min();
        let old_enough = |r: &&Run| r.ended_ms.is_some() || now - r.started_ms >= SHORTEST_MS;
        (self.0.iter().filter(old_enough).cloned().collect(), next)
    }
}

impl Run {
    fn new(pid: i32, started_ms: i64, name: &str) -> Self {
        let name = name.chars().filter(|c| !c.is_control()).take(LONGEST_NAME).collect();
        Self { id: format!("{pid}-{started_ms}"), name, started_ms, ended_ms: None, percent: None, code: None, seen: false, pid }
    }
}

pub struct CommandsService {
    runs: Runs,
    json: String,
}

impl Default for CommandsService {
    fn default() -> Self {
        Self { runs: Runs::default(), json: "[]".into() }
    }
}

impl CommandsService {
    /// Tells GNOME Shell, if what it shows changed; in how long it does by itself.
    async fn show(&mut self, emitter: &SignalEmitter<'_>) -> Option<Duration> {
        let (list, next) = self.runs.shown(now());
        let json = serde_json::to_string(&list).unwrap_or_default();
        if json != self.json {
            self.json.clone_from(&json);
            if let Err(err) = tell_shell(emitter, "org.niro.island.Commands1", "Commands", json).await {
                warn!("could not tell the island of the commands: {err}");
            }
        }
        next.and_then(|ms| Duration::from_millis(ms as u64 + 1).into())
    }
}

#[interface(name = "org.niro.island.Commands1")]
impl CommandsService {
    /// The user was told how the command `id` ended. GNOME Shell only.
    async fn seen(
        &mut self,
        id: &str,
        #[zbus(connection)] connection: &Connection,
        #[zbus(header)] header: Header<'_>,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        for run in self.runs.0.iter_mut().filter(|r| r.id == id) {
            run.seen = true;
        }
        self.show(&emitter).await;
        Ok(())
    }

    /// JSON array of `{id, name, started_ms, ended_ms, percent, code, seen}` (see docs/island-dbus-api.md). GNOME Shell only; its
    /// changes are sent by `show`, never by zbus.
    #[zbus(property(emits_changed_signal = "false"))]
    async fn commands(
        &self,
        #[zbus(connection)] connection: &Connection,
        #[zbus(header)] header: Option<Header<'_>>,
    ) -> fdo::Result<String> {
        let header = header.ok_or_else(|| fdo::Error::AccessDenied("no caller".into()))?;
        shell_only(connection, &header).await?;
        Ok(self.json.clone())
    }
}

fn now() -> i64 {
    Utc::now().timestamp_millis()
}

/// The socket in the user's own runtime folder, which nobody else can reach.
fn listen() -> io::Result<UnixDatagram> {
    let path = dirs::runtime_dir().ok_or_else(|| io::Error::other("no XDG_RUNTIME_DIR"))?.join("niro-run.sock");
    // Left by an island-daemon before this one: only one runs at a time.
    let _ = std::fs::remove_file(&path);
    UnixDatagram::bind(path)
}

/// Returns once the process is gone.
async fn gone(pid: i32) -> io::Result<()> {
    // SAFETY: pidfd_open takes a number and returns a new descriptor, or -1; it is owned once, here.
    let fd = unsafe {
        let fd = libc::syscall(libc::SYS_pidfd_open, pid, 0);
        if fd < 0 {
            return Err(io::Error::last_os_error());
        }
        OwnedFd::from_raw_fd(fd as i32)
    };
    // SAFETY: the descriptor is this one's alone, and closed only with it.
    let fd = unsafe { AsyncFd::register(fd) }?;
    fd.readable().await.map(|_| ())
}

/// Hears the commands for as long as island-daemon runs.
pub async fn run(service: InterfaceRef<CommandsService>) {
    let socket = match listen() {
        Ok(socket) => socket,
        Err(err) => return warn!("niro-run's commands are not shown: {err}"),
    };
    let (ends, mut ended) = mpsc::unbounded_channel();
    let mut message = [0; 1024];
    let mut next = None;
    loop {
        // What it said before it went counts, so the socket is read first.
        let heard = tokio::select! {
            biased;
            got = socket.recv(&mut message) => got.map(Ok),
            Some(pid) = ended.recv() => Ok(Err(pid)),
            () = tokio::time::sleep(next.unwrap_or_default()), if next.is_some() => Ok(Ok(0)),
        };
        let mut commands = service.get_mut().await;
        match heard {
            Ok(Ok(length)) => {
                if let Some(pid) = commands.runs.hear(&message[..length], now()) {
                    let ends = ends.clone();
                    tokio::spawn(async move {
                        let _ = gone(pid).await;
                        let _ = ends.send(pid);
                    });
                }
            }
            Ok(Err(pid)) => commands.runs.gone(pid, now()),
            Err(err) => return warn!("niro-run's commands are no longer shown: {err}"),
        }
        next = commands.show(service.signal_emitter()).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn say(runs: &mut Runs, words: &[&str], now: i64) -> Option<i32> {
        runs.hear(words.join("\0").as_bytes(), now)
    }

    fn names(runs: &mut Runs, now: i64) -> Vec<String> {
        runs.shown(now).0.into_iter().map(|r| format!("{} {:?} {:?}", r.name, r.percent, r.code)).collect()
    }

    #[test]
    fn a_command_from_its_start_to_an_hour_after_its_end() {
        let mut runs = Runs::default();
        assert_eq!(say(&mut runs, &["run", "7", "1000", "make test"], 1000), Some(7));
        assert_eq!(runs.shown(1000), (vec![], Some(2000)));
        assert_eq!(names(&mut runs, 3000), ["make test None None"]);
        say(&mut runs, &["percent", "7", "42"], 3000);
        assert_eq!(names(&mut runs, 3000), ["make test Some(42) None"]);
        say(&mut runs, &["end", "7", "1000", "make test", "2"], 9000);
        // Its process ends after it said so: that changes nothing.
        runs.gone(7, 9001);
        assert_eq!(names(&mut runs, 9001), ["make test Some(42) Some(2)"]);
        assert_eq!(runs.shown(9000 + KEPT_MS - 5).1, Some(5));
        assert!(names(&mut runs, 9000 + KEPT_MS).is_empty());
    }

    #[test]
    fn short_ones_are_not_shown_and_few_ended_ones_are_kept() {
        let mut runs = Runs::default();
        say(&mut runs, &["run", "7", "1000", "ls"], 1000);
        say(&mut runs, &["end", "7", "1000", "ls", "0"], 1500);
        assert_eq!(runs.shown(9000), (vec![], None));
        // (island-daemon started after these: they are heard of as they end)
        for i in 0..9 {
            say(&mut runs, &["end", &format!("{}", 10 + i), "1000", &format!("n{i}"), "0"], 9000 + i);
        }
        say(&mut runs, &["run", "50", "9000", "still"], 9000);
        let shown = names(&mut runs, 20_000);
        assert_eq!((shown.len(), shown[0].as_str(), shown[1].as_str()), (1 + KEPT, "still None None", "n8 None Some(0)"));
    }

    #[test]
    fn one_that_went_without_a_word_was_killed_and_nonsense_is_nothing() {
        let mut runs = Runs::default();
        say(&mut runs, &["run", "7", "1000", "a\nb"], 1000);
        runs.gone(7, 5000);
        assert_eq!(names(&mut runs, 5000), ["ab None Some(137)"]);
        for words in [&["run"][..], &["run", "-1", "1", "x"], &["run", "8", "99999999", "x"], &["percent", "9", "1"], &["end", "9", "1", "x", "y"], &["what", "9"]] {
            assert_eq!(say(&mut runs, words, 5000), None, "{words:?}");
        }
        assert_eq!(runs.hear(&[0xff; 40], 5000), None);
        assert_eq!(runs.0.len(), 1);
        for pid in 100..200 {
            say(&mut runs, &["run", &pid.to_string(), "5000", "x"], 5000);
        }
        assert_eq!(runs.0.len(), MOST);
    }
}
