// SPDX-License-Identifier: AGPL-3.0-or-later
// The messages are Nearside's (core/Sources/NearsideCore/DirectChannel.swift), a file named by the id it was offered with
// instead of a path. See NOTICE.

//! Files over the link, both ways, with the owner's phone only. This holds the bytes; island-daemon decides.
//!
//! From the phone: it offers `file-ready {id, name, size}`, the daemon answers with `niro-file-take` (where to, and how
//! many bytes at most), the phone is asked for it (`file-get {id, stream}`) and sends its pieces (kind 1) and `file-end
//! {stream, ok}`. Only a file that came whole is kept: `niro-file-got {id}`, else with `error`.
//! To the phone: `niro-file-send` becomes `file-put {stream, name, size}`, pieces and `file-end`; the phone answers
//! `file-put-done {stream, name}`, without a name if it could not save it: `niro-file-sent {id}`, or with `error`.
//!
//! `niro-` messages are between this program and the daemon: one from the phone is dropped.

use std::collections::{HashMap, VecDeque};
use std::path::PathBuf;
use std::time::Duration;

use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::time::Instant;

use crate::frame;

/// Small enough that messages and heartbeats get through between two on a slow link.
const PIECE: usize = 64 * 1024;
/// A file asked for whose pieces stop coming for this long is given up.
const STALLED: Duration = Duration::from_secs(60);
/// The daemon hears how far a file is this often at most.
const TELL_EVERY: Duration = Duration::from_millis(300);

/// A file on its way in, deleted unless it comes whole.
struct Incoming {
    id: String,
    part: PathBuf,
    file: tokio::fs::File,
    got: u64,
    /// What the phone announced, if it knew.
    size: Option<u64>,
    most: u64,
    whole: bool,
}

impl Drop for Incoming {
    fn drop(&mut self) {
        if !self.whole {
            let _ = std::fs::remove_file(&self.part);
        }
    }
}

/// A file to send: opened when its turn comes.
struct Outgoing {
    id: String,
    path: PathBuf,
    name: String,
    open: Option<(u32, tokio::fs::File)>,
    size: u64,
    sent: u64,
    told: Instant,
}

/// One link's transfers; they end with it.
pub struct Files {
    /// The phone is the owner's: with any other, nothing goes either way.
    owner: bool,
    stream: u32,
    incoming: HashMap<u32, Incoming>,
    /// When something of a file last came.
    moved: Instant,
    /// One at a time, the first under way.
    outgoing: VecDeque<Outgoing>,
    /// Sent whole; the phone has yet to say it saved them.
    unanswered: HashMap<u32, String>,
    /// What to tell each side after a call here.
    pub to_phone: Vec<Value>,
    pub to_daemon: Vec<Value>,
}

impl Files {
    pub fn new(owner: bool) -> Self {
        Files {
            owner,
            stream: 0,
            incoming: HashMap::new(),
            moved: Instant::now(),
            outgoing: VecDeque::new(),
            unanswered: HashMap::new(),
            to_phone: Vec::new(),
            to_daemon: Vec::new(),
        }
    }

    /// A message from the phone, if it is about files; given back if it is the daemon's to hear.
    pub async fn from_phone(&mut self, m: Value) -> Option<Value> {
        let stream = m["stream"].as_u64().and_then(|s| u32::try_from(s).ok());
        match m["t"].as_str().unwrap_or_default() {
            "file-ready" if !self.owner => {
                self.to_phone.push(json!({"t": "file-refused", "id": m["id"], "why": "guest"}));
                None
            }
            "file-end" => {
                if let Some(file) = stream.and_then(|s| self.incoming.remove(&s)) {
                    self.moved = Instant::now();
                    self.end(file, m["ok"] == true).await;
                }
                None
            }
            "file-put-done" => {
                if let Some(id) = stream.and_then(|s| self.unanswered.remove(&s)) {
                    let saved = m["name"].as_str().is_some_and(|n| !n.is_empty());
                    self.sent(&id, (!saved).then_some("not-saved"));
                }
                None
            }
            // Only this program says these: a phone that did could pass half a file off as whole.
            t if t.starts_with("niro-") => None,
            _ => Some(m),
        }
    }

