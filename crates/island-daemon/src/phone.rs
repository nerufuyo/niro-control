// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Niro Phone in the island. While a phone is paired (`niro-phone pair`), island-daemon runs
//! `niro-phone run`, a separate program (AGPL, a port of Nearside) that keeps the link to the Niro
//! phone app, and talks to it in JSON lines. The phone's notifications become the desktop's, with
//! their buttons; closing one here closes it on the phone. Text copied here goes to the phone (from
//! Clipboard1.AddText, so secrets the history refuses never leave); the phone's clips go to GNOME
//! Shell alone (`Clip`), which puts them on the clipboard. `State` has the phone's battery, network
//! and what it plays.

use std::collections::HashMap;
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use futures_util::StreamExt;
use log::{info, warn};
use serde_json::{Value, json};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use zbus::message::Header;
use zbus::names::BusName;
use zbus::object_server::{InterfaceRef, SignalEmitter};
use zbus::zvariant::Value as Variant;
use zbus::{Connection, fdo, interface};

use crate::caller::{shell_only, shell_owner};
use crate::clock::now_ms;

static TO_PHONE: OnceLock<UnboundedSender<Value>> = OnceLock::new();
/// The last clip the phone sent: when the shell reports it back as a copy, it isn't echoed.
static FROM_PHONE: Mutex<String> = Mutex::new(String::new());

/// Text copied on this computer (and kept by the clipboard history): to the phone, if one is linked.
pub fn copied(text: &str) {
    if *FROM_PHONE.lock().unwrap() == text {
        return;
    }
    if let Some(tx) = TO_PHONE.get() {
        let _ = tx.send(json!({"t": "clip", "text": text, "ts": now_ms()}));
    }
}

#[derive(Default)]
pub struct PhoneService {
    state: Value,
}

impl PhoneService {
    pub fn new() -> (PhoneService, UnboundedReceiver<Value>) {
        let (tx, rx) = unbounded_channel();
        let _ = TO_PHONE.set(tx);
        (PhoneService { state: json!({"paired": paired_model(), "connected": false}) }, rx)
    }
}

#[interface(name = "org.niro.island.Phone1")]
impl PhoneService {
    /// `{paired, connected, status, media}`: `paired` is the phone's model or null; `status` is
    /// `{battery, charging, network, signal, wifi}` or null; `media` is `{app, title, artist, playing,
    /// pos, dur}` or null. Nothing private.
    #[zbus(property)]
    fn state(&self) -> String {
        self.state.to_string()
    }

    /// A message to the phone app, as JSON (`{"t":"media-cmd","cmd":"pause"}`). GNOME Shell only.
    async fn send(
        &self,
        message: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        let msg: Value = serde_json::from_str(message).map_err(|e| fdo::Error::InvalidArgs(e.to_string()))?;
        if !msg.is_object() || !msg["t"].is_string() {
            return Err(fdo::Error::InvalidArgs("a JSON object with \"t\"".into()));
        }
        TO_PHONE.get().map(|tx| tx.send(msg));
        Ok(())
    }

    /// Text from the phone, for the clipboard. Sent to GNOME Shell alone.
    #[zbus(signal)]
    async fn clip(emitter: &SignalEmitter<'_>, text: &str) -> zbus::Result<()>;
}

fn config_dir() -> PathBuf {
    dirs::config_dir().unwrap_or_default().join("niro-control/phone")
}

/// The paired phone's model, from `niro-phone`'s own file.
fn paired_model() -> Option<String> {
    let v: Value = serde_json::from_slice(&std::fs::read(config_dir().join("phone.json")).ok()?).ok()?;
    v["model"].as_str().map(str::to_owned)
}

/// `niro-phone` beside island-daemon (installed together), else on the PATH.
fn program() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|exe| Some(exe.parent()?.join("niro-phone")))
        .filter(|p| p.exists())
        .unwrap_or_else(|| PathBuf::from("niro-phone"))
}

