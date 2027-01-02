// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! The phones in the island. For each phone paired, island-daemon runs `niro-phone run`, a separate
//! program (AGPL, a port of Nearside) that keeps the link to the Niro phone app, and talks to it in JSON
//! lines. A phone's notifications become the desktop's, with their buttons; closing one here closes it on
//! the phone. Text copied here goes to the phones (from Clipboard1.AddText, so secrets the history refuses
//! never leave); a phone's clips go to GNOME Shell alone (`Clip`), which puts them on the clipboard. `State`
//! has each phone's battery, memory, network and what it plays. Their screens are mirror.rs's, files phone_files.rs's.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use base64::Engine as _;
use futures_util::StreamExt;
use log::{info, warn};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::Command;
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::sync::{Notify, oneshot};
use tokio::task::AbortHandle;
use zbus::message::Header;
use zbus::names::BusName;
use zbus::object_server::{InterfaceRef, SignalEmitter};
use zbus::zvariant::Value as Variant;
use zbus::{Connection, fdo, interface};

use crate::caller::{shell_only, shell_owner};
use crate::clock::now_ms;
use crate::mirror;
use crate::phone_files;

/// What `State` says.
#[derive(Serialize)]
struct State {
    phones: Vec<Phone>,
    pairing: bool,
    /// The servers servers.rs reads: each `{name, ok, warn, line}`.
    servers: Vec<Value>,
}

#[derive(Serialize, Default)]
struct Phone {
    /// The start of its key, as `niro-phone` names it.
    id: String,
    name: String,
    connected: bool,
    /// The owner's phone: only it gets this computer's own data (clipboard, servers; relay and screen from niro-phone).
    owner: bool,
    android: Value,
    status: Value,
    media: Value,
    /// How many notifications it shows, and a number that moves whenever they change.
    notifications: usize,
    news: u64,
    mirroring: bool,
    /// Its app takes files; one from before they came doesn't say so.
    files: bool,
    /// The file on its way to it, `{name, percent}`.
    sending: Value,
    /// The notifications themselves are only `Notifications`' to give.
    #[serde(skip)]
    notes: Vec<Value>,
    /// Its app is open on the servers: each reading goes to it while it is.
    #[serde(skip)]
    watching: bool,
}

/// The longest niro-phone may take to read a message.
const STUCK: Duration = Duration::from_secs(60);

static STATE: Mutex<State> = Mutex::new(State { phones: Vec::new(), pairing: false, servers: Vec::new() });
static INTERFACE: OnceLock<InterfaceRef<PhoneService>> = OnceLock::new();
/// The way to each phone's link, by id. Taken out, the link ends.
static LINKS: Mutex<Vec<(String, UnboundedSender<Value>)>> = Mutex::new(Vec::new());
/// A phone was paired or forgotten.
static PAIRED: Notify = Notify::const_new();
static PAIRING: Mutex<Option<AbortHandle>> = Mutex::new(None);
/// The windows open, by phone.
static MIRRORS: Mutex<Vec<(String, AbortHandle)>> = Mutex::new(Vec::new());
/// The last clip a phone sent, and which: when the shell reports it back as a copy, it isn't echoed.
/// The meeting under way (or just over), as the owner's phones were last told it: a phone that links meanwhile gets it.
static MEETING: Mutex<Value> = Mutex::new(Value::Null);
static FROM_PHONE: Mutex<(String, String)> = Mutex::new((String::new(), String::new()));

/// Text copied on this computer (and kept by the clipboard history): to the owner's phones but the one it came from.
pub fn copied(text: &str) {
    let (from, clip) = &*FROM_PHONE.lock().unwrap();
    for id in owners() {
        if clip != text || *from != id {
            tell(&id, json!({"t": "clip", "text": text, "ts": now_ms()}));
        }
    }
}

/// The live meeting (transcript, answer, notes) to the owner's phones, whose app shows it.
pub fn meeting(mut state: Value) {
    state["t"] = json!("meeting");
    for id in owners() {
        tell(&id, state.clone());
    }
    *MEETING.lock().unwrap() = state;
}

/// To a phone; false if none with that id is connected. Nothing is kept for one out of reach: niro-phone would read
/// it only once it links, a copy from hours ago then, and an unread pipe fills up.
pub fn tell(id: &str, msg: Value) -> bool {
    let connected = STATE.lock().unwrap().phones.iter().any(|p| p.id == id && p.connected);
    connected && LINKS.lock().unwrap().iter().any(|(i, link)| i == id && link.send(msg.clone()).is_ok())
}