    /// A line from the daemon, if it is this program's to act on; given back if it is for the phone.
    pub async fn from_daemon(&mut self, m: Value) -> Option<Value> {
        let id = m["id"].as_str().unwrap_or_default().to_owned();
        match m["t"].as_str().unwrap_or_default() {
            "niro-file-take" => {
                let part = PathBuf::from(m["part"].as_str().unwrap_or_default());
                let file = if self.owner { create(&part).await.map_err(|_| "disk") } else { Err("guest") };
                match file {
                    Ok(file) => {
                        self.stream += 1;
                        let (size, most) = (m["size"].as_u64(), m["most"].as_u64().unwrap_or(0));
                        if self.incoming.is_empty() {
                            self.moved = Instant::now();
                        }
                        self.to_phone.push(json!({"t": "file-get", "id": id, "stream": self.stream}));
                        self.incoming.insert(self.stream, Incoming { id, part, file, got: 0, size, most, whole: false });
                    }
                    Err(why) => self.got(&id, Some(why)),
                }
                None
            }
            "niro-file-send" => {
                if self.owner {
                    self.outgoing.push_back(Outgoing {
                        id,
                        path: m["path"].as_str().unwrap_or_default().into(),
                        name: m["name"].as_str().unwrap_or_default().into(),
                        open: None,
                        size: 0,
                        sent: 0,
                        told: Instant::now(),
                    });
                } else {
                    self.sent(&id, Some("guest"));
                }
                None
            }
            t if t.starts_with("niro-") => None,
            _ => Some(m),
        }
    }

    /// A piece of a file from the phone; one nobody asked for is dropped.
    pub async fn piece(&mut self, stream: u32, bytes: &[u8]) {
        let Some(file) = self.incoming.get_mut(&stream) else { return };
        self.moved = Instant::now();
        file.got += bytes.len() as u64;
        let why = if file.got > file.most {
            "too-big"
        } else if file.file.write_all(bytes).await.is_err() {
            "disk"
        } else {
            return;
        };
        let id = file.id.clone();
        self.incoming.remove(&stream);
        self.got(&id, Some(why));
    }

    /// When to give up on files that stopped coming, if any is on its way.
    pub fn stalls_at(&self) -> Option<Instant> {
        (!self.incoming.is_empty()).then(|| self.moved + STALLED)
    }

    pub fn stalled(&mut self) {
        for (_, file) in std::mem::take(&mut self.incoming) {
            self.got(&file.id, Some("incomplete"));
        }
    }

    pub fn sending(&self) -> bool {
        !self.outgoing.is_empty()
    }

    /// The next frame of the file being sent, if it has one now. Waiting for it may be cut short: nothing is lost.
    pub async fn next(&mut self) -> Option<Vec<u8>> {
        let out = self.outgoing.front_mut()?;
        let Some((stream, file)) = &mut out.open else {
            let opened = async {
                let file = tokio::fs::File::open(&out.path).await?;
                let size = file.metadata().await?.len();
                std::io::Result::Ok((file, size))
            };
            match opened.await {
                Ok((file, size)) => {
                    self.stream += 1;
                    out.size = size;
                    out.open = Some((self.stream, file));
                    self.to_phone.push(json!({"t": "file-put", "stream": self.stream, "name": out.name, "size": size}));
                }
                Err(_) => {
                    let id = self.outgoing.pop_front()?.id;
                    self.sent(&id, Some("unreadable"));
                }
            }
            return None;
        };
        let stream = *stream;
        // No more than announced, should it grow meanwhile.
        let want = PIECE.min(usize::try_from(out.size - out.sent).unwrap_or(PIECE));
        let mut piece = vec![0; want];
        let n = file.read(&mut piece).await.unwrap_or(0);
        if n > 0 {
            out.sent += n as u64;
            if out.told.elapsed() >= TELL_EVERY {
                out.told = Instant::now();
                self.to_daemon.push(json!({"t": "niro-file-progress", "id": out.id, "done": out.sent, "size": out.size}));
            }
            return Some(frame::data(stream, &piece[..n]));
        }
        // Short of its size (unreadable, or cut meanwhile), the phone deletes it and says so.
        self.to_phone.push(json!({"t": "file-end", "stream": stream, "ok": out.sent == out.size}));
        let id = self.outgoing.pop_front()?.id;
        self.unanswered.insert(stream, id);
        None
    }

    /// The phone says it sent all of `file`: whole only if it is as long as announced and safely on the disk.
    async fn end(&mut self, mut file: Incoming, ok: bool) {
        let whole = ok && file.size.is_none_or(|size| size == file.got);
        let why = if !whole {
            Some("incomplete")
        } else if file.file.flush().await.is_err() || file.file.sync_all().await.is_err() {
            Some("disk")
        } else {
            file.whole = true;
            None
        };
        self.got(&file.id, why);
    }

    fn got(&mut self, id: &str, error: Option<&str>) {
        self.to_daemon.push(json!({"t": "niro-file-got", "id": id, "error": error}));
    }

    fn sent(&mut self, id: &str, error: Option<&str>) {
        self.to_daemon.push(json!({"t": "niro-file-sent", "id": id, "error": error}));
    }
}

/// A new, private file: never one already there.
async fn create(path: &std::path::Path) -> std::io::Result<tokio::fs::File> {
    tokio::fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open(path).await
}