/// Keeps `niro-phone run` going while a phone is paired, and handles what it says.
pub async fn run(phone: InterfaceRef<PhoneService>, session: Connection, mut to_phone: UnboundedReceiver<Value>) {
    let mut notes = Notes::new(&session).await;
    loop {
        set(&phone, |s| s["paired"] = json!(paired_model())).await;
        if paired_model().is_none() {
            // shortcut: pairing is `niro-phone pair` for now; polled until the island has a pairing page.
            tokio::time::sleep(Duration::from_secs(30)).await;
            continue;
        }
        let child = tokio::process::Command::new(program())
            .arg("run")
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
            tokio::select! {
                line = lines.next_line() => {
                    let Ok(Some(line)) = line else { break };
                    if let Ok(msg) = serde_json::from_str::<Value>(&line) {
                        handle(&phone, &mut notes, msg).await;
                    }
                }
                Some(msg) = to_phone.recv() => {
                    let mut line = msg.to_string();
                    line.push('\n');
                    if stdin.write_all(line.as_bytes()).await.is_err() { break }
                }
                Some((id, action)) = notes.events.recv() => {
                    if let Some(msg) = notes.answer(id, action) {
                        let mut line = msg.to_string();
                        line.push('\n');
                        if stdin.write_all(line.as_bytes()).await.is_err() { break }
                    }
                }
            }
        }
        let _ = child.kill().await;
        info!("phone: niro-phone ended");
        notes.clear().await;
        set(&phone, |s| {
            s["connected"] = json!(false);
            s["status"] = Value::Null;
            s["media"] = Value::Null;
        })
        .await;
        tokio::time::sleep(Duration::from_secs(10)).await;
    }
}

async fn set(phone: &InterfaceRef<PhoneService>, change: impl FnOnce(&mut Value)) {
    let mut p = phone.get_mut().await;
    let before = p.state.clone();
    change(&mut p.state);
    if p.state != before {
        let _ = p.state_changed(phone.signal_emitter()).await;
    }
}