fn owners() -> Vec<String> {
    STATE.lock().unwrap().phones.iter().filter(|p| p.owner).map(|p| p.id.clone()).collect()
}

pub fn is_owner(id: &str) -> bool {
    owners().iter().any(|o| o == id)
}

/// A new reading of the servers: in `State`, and to each of the owner's phones whose app is open.
pub async fn set_servers(list: Vec<Value>) {
    let watching: Vec<String> = STATE.lock().unwrap().phones.iter().filter(|p| p.owner && p.watching).map(|p| p.id.clone()).collect();
    for id in watching {
        tell(&id, json!({"t": "servers", "list": list}));
    }
    change(|s| s.servers = list).await;
}

/// Changes the state, and says so if it did.
async fn change(change: impl FnOnce(&mut State)) {
    let changed = {
        let mut state = STATE.lock().unwrap();
        let before = json!(*state);
        change(&mut state);
        json!(*state) != before
    };
    if changed && let Some(interface) = INTERFACE.get() {
        let _ = interface.get().await.state_changed(interface.signal_emitter()).await;
    }
}

async fn change_phone(id: &str, f: impl FnOnce(&mut Phone)) {
    change(|s| {
        if let Some(phone) = s.phones.iter_mut().find(|p| p.id == id) {
            f(phone);
        }
    })
    .await;
}

pub async fn set_sending(id: &str, sending: Value) {
    change_phone(id, |p| p.sending = sending).await;
}

/// For GNOME Shell alone: what a phone sends, and how a file to it went, is no other program's to hear.
async fn to_shell() -> Option<SignalEmitter<'static>> {
    let interface = INTERFACE.get()?;
    let shell = shell_owner(interface.signal_emitter().connection()).await?;
    Some(interface.signal_emitter().clone().set_destination(BusName::try_from(shell).ok()?))
}

/// A file from a phone is on the Shelf.
pub async fn received(name: &str) {
    if let Some(shell) = to_shell().await {
        let _ = PhoneService::received(&shell, name).await;
    }
}

/// A file to a phone arrived (no `error`) or didn't.
pub async fn sent(id: &str, file: &str, error: &str) {
    let name = STATE.lock().unwrap().phones.iter().find(|p| p.id == id).map(|p| p.name.clone()).unwrap_or_default();
    if let Some(shell) = to_shell().await {
        let _ = PhoneService::sent(&shell, &name, file, error).await;
    }
}

pub struct PhoneService;

#[interface(name = "org.niro.island.Phone1")]
impl PhoneService {
    /// `{phones, pairing}`; a phone is `{id, name, connected, android, status, media, notifications, news,
    /// mirroring}` (see docs/island-dbus-api.md). Nothing private.
    #[zbus(property)]
    fn state(&self) -> String {
        json!(*STATE.lock().unwrap()).to_string()
    }

    /// A message to a phone's app, as JSON (`{"t":"media-cmd","do":"pause"}`). GNOME Shell only.
    async fn send(
        &self,
        phone: &str,
        message: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        let msg: Value = serde_json::from_str(message).map_err(|e| fdo::Error::InvalidArgs(e.to_string()))?;
        // "niro-" messages are for niro-phone, not the phone: island-daemon's own.
        if !msg.is_object() || !msg["t"].as_str().is_some_and(|t| !t.starts_with("niro-")) {
            return Err(fdo::Error::InvalidArgs("a JSON object with \"t\"".into()));
        }
        if tell(phone, msg) { Ok(()) } else { Err(fdo::Error::InvalidArgs("no such phone is connected".into())) }
    }