async fn handle(phone: &InterfaceRef<PhoneService>, notes: &mut Notes, msg: Value) {
    match msg["t"].as_str().unwrap_or_default() {
        "hello" => {
            info!("phone: linked to {}", msg["model"].as_str().unwrap_or("?"));
            set(phone, |s| s["connected"] = json!(true)).await;
            // As Nearside on every connection: no app muted here, and what plays wanted.
            for m in [json!({"t": "notif-filter", "muted": []}), json!({"t": "media-watch", "on": true})] {
                TO_PHONE.get().map(|tx| tx.send(m));
            }
        }
        "niro-disconnected" => {
            notes.clear().await;
            set(phone, |s| {
                s["connected"] = json!(false);
                s["status"] = Value::Null;
                s["media"] = Value::Null;
            })
            .await;
        }
        "phone-status" => {
            let status = json!({
                "battery": msg["battery"], "charging": msg["charging"], "network": msg["network"],
                "signal": msg["signal"], "wifi": msg["wifi"],
            });
            set(phone, |s| s["status"] = status).await;
        }
        "media" => {
            let media = if msg["none"] == true {
                Value::Null
            } else {
                json!({"app": msg["app"], "title": msg["title"], "artist": msg["artist"], "playing": msg["playing"],
                       "pos": msg["pos"], "dur": msg["dur"]})
            };
            set(phone, |s| s["media"] = media).await;
        }
        "clip" | "shared-text" => {
            let Some(text) = msg["text"].as_str().filter(|t| !t.is_empty()) else { return };
            *FROM_PHONE.lock().unwrap() = text.to_owned();
            if let Some(shell) = shell_owner(phone.signal_emitter().connection()).await
                && let Ok(dest) = BusName::try_from(shell)
            {
                let _ = PhoneService::clip(&phone.signal_emitter().clone().set_destination(dest), text).await;
            }
        }
        "notif" => notes.show(&msg).await,
        "notif-removed" => {
            if let Some(key) = msg["key"].as_str() {
                notes.close(key).await;
            }
        }
        "notif-active" => {
            let keys: Vec<&str> = msg["keys"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
            let gone: Vec<String> = notes.shown.keys().filter(|k| !keys.contains(&k.as_str())).cloned().collect();
            for key in gone {
                notes.close(&key).await;
            }
        }
        _ => {}
    }
}

/// The phone's notifications on the desktop, through org.freedesktop.Notifications.
struct Notes {
    proxy: Option<zbus::Proxy<'static>>,
    /// Phone key → desktop id.
    shown: HashMap<String, u32>,
    /// What came back from the desktop: (id, action), action "" for closed by the user.
    events: UnboundedReceiver<(u32, String)>,
    /// Desktop ids we closed ourselves, whose NotificationClosed isn't the user's.
    closing: Vec<u32>,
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
                return Notes { proxy, shown: HashMap::new(), events, closing: Vec::new() };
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
        Notes { proxy, shown: HashMap::new(), events, closing: Vec::new() }
    }

    async fn show(&mut self, msg: &Value) {
        let (Some(proxy), Some(key)) = (&self.proxy, msg["key"].as_str()) else { return };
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
        if let Some(image) = msg["icon"].as_str().and_then(image_data) {
            hints.insert("image-data", image);
        }
        if msg["quiet"] == true {
            hints.insert("suppress-sound", Variant::from(true));
        }
        let replaces = self.shown.get(key).copied().unwrap_or(0);
        let app = msg["app"].as_str().unwrap_or("Phone");
        let reply: zbus::Result<u32> = proxy
            .call(
                "Notify",
                &(app, replaces, "phone", msg["title"].as_str().unwrap_or(""), msg["text"].as_str().unwrap_or(""), actions, hints, -1i32),
            )
            .await;
        match reply {
            Ok(id) => {
                self.shown.insert(key.to_owned(), id);
            }
            Err(e) => warn!("phone: a notification wasn't shown: {e}"),
        }
    }

    async fn close(&mut self, key: &str) {
        let (Some(proxy), Some(id)) = (&self.proxy, self.shown.remove(key)) else { return };
        self.closing.push(id);
        let _: zbus::Result<()> = proxy.call("CloseNotification", &(id,)).await;
    }

    async fn clear(&mut self) {
        let keys: Vec<String> = self.shown.keys().cloned().collect();
        for key in keys {
            self.close(&key).await;
        }
    }

    /// The phone's answer to a desktop event: a button pressed, or dismissed by the user.
    fn answer(&mut self, id: u32, action: String) -> Option<Value> {
        if let Some(i) = self.closing.iter().position(|c| *c == id) {
            self.closing.swap_remove(i);
            return None;
        }
        let key = self.shown.iter().find(|(_, v)| **v == id).map(|(k, _)| k.clone())?;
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
    let png = base64(b64)?;
    let img = image::load_from_memory_with_format(&png, image::ImageFormat::Png).ok()?.to_rgba8();
    let (w, h) = (img.width() as i32, img.height() as i32);
    Some(Variant::from((w, h, w * 4, true, 8i32, 4i32, img.into_raw())))
}

/// Standard base64, padding optional; None on anything else.
fn base64(s: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(s.len() * 3 / 4);
    let (mut acc, mut bits) = (0u32, 0);
    for c in s.bytes().filter(|c| !c.is_ascii_whitespace() && *c != b'=') {
        let v = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return None,
        } as u32;
        acc = acc << 6 | v;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_decodes() {
        assert_eq!(base64("aGVsbG8=").unwrap(), b"hello");
        assert_eq!(base64("aGVsbG8").unwrap(), b"hello");
        assert_eq!(base64("").unwrap(), b"");
        assert!(base64("a$==").is_none());
    }

    #[test]
    fn copies_from_the_phone_are_not_echoed() {
        let (tx, mut rx) = unbounded_channel();
        TO_PHONE.set(tx).expect("only this test sets it");
        *FROM_PHONE.lock().unwrap() = "from phone".into();
        copied("from phone");
        copied("typed here");
        assert_eq!(rx.try_recv().unwrap()["text"], "typed here");
        assert!(rx.try_recv().is_err());
    }

    #[test]
    fn desktop_events_answer_the_phone() {
        let (_tx, events) = unbounded_channel();
        let mut notes = Notes { proxy: None, shown: HashMap::from([("k".into(), 7)]), events, closing: vec![9] };
        assert_eq!(notes.answer(7, "1".into()).unwrap(), json!({"t": "notif-action", "key": "k", "i": 1}));
        assert!(notes.answer(9, String::new()).is_none(), "one we closed ourselves");
        assert_eq!(notes.answer(7, String::new()).unwrap(), json!({"t": "notif-dismiss", "key": "k"}));
        assert!(notes.answer(7, String::new()).is_none());
    }
}