    /// What a phone shows now, newest first: `[{app, title, text, when}]`. GNOME Shell only.
    async fn notifications(
        &self,
        phone: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<String> {
        shell_only(connection, &header).await?;
        let state = STATE.lock().unwrap();
        let phone = state.phones.iter().find(|p| p.id == phone).ok_or_else(no_phone)?;
        Ok(json!(phone.notes).to_string())
    }

    /// Opens a pairing code for ten minutes and returns `{"rows", "code"}` as JSON: its rows of 0s and 1s, and
    /// the digits the phone shows before Pair (this computer's, after "OW" for the owner's phone); a code opened
    /// before is closed. `owner`: the phone that scans it gets this computer's own data. Only returned here: no
    /// property holds it, because any program on the bus can read a property. GNOME Shell only.
    async fn start_pairing(
        &self,
        owner: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<String> {
        shell_only(connection, &header).await?;
        let failed = |e: String| fdo::Error::Failed(format!("Could not make a code: {e}"));
        let mut child = Command::new(program())
            .args(["pair", "--json"])
            .args(owner.then_some("--owner"))
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .kill_on_drop(true)
            .spawn()
            .map_err(|e| failed(e.to_string()))?;
        let mut lines = BufReader::new(child.stdout.take().expect("piped")).lines();
        let first = tokio::time::timeout(Duration::from_secs(10), lines.next_line()).await;
        let code: Value = match first {
            Ok(Ok(Some(line))) => serde_json::from_str(&line).map_err(|e| failed(e.to_string()))?,
            _ => return Err(failed("niro-phone gave none".into())),
        };
        // Nothing opens it on a phone by itself: only one that scans it pairs.
        let task = tokio::spawn(async move {
            let _ = child.wait().await;
            change(|s| s.pairing = false).await;
            PAIRED.notify_one();
        });
        if let Some(before) = PAIRING.lock().unwrap().replace(task.abort_handle()) {
            before.abort();
        }
        change(|s| s.pairing = !task.is_finished()).await;
        Ok(json!({"rows": code["rows"], "code": code["code"]}).to_string())
    }

    /// Closes the code. GNOME Shell only.
    async fn cancel_pairing(
        &self,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        if let Some(task) = PAIRING.lock().unwrap().take() {
            task.abort();
        }
        change(|s| s.pairing = false).await;
        Ok(())
    }

    /// Drops a phone's pairing on this computer, and its link. GNOME Shell only.
    async fn forget(
        &self,
        phone: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        if !paired(&config_dir()).iter().any(|p| p.id() == phone) {
            return Err(no_phone());
        }
        stop_mirror(phone).await;
        let done = Command::new(program()).args(["forget", phone]).stdin(Stdio::null()).status().await;
        PAIRED.notify_one();
        if done.is_ok_and(|status| status.success()) { Ok(()) } else { Err(fdo::Error::Failed("Could not forget the phone".into())) }
    }

    /// Opens a phone's screen in a window, or closes it; every phone can have one open. `Failed` says why it
    /// did not open, in words for the user. GNOME Shell only.
    async fn mirror(
        &self,
        phone: &str,
        on: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        if !on {
            stop_mirror(phone).await;
            return Ok(());
        }
        let paired = paired(&config_dir()).into_iter().find(|p| p.id() == phone).ok_or_else(no_phone)?;
        let mut open = true;
        change_phone(phone, |p| open = std::mem::replace(&mut p.mirroring, true)).await;
        if open {
            return Ok(());
        }
        let (tx, started) = oneshot::channel();
        let id = phone.to_owned();
        let task = tokio::spawn(async move {
            match mirror::start(paired.name(), &paired.model, paired.address()).await {
                Ok(mut window) => {
                    let _ = tx.send(Ok(()));
                    let _ = window.wait().await;
                }
                Err(why) => {
                    let _ = tx.send(Err(fdo::Error::Failed(why)));
                }
            }
            change_phone(&id, |p| p.mirroring = false).await;
        });
        {
            let mut mirrors = MIRRORS.lock().unwrap();
            mirrors.retain(|(_, window)| !window.is_finished());
            mirrors.push((phone.to_owned(), task.abort_handle()));
        }
        // Closed again before it opened: nothing went wrong.
        started.await.unwrap_or(Ok(()))
    }

    /// Starts sending a file on the Shelf to one of the owner's phones; `Sent` says how it went. `Failed` says why it
    /// can't be sent, in words for the user. GNOME Shell only.
    async fn send_file(
        &self,
        phone: &str,
        uri: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        let name = {
            let state = STATE.lock().unwrap();
            let phone = state.phones.iter().find(|p| p.id == phone).ok_or_else(no_phone)?;
            let why = match phone {
                Phone { owner: false, .. } => "Only your own phones get files".into(),
                Phone { connected: false, name, .. } => format!("{name} isn’t connected"),
                Phone { files: false, name, .. } => format!("Update Niro Control on {name} to send it files"),
                _ => String::new(),
            };
            if !why.is_empty() {
                return Err(fdo::Error::Failed(why));
            }
            phone.name.clone()
        };
        phone_files::send(phone, &name, uri).await.map_err(fdo::Error::Failed)
    }

    /// Text from a phone, for the clipboard. Sent to GNOME Shell alone.
    #[zbus(signal)]
    async fn clip(emitter: &SignalEmitter<'_>, text: &str) -> zbus::Result<()>;

    /// A file from a phone is on the Shelf, under this name. Sent to GNOME Shell alone.
    #[zbus(signal)]
    async fn received(emitter: &SignalEmitter<'_>, name: &str) -> zbus::Result<()>;

    /// A file is on the phone named so, or isn't, and why, in words for the user. Sent to GNOME Shell alone.
    #[zbus(signal)]
    async fn sent(emitter: &SignalEmitter<'_>, phone: &str, name: &str, error: &str) -> zbus::Result<()>;
}

fn no_phone() -> fdo::Error {
    fdo::Error::InvalidArgs("no such phone".into())
}

/// The window goes with its task, which owns scrcpy.
async fn stop_mirror(phone: &str) {
    MIRRORS.lock().unwrap().retain(|(id, window)| {
        if id == phone {
            window.abort();
        }
        id != phone
    });
    change_phone(phone, |p| p.mirroring = false).await;
}

fn config_dir() -> PathBuf {
    dirs::config_dir().unwrap_or_default().join("niro-control/phone")
}

/// What `niro-phone` keeps of a phone (its link.rs), as far as it matters here.
#[derive(Deserialize)]
struct Paired {
    key: String,
    model: String,
    #[serde(default)]
    name: String,
    last: Option<String>,
    #[serde(default)]
    owner: bool,
}

impl Paired {
    fn id(&self) -> &str {
        self.key.get(..16).unwrap_or(&self.key)
    }

    fn name(&self) -> &str {
        if self.name.is_empty() { &self.model } else { &self.name }
    }

    /// Where it was last reached, without the port.
    fn address(&self) -> &str {
        self.last.as_deref().and_then(|l| l.split(':').next()).unwrap_or_default()
    }
}

/// The paired phones, from `niro-phone`'s own files (`phone-<id>.json`; `phone.json` from an older Niro).
fn paired(dir: &Path) -> Vec<Paired> {
    let mut files: Vec<PathBuf> = std::fs::read_dir(dir).into_iter().flatten().flatten().map(|f| f.path()).collect();
    files.retain(|f| f.extension().is_some_and(|e| e == "json") && f.file_name().is_some_and(|n| n.to_string_lossy().starts_with("phone")));
    files.sort();
    let mut all: Vec<Paired> = files.iter().filter_map(|f| serde_json::from_slice(&std::fs::read(f).ok()?).ok()).collect();
    all.sort_by(|a, b| a.key.cmp(&b.key));
    all.dedup_by(|b, a| a.key == b.key);
    all
}

/// `niro-phone` beside island-daemon (installed together), else on the PATH.
fn program() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|exe| Some(exe.parent()?.join("niro-phone")))
        .filter(|p| p.exists())
        .unwrap_or_else(|| PathBuf::from("niro-phone"))
}

/// Keeps a link to every paired phone.
pub async fn run(interface: InterfaceRef<PhoneService>, session: Connection) {
    let _ = INTERFACE.set(interface);
    loop {
        let paired = paired(&config_dir());
        change(|s| {
            let mut before = std::mem::take(&mut s.phones);
            s.phones = paired
                .iter()
                .map(|p| {
                    let known = before.iter().position(|b| b.id == p.id()).map(|i| before.swap_remove(i));
                    Phone { id: p.id().into(), name: p.name().into(), owner: p.owner, ..known.unwrap_or_default() }
                })
                .collect();
        })
        .await;
        {
            let mut links = LINKS.lock().unwrap();
            links.retain(|(id, _)| paired.iter().any(|p| p.id() == id));
            for p in &paired {
                if !links.iter().any(|(id, _)| id == p.id()) {
                    let (tx, rx) = unbounded_channel();
                    links.push((p.id().to_owned(), tx));
                    tokio::spawn(link(p.id().to_owned(), session.clone(), rx));
                }
            }
        }
        // Looked at now and then too, for `niro-phone pair` and `forget` in a terminal.
        let _ = tokio::time::timeout(Duration::from_secs(30), PAIRED.notified()).await;
    }
}

/// Keeps `niro-phone run` going for one phone, and handles what it says, until the phone is forgotten.
async fn link(id: String, session: Connection, mut to_phone: UnboundedReceiver<Value>) {
    let mut notes = Notes::new(&session).await;
    while !to_phone.is_closed() {
        let child = Command::new(program())
            .args(["run", &id])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .kill_on_drop(true)
            .spawn();
        let mut child = match child {
            Ok(c) => c,
            Err(e) => {
                warn!("phone: could not start niro-phone: {e}");
                tokio::time::sleep(Duration::from_secs(60)).await;
                continue;
            }
        };
        let mut stdin = child.stdin.take().expect("piped");
        let mut lines = BufReader::new(child.stdout.take().expect("piped")).lines();
        loop {
            let msg = tokio::select! {
                line = lines.next_line() => {
                    let Ok(Some(line)) = line else { break };
                    if let Ok(msg) = serde_json::from_str::<Value>(&line) {
                        handle(&id, &mut notes, msg).await;
                    }
                    continue;
                }
                msg = to_phone.recv() => {
                    let Some(msg) = msg else { break };
                    msg
                }
                Some((note, action)) = notes.events.recv() => {
                    let Some(msg) = notes.answer(note, action) else { continue };
                    publish(&id, &notes).await;
                    msg
                }
            };
            // Not taken for this long: its phone went without a word, and it is stuck. Started again.
            let line = format!("{msg}\n");
            if !matches!(tokio::time::timeout(STUCK, stdin.write_all(line.as_bytes())).await, Ok(Ok(()))) {
                break;
            }
        }
        let _ = child.kill().await;
        info!("phone: niro-phone ended");
        gone(&id, &mut notes).await;
        while to_phone.try_recv().is_ok() {} // meant for the link that ended
        if !to_phone.is_closed() {
            tokio::time::sleep(Duration::from_secs(10)).await;
        }
    }
}

/// A phone is out of reach: nothing of it stays but its name.
async fn gone(id: &str, notes: &mut Notes) {
    notes.clear().await;
    publish(id, notes).await;
    phone_files::gone(id).await;
    change_phone(id, |p| {
        p.connected = false;
        p.files = false;
        p.sending = Value::Null;
        p.watching = false;
        p.status = Value::Null;
        p.media = Value::Null;
    })
    .await;
}

/// The phone's notifications as they are now, to the state.
async fn publish(id: &str, notes: &Notes) {
    let now = notes.list();
    change_phone(id, |p| {
        if p.notes != now {
            p.notifications = now.len();
            p.notes = now;
            p.news += 1;
        }
    })
    .await;
}

async fn handle(id: &str, notes: &mut Notes, msg: Value) {
    match msg["t"].as_str().unwrap_or_default() {
        "hello" => {
            info!("phone: linked to {}", msg["model"].as_str().unwrap_or("?"));
            change_phone(id, |p| {
                p.connected = true;
                p.android = msg["android"].clone();
                p.files = msg["files"] == true;
                if let Some(name) = msg["name"].as_str().filter(|n| !n.is_empty()) {
                    p.name = name.into();
                }
            })
            .await;
            // As Nearside on every connection: no app muted here, and what plays wanted.
            for m in [json!({"t": "notif-filter", "muted": []}), json!({"t": "media-watch", "on": true})] {
                tell(id, m);
            }
            let meeting = MEETING.lock().unwrap().clone();
            if meeting["phase"].as_str().is_some_and(|p| p != "idle") && is_owner(id) {
                tell(id, meeting);
            }
        }
        // Its app opened (on) or closed: the servers' readings go to it meanwhile, from the last one.
        "servers-watch" => {
            let on = msg["on"].as_bool().unwrap_or(false);
            change_phone(id, |p| p.watching = on).await;
            if on && is_owner(id) {
                let list = STATE.lock().unwrap().servers.clone();
                tell(id, json!({"t": "servers", "list": list, "orca": crate::orca::installed()}));
            }
        }
        // Its Agents screen (orca.rs), the owner's phone only. Off the link's loop, which must not wait for Orca.
        "agents-get" | "agent-send" if is_owner(id) => {
            let (id, msg) = (id.to_owned(), msg.clone());
            tokio::spawn(async move { tell(&id, crate::orca::answer(&msg).await) });
        }
        // Files (phone_files.rs), which ask whose phone it is themselves.
        "file-ready" => phone_files::offered(id, &msg).await,
        "niro-file-got" => phone_files::got(id, &msg).await,
        "niro-file-progress" => phone_files::progress(id, &msg).await,
        "niro-file-sent" => phone_files::sent(id, &msg).await,
        // The phone unpaired this computer, and niro-phone forgot it: the list is read again now.
        "unpaired" => {
            info!("phone: unpaired on the phone");
            PAIRED.notify_one();
        }
        "niro-disconnected" => {
            info!("phone: {}", msg["why"].as_str().unwrap_or("disconnected"));
            gone(id, notes).await;
        }
        "phone-status" => {
            let keys = ["battery", "charging", "network", "signal", "wifi", "temp", "ram", "storage", "watch"];
            let status: Value = keys.iter().map(|k| (k.to_string(), msg[k].clone())).collect();
            change_phone(id, |p| p.status = status).await;
        }
        "media" => {
            let media = if msg["none"] == true {
                Value::Null
            } else {
                json!({"app": msg["app"], "title": msg["title"], "artist": msg["artist"], "playing": msg["playing"],
                       "pos": msg["pos"], "dur": msg["dur"]})
            };
            change_phone(id, |p| p.media = media).await;
        }
        "clip" | "shared-text" => {
            let Some(text) = msg["text"].as_str().filter(|t| !t.is_empty()) else { return };
            *FROM_PHONE.lock().unwrap() = (id.to_owned(), text.to_owned());
            if let Some(shell) = to_shell().await {
                let _ = PhoneService::clip(&shell, text).await;
            }
        }
        "notif" => {
            let name = STATE.lock().unwrap().phones.iter().find(|p| p.id == id).map(|p| p.name.clone());
            notes.show(&msg, &name.unwrap_or_default()).await;
            publish(id, notes).await;
        }
        "notif-removed" => {
            if let Some(key) = msg["key"].as_str() {
                notes.close(key).await;
                publish(id, notes).await;
            }
        }
        "notif-active" => {
            let keys: Vec<&str> = msg["keys"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
            let gone: Vec<String> = notes.shown.keys().filter(|k| !keys.contains(&k.as_str())).cloned().collect();
            for key in gone {
                notes.close(&key).await;
            }
            publish(id, notes).await;
        }
        _ => {}
    }
}

/// A phone's notifications on the desktop, through org.freedesktop.Notifications.
struct Notes {
    proxy: Option<zbus::Proxy<'static>>,
    /// Phone key → desktop id, and what it says: `{app, title, text, when}`.
    shown: HashMap<String, (u32, Value)>,
    /// Package → icon: the phone sends each app's once a connection.
    icons: HashMap<String, String>,
    /// What came back from the desktop: (id, action), action "" for closed by the user.
    events: UnboundedReceiver<(u32, String)>,
}

/// NotificationClosed's reason when the user dismissed it.
const DISMISSED: u32 = 2;

impl Notes {
    async fn new(session: &Connection) -> Notes {
        let (tx, events) = unbounded_channel();
        let proxy = zbus::Proxy::new(session, "org.freedesktop.Notifications", "/org/freedesktop/Notifications", "org.freedesktop.Notifications")
            .await
            .ok();
        if let Some(p) = &proxy {
            let (Ok(mut actions), Ok(mut closed)) = (p.receive_signal("ActionInvoked").await, p.receive_signal("NotificationClosed").await) else {
                return Notes { proxy, shown: HashMap::new(), icons: HashMap::new(), events };
            };
            tokio::spawn(async move {
                loop {
                    let event = tokio::select! {
                        Some(m) = actions.next() => m.body().deserialize::<(u32, String)>().ok(),
                        Some(m) = closed.next() => m.body().deserialize::<(u32, u32)>().ok()
                            .filter(|(_, why)| *why == DISMISSED).map(|(id, _)| (id, String::new())),
                        else => break,
                    };
                    if let Some(e) = event
                        && tx.send(e).is_err()
                    {
                        break;
                    }
                }
            });
        }
        Notes { proxy, shown: HashMap::new(), icons: HashMap::new(), events }
    }

    /// `phone` is the phone's name, said with the app's: there may be several with the same apps.
    async fn show(&mut self, msg: &Value, phone: &str) {
        let (Some(proxy), Some(key)) = (&self.proxy, msg["key"].as_str()) else { return };
        let package = msg["pkg"].as_str().unwrap_or_default();
        if let Some(icon) = msg["icon"].as_str() {
            self.icons.insert(package.to_owned(), icon.to_owned());
        }
        let actions: Vec<String> = msg["actions"]
            .as_array()
            .into_iter()
            .flatten()
            .enumerate()
            // shortcut: reply buttons need typed text, which desktop notifications can't take; left out.
            .filter(|(_, a)| a["reply"] != true)
            .flat_map(|(i, a)| [i.to_string(), a["title"].as_str().unwrap_or("").to_owned()])
            .collect();
        let mut hints: HashMap<&str, Variant> = HashMap::new();
        if let Some(image) = self.icons.get(package).and_then(|icon| image_data(icon)) {
            hints.insert("image-data", image);
        }
        if msg["quiet"] == true {
            hints.insert("suppress-sound", Variant::from(true));
            // Low: in the list, with no banner.
            hints.insert("urgency", Variant::from(0u8));
        }
        let replaces = self.shown.get(key).map_or(0, |(id, _)| *id);
        let app = msg["app"].as_str().unwrap_or("Phone");
        // Island knows a phone's by this (`codeIn` in notifications.ts).
        let label = format!("{app} · {phone}");
        let reply: zbus::Result<u32> = proxy
            .call(
                "Notify",
                &(label, replaces, "phone", msg["title"].as_str().unwrap_or(""), msg["text"].as_str().unwrap_or(""), actions, hints, -1i32),
            )
            .await;
        match reply {
            Ok(id) => {
                let says = json!({"app": app, "title": msg["title"], "text": msg["text"], "when": msg["when"]});
                self.shown.insert(key.to_owned(), (id, says));
            }
            Err(e) => warn!("phone: a notification wasn't shown: {e}"),
        }
    }

    async fn close(&mut self, key: &str) {
        let (Some(proxy), Some(id)) = (&self.proxy, self.shown.remove(key).map(|(id, _)| id)) else { return };
        let _: zbus::Result<()> = proxy.call("CloseNotification", &(id,)).await;
    }

    async fn clear(&mut self) {
        let keys: Vec<String> = self.shown.keys().cloned().collect();
        for key in keys {
            self.close(&key).await;
        }
    }

    /// What each says, newest first.
    fn list(&self) -> Vec<Value> {
        let mut all: Vec<Value> = self.shown.values().map(|(_, says)| says.clone()).collect();
        all.sort_by_key(|says| std::cmp::Reverse(says["when"].as_i64()));
        all
    }

    /// The phone's answer to a desktop event: a button pressed, or dismissed by the user.
    fn answer(&mut self, id: u32, action: String) -> Option<Value> {
        let key = self.shown.iter().find(|(_, v)| v.0 == id).map(|(k, _)| k.clone())?;
        if action.is_empty() {
            self.shown.remove(&key);
            return Some(json!({"t": "notif-dismiss", "key": key}));
        }
        let i: u64 = action.parse().ok()?;
        Some(json!({"t": "notif-action", "key": key, "i": i}))
    }
}

/// A base64 PNG as the `image-data` hint: (width, height, rowstride, alpha, bits, channels, RGBA).
fn image_data(b64: &str) -> Option<Variant<'static>> {
    let png = base64::engine::general_purpose::STANDARD.decode(b64).ok()?;
    let img = image::load_from_memory_with_format(&png, image::ImageFormat::Png).ok()?.to_rgba8();
    let (w, h) = (img.width() as i32, img.height() as i32);
    Some(Variant::from((w, h, w * 4, true, 8i32, 4i32, img.into_raw())))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn several_phones_share_the_clipboard_and_keep_their_own_state() {
        let ((a, mut to_a), (b, mut to_b), (c, mut to_c)) = (unbounded_channel(), unbounded_channel(), unbounded_channel());
        *LINKS.lock().unwrap() = vec![("a".into(), a), ("b".into(), b), ("c".into(), c)];
        // a and b are the owner's, c a guest's.
        let phones = ["a", "b", "c"].map(|id| Phone { id: id.into(), owner: id != "c", connected: true, watching: true, ..Default::default() });
        change(|s| s.phones = phones.into()).await;

        // Copied on one phone, it goes to the other, not back; the guest gets none of it, nor the servers.
        *FROM_PHONE.lock().unwrap() = ("a".into(), "from a".into());
        copied("from a");
        copied("typed here");
        assert_eq!(to_a.try_recv().unwrap()["text"], "typed here");
        assert_eq!(to_b.try_recv().unwrap()["text"], "from a");
        assert_eq!(to_b.try_recv().unwrap()["text"], "typed here");
        set_servers(vec![json!({"name": "web-1"})]).await;
        assert_eq!(to_a.try_recv().unwrap()["t"], "servers");
        assert_eq!(to_b.try_recv().unwrap()["list"][0]["name"], "web-1");
        let (_guest, events) = unbounded_channel();
        let mut guest = Notes { proxy: None, shown: HashMap::new(), icons: HashMap::new(), events };
        handle("c", &mut guest, json!({"t": "servers-watch", "on": true})).await;
        // Nor Orca's agents: a guest's prompt is dropped, with no answer.
        handle("c", &mut guest, json!({"t": "agent-send", "pane": "t:a", "text": "hi"})).await;
        tokio::time::sleep(Duration::from_secs(1)).await;
        assert!(to_a.try_recv().is_err() && to_b.try_recv().is_err() && to_c.try_recv().is_err());
        // Nor may it put a file on the Shelf.
        handle("c", &mut guest, json!({"t": "file-ready", "id": "x", "name": "a.jpg", "size": 1})).await;
        assert_eq!(to_c.try_recv().unwrap(), json!({"t": "file-refused", "id": "x", "why": "guest"}));

        let (_tx, events) = unbounded_channel();
        let mut notes = Notes { proxy: None, shown: HashMap::new(), icons: HashMap::new(), events };
        // Out of reach, a phone is told nothing, nor later: its next link starts with what a hello brings.
        handle("b", &mut notes, json!({"t": "niro-disconnected"})).await;
        copied("while b is away");
        assert_eq!(to_a.try_recv().unwrap()["text"], "while b is away");
        handle("b", &mut notes, json!({"t": "hello", "name": "POCO", "android": "16", "files": true})).await;
        handle("b", &mut notes, json!({"t": "phone-status", "battery": 80, "ram": [2, 8], "watch": {"name": "Band", "connected": true}})).await;
        assert_eq!(to_b.try_recv().unwrap()["t"], "notif-filter");
        assert!(to_a.try_recv().is_err());
        let state = json!(*STATE.lock().unwrap());
        assert_eq!(state["phones"][0]["name"], "");
        assert_eq!((&state["phones"][1]["name"], &state["phones"][1]["connected"]), (&json!("POCO"), &json!(true)));
        // An app from before files says nothing of them.
        assert_eq!((&state["phones"][0]["files"], &state["phones"][1]["files"]), (&json!(false), &json!(true)));
        assert_eq!(state["phones"][1]["status"]["ram"], json!([2, 8]));
        assert_eq!(state["phones"][1]["status"]["watch"]["name"], "Band");

        // Its notifications are counted in the state, never told there.
        notes.shown.insert("k".into(), (1, json!({"app": "Chat", "title": "secret", "when": 1})));
        notes.shown.insert("l".into(), (2, json!({"app": "Chat", "title": "newer", "when": 2})));
        publish("b", &notes).await;
        let state = json!(*STATE.lock().unwrap());
        assert_eq!((&state["phones"][1]["notifications"], &state["phones"][1]["news"]), (&json!(2), &json!(1)));
        assert!(!state.to_string().contains("secret"));
        assert_eq!(STATE.lock().unwrap().phones[1].notes[0]["title"], "newer");

        handle("b", &mut notes, json!({"t": "niro-disconnected"})).await;
        let state = json!(*STATE.lock().unwrap());
        assert_eq!((&state["phones"][1]["connected"], &state["phones"][1]["status"]), (&json!(false), &Value::Null));
        assert_eq!(state["phones"][1]["name"], "POCO");
    }

    #[test]
    fn reads_the_paired_phones() {
        let dir = std::env::temp_dir().join(format!("niro-daemon-phones-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let (a, b) = ("a".repeat(64), "b".repeat(64));
        std::fs::write(dir.join("phone.json"), format!(r#"{{"key":"{a}","model":"M1","hosts":[]}}"#)).unwrap();
        std::fs::write(dir.join("phone-b.json"), format!(r#"{{"key":"{b}","model":"M2","name":"POCO","last":"192.168.1.128:47821"}}"#)).unwrap();
        std::fs::write(dir.join("key.pem"), "not a phone").unwrap();
        let all = paired(&dir);
        assert_eq!(all.iter().map(|p| (p.id(), p.name(), p.address())).collect::<Vec<_>>(),
            [(&a[..16], "M1", ""), (&b[..16], "POCO", "192.168.1.128")]);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn desktop_events_answer_the_phone() {
        let (_tx, events) = unbounded_channel();
        let shown = HashMap::from([("k".into(), (7, Value::Null))]);
        let mut notes = Notes { proxy: None, shown, icons: HashMap::new(), events };
        assert_eq!(notes.answer(7, "1".into()).unwrap(), json!({"t": "notif-action", "key": "k", "i": 1}));
        assert!(notes.answer(9, String::new()).is_none(), "one no longer shown");
        assert_eq!(notes.answer(7, String::new()).unwrap(), json!({"t": "notif-dismiss", "key": "k"}));
        assert!(notes.answer(7, String::new()).is_none());
    }
}
