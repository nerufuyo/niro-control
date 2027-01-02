// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! `org.niro.island.Devices1`: the paired devices and the pairing code, for the island and the panel. The
//! methods answer GNOME Shell only. The code is returned by `StartPairing` and is not a property, which any
//! program on the bus could read; the properties hold what is safe to show, and never a key.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Instant;

use log::{info, warn};
use serde_json::{Value, json};
use tokio::sync::{Notify, mpsc, oneshot};
use zbus::message::Header;
use zbus::object_server::{InterfaceRef, SignalEmitter};
use zbus::{Connection, fdo, interface};

use super::enroll::Offer;
use super::pair::{LIFETIME, Pairing};
use super::paired::{PairedDevices, Screen};
use super::proto::{Face, FromDevice, Kind, ToDevice};
use crate::clock::{now_ms, wait_until};
use crate::store::Store;

/// The longest a device name or id may be.
const MAX_TEXT: usize = 64;

/// The pairing code that is open, and when it ends by the wall clock.
pub(super) struct Active {
    pub(super) pairing: Pairing,
    pub(super) expires_ms: i64,
}

/// A device that asked to pair and waits for the user's answer.
pub(super) struct Pending {
    pub(super) offer: Offer,
    answer: oneshot::Sender<bool>,
}

/// A live connection's way to be sent a message.
struct Live {
    id: u64,
    device_id: String,
    outbox: mpsc::UnboundedSender<ToDevice>,
}

/// How many of the AIs' reports a device's AI page holds (`told` in the firmware's `screen.h`).
const TOLD: usize = 3;

/// The paired devices and the pairing in progress.
pub struct DeviceService {
    pub(super) devices: PairedDevices,
    store: Store<PairedDevices>,
    pub(super) pairing: Option<Active>,
    pub(super) request: Option<Pending>,
    connections: Vec<Live>,
    status: HashMap<String, Value>,
    next_connection: u64,
    /// The port the socket listens on, while it does.
    pub(super) port: Option<u16>,
    /// Wakes the loop that closes an ended code.
    pub(super) wake: Arc<Notify>,
    /// Wakes the loop that listens for devices, when what it wants changes.
    pub(super) hub: Arc<Notify>,
    /// Do Not Disturb is on: the slime sleeps, and only what is urgent is shown (see `set_quiet`).
    quiet: bool,
    /// The AIs' last reports, one for each session, oldest first, with when they came: for a device that connects later.
    told: Vec<(Instant, ToDevice)>,
    /// Until when the user may start the lesson they asked for, or while it goes on (see `lesson.rs`).
    lesson: Option<Instant>,
    /// Where the clips of a lesson are kept.
    pub(super) clips: PathBuf,
    /// Where new firmware is put for the devices (see `update.rs`).
    pub(super) firmware: PathBuf,
}

impl DeviceService {
    /// Loads the paired devices saved last time.
    pub fn load() -> Self {
        Self::with_store(Store::new("devices"))
    }

    pub(super) fn with_store(mut store: Store<PairedDevices>) -> Self {
        let devices = store.load();
        Self {
            firmware: store.path().with_file_name(super::update::FILE),
            clips: store.path().with_file_name(super::lesson::FOLDER),
            devices,
            store,
            pairing: None,
            request: None,
            connections: Vec::new(),
            status: HashMap::new(),
            next_connection: 0,
            quiet: false,
            told: Vec::new(),
            lesson: None,
            port: None,
            wake: Arc::default(),
            hub: Arc::default(),
        }
    }

    /// Tells both loops that something they watch changed.
    fn poke(&self) {
        self.wake.notify_one();
        self.hub.notify_one();
    }

    /// Opens a new pairing code, replacing one that was open, and returns it.
    pub(super) fn open_pairing(&mut self) -> String {
        let pairing = Pairing::start(Instant::now());
        let code = pairing.code().to_owned();
        self.pairing = Some(Active {
            pairing,
            expires_ms: now_ms() + LIFETIME.as_millis() as i64,
        });
        self.poke();
        code
    }

    /// Closes the pairing code; true when one was open.
    fn close_pairing(&mut self) -> bool {
        let was = self.pairing.take().is_some();
        self.poke();
        was
    }

    /// Whether a code is open and still takes tries.
    pub(super) fn pairing_open(&self) -> bool {
        self.pairing
            .as_ref()
            .is_some_and(|active| active.pairing.open(Instant::now()) && now_ms() < active.expires_ms)
    }

    /// Drops a code that ended (time, tries or use); true when there was one to drop.
    pub(super) fn expire(&mut self) -> bool {
        let ended = self.pairing.as_ref().is_some_and(|active| {
            now_ms() >= active.expires_ms || !active.pairing.open(Instant::now())
        });
        if ended {
            self.pairing = None;
            self.poke();
        }
        ended
    }

    /// A device whose key exchange succeeded and that the user allowed: pairs it with a new key. The
    /// code is spent. None when no code is open or the device's id or name is not acceptable.
    pub(crate) fn complete_pairing(&mut self, device_id: &str, name: &str) -> Option<String> {
        if !self.pairing_open() {
            return None;
        }
        let device_id = text(device_id)?;
        let name = text(name)?;
        let key = self.devices.add(&device_id, &name, now_ms());
        self.store.save(&self.devices);
        if let Some(active) = self.pairing.as_mut() {
            active.pairing.spend();
        }
        self.poke();
        Some(key)
    }

    /// Whether the daemon should be listening: a device is paired, or a code is open.
    pub(super) fn listening_wanted(&self) -> bool {
        !self.devices.devices.is_empty() || self.pairing_open()
    }

    /// A device tries the code: counts the try and gives the code for the key exchange. None when no code
    /// is open or its tries are used.
    pub(super) fn try_code(&mut self) -> Option<String> {
        let active = self.pairing.as_mut()?;
        let code = active.pairing.attempt(Instant::now()).ok()?.to_owned();
        Some(code)
    }

    /// This daemon's id, made on first use.
    pub(super) fn daemon_id(&mut self) -> String {
        let (id, fresh) = self.devices.ensure_daemon_id();
        if fresh {
            self.store.save(&self.devices);
        }
        id
    }

    /// A device asks to pair: the user is asked. None when another device already waits.
    pub(super) fn begin_request(&mut self, offer: Offer) -> Option<oneshot::Receiver<bool>> {
        if self.request.is_some() {
            return None;
        }
        let (answer, receiver) = oneshot::channel();
        self.request = Some(Pending { offer, answer });
        Some(receiver)
    }

    /// The question is over, answered or not.
    pub(super) fn end_request(&mut self) {
        self.request = None;
    }

    /// The user's answer to the device that waits; false when none waits.
    pub(super) fn answer_request(&mut self, allow: bool) -> bool {
        match self.request.take() {
            Some(pending) => {
                let _ = pending.answer.send(allow);
                true
            }
            None => false,
        }
    }

    /// A device connected: it can now be sent messages. Returns the connection's number.
    pub(super) fn connected(
        &mut self,
        device_id: &str,
        outbox: mpsc::UnboundedSender<ToDevice>,
    ) -> u64 {
        self.next_connection += 1;
        let id = self.next_connection;
        self.connections.push(Live {
            id,
            device_id: device_id.to_owned(),
            outbox,
        });
        id
    }

    /// A connection ended; the device is offline when it was its last.
    pub(super) fn disconnected(&mut self, connection: u64) {
        self.connections.retain(|c| c.id != connection);
    }

    /// What a device last said about itself.
    pub(super) fn record_status(&mut self, device_id: &str, status: &FromDevice) {
        if let FromDevice::Status {
            battery,
            charging,
            temp_c,
            rssi,
            fw,
        } = status
        {
            self.status.insert(
                device_id.to_owned(),
                json!({"battery": battery, "charging": charging, "temp_c": temp_c, "rssi": rssi, "fw": fw}),
            );
        }
    }

    /// What a device is to be told about its settings, as it connects and when they change.
    pub(super) fn config_for(&self, device_id: &str) -> Option<ToDevice> {
        let device = self.devices.find(device_id)?;
        Some(ToDevice::Config {
            volume: device.volume,
            brightness: device.brightness,
            language: device.language.clone(),
            wake: device.wake,
            screen: device.screen,
        })
    }

    /// Whether a device may wait for the keyword (and send its microphone for it).
    pub(super) fn wants_wake(&self, device_id: &str) -> bool {
        self.devices.find(device_id).is_some_and(|device| device.wake)
    }

    /// Whether the user asked for a lesson and may still start it. Once it goes on it stays wanted until `end_lesson`.
    pub(super) fn begin_lesson(&mut self) -> bool {
        let begins = self.lesson.is_some_and(|until| Instant::now() < until);
        if begins {
            self.lesson = Some(Instant::now() + super::lesson::ARMED * 30);
        }
        begins
    }

    /// Whether the lesson that goes on is still wanted.
    pub(super) fn lesson_wanted(&self) -> bool {
        self.lesson.is_some()
    }

    pub(super) fn end_lesson(&mut self) {
        self.lesson = None;
    }

    /// The language a device's questions are heard in when it names none.
    pub(super) fn language_for(&self, device_id: &str) -> String {
        self.devices.find(device_id).map(|device| device.language.clone()).unwrap_or_default()
    }

    /// Sends a message to the connections of one device.
    fn send_to(&self, device_id: &str, message: &ToDevice) {
        for connection in self.connections.iter().filter(|c| c.device_id == device_id) {
            let _ = connection.outbox.send(message.clone());
        }
    }

    /// Whether Do Not Disturb is on, for a device that connects while it is.
    pub(super) fn quiet(&self) -> bool {
        self.quiet
    }

    /// How many connections are open (for tests that wait for one to end).
    #[cfg(test)]
    pub(super) fn open_connections(&self) -> usize {
        self.connections.len()
    }

    fn online(&self, device_id: &str) -> bool {
        self.connections.iter().any(|c| c.device_id == device_id)
    }

    /// Sends a message to every device that is connected; returns how many it was queued for.
    pub(super) fn broadcast(&self, message: &ToDevice) -> usize {
        let kind = match message {
            ToDevice::Notify { kind, .. } => serde_json::to_value(kind).ok().and_then(|v| v.as_str().map(str::to_owned)),
            _ => None,
        };
        // Quiet: what is not urgent waits for the user to be free (it is not kept).
        if self.quiet && matches!(message, ToDevice::Notify { urgent: false, ago: None, .. }) {
            return 0;
        }
        self.connections
            .iter()
            // A notification of a kind the user turned off for this device is not sent to it.
            .filter(|c| kind.as_deref().is_none_or(|kind| self.devices.wants(&c.device_id, kind)))
            .filter(|c| c.outbox.send(message.clone()).is_ok())
            .count()
    }

    /// Whether a paired device shows notifications of `kind`.
    pub(super) fn any_wants(&self, kind: &str) -> bool {
        self.devices.devices.iter().any(|device| self.devices.wants(&device.device_id, kind))
    }

    /// Shows an AI's report on the devices and keeps it for their AI page, in place of its session's last one.
    pub(super) fn tell(&mut self, mut message: ToDevice) -> usize {
        let ToDevice::Notify { id, body, urgent, ago, .. } = &mut message else { return 0 };
        if let Some(at) = self.told.iter().position(|(_, told)| matches!(told, ToDevice::Notify { id: old, .. } if old == id)) {
            // It finished and now only waits: what it said is still the news.
            if let (_, ToDevice::Notify { body: said, urgent: false, .. }) = self.told.remove(at)
                && body == super::feed::WAITING
            {
                *body = said;
            }
        }
        if self.quiet && !*urgent {
            *ago = Some(0);
        }
        self.told.push((Instant::now(), message.clone()));
        self.told.drain(..self.told.len().saturating_sub(TOLD));
        self.broadcast(&message)
    }

    /// The AIs' last reports for a device that connects, oldest first.
    pub(super) fn told_to(&self, device_id: &str) -> Vec<ToDevice> {
        let told = self.told.iter().filter(|_| self.devices.wants(device_id, "agent"));
        told.map(|(at, message)| {
            let mut message = message.clone();
            if let ToDevice::Notify { ago, .. } = &mut message {
                *ago = Some(at.elapsed().as_secs());
            }
            message
        })
        .collect()
    }

    /// The device's key stops working and its connections are told to end.
    fn drop_connections(&mut self, device_id: &str) {
        for connection in self.connections.iter().filter(|c| c.device_id == device_id) {
            let _ = connection.outbox.send(ToDevice::Bye {
                reason: "forgotten".into(),
            });
        }
        self.status.remove(device_id);
    }

    /// Who waits for the user's answer, for the island.
    pub(super) fn request_json(&self) -> String {
        match &self.request {
            Some(pending) => json!({
                "pending": true,
                "device_id": pending.offer.device_id,
                "name": pending.offer.name,
            }),
            None => json!({"pending": false}),
        }
        .to_string()
    }

    /// How many tries the open code has had.
    #[cfg(test)]
    pub(super) fn pairing_tries(&self) -> u8 {
        self.pairing.as_ref().map_or(0, |active| active.pairing.tries())
    }

    /// What `Forget` does, without the bus.
    #[cfg(test)]
    pub(super) fn forget_for_test(&mut self, device_id: &str) {
        assert!(self.devices.forget(device_id));
        self.drop_connections(device_id);
        self.poke();
    }

    /// The devices, without their keys.
    pub(super) fn devices_json(&self) -> String {
        let list: Vec<_> = self
            .devices
            .devices
            .iter()
            .map(|device| {
                json!({
                    "device_id": device.device_id,
                    "name": device.name,
                    "paired_at_ms": device.paired_at_ms,
                    "online": self.online(&device.device_id),
                    "status": self.status.get(&device.device_id),
                    "muted": device.muted,
                    "volume": device.volume,
                    "brightness": device.brightness,
                    "language": device.language,
                    "wake": device.wake,
                    "screen": device.screen,
                })
            })
            .collect();
        serde_json::to_string(&list).unwrap_or_default()
    }

    /// Whether a code is open, and until when. Never the code.
    fn pairing_json(&self) -> String {
        match self.pairing.as_ref().filter(|_| self.pairing_open()) {
            Some(active) => json!({"active": true, "expires_at_ms": active.expires_ms}),
            None => json!({"active": false, "expires_at_ms": 0}),
        }
        .to_string()
    }
}

/// The face a name means.
fn face_named(name: &str) -> Option<Face> {
    serde_json::from_value(Value::String(name.to_owned())).ok()
}

/// A trimmed id or name: not empty, not long, no control characters.
pub(super) fn text(value: &str) -> Option<String> {
    let value = value.trim();
    let fine = !value.is_empty()
        && value.chars().count() <= MAX_TEXT
        && !value.chars().any(char::is_control);
    fine.then(|| value.to_owned())
}

#[interface(name = "org.niro.island.Devices1")]
impl DeviceService {
    /// Opens a pairing code (6 digits, two minutes, five tries) and returns it for the island to show.
    /// GNOME Shell only.
    async fn start_pairing(
        &mut self,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<String> {
        crate::caller::shell_only(connection, &header).await?;
        let code = self.open_pairing();
        self.pairing_changed(&emitter).await?;
        Ok(code)
    }

    /// Closes the pairing code. GNOME Shell only.
    async fn cancel_pairing(
        &mut self,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if self.close_pairing() {
            self.pairing_changed(&emitter).await?;
        }
        Ok(())
    }

    /// Renames a paired device. GNOME Shell only.
    async fn rename(
        &mut self,
        device_id: &str,
        name: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        let name = text(name)
            .ok_or_else(|| fdo::Error::InvalidArgs("a device name is 1 to 64 characters".into()))?;
        if !self.devices.rename(device_id, &name) {
            return Err(fdo::Error::InvalidArgs(format!(
                "no device `{device_id}` is paired"
            )));
        }
        self.store.save(&self.devices);
        Ok(self.devices_changed(&emitter).await?)
    }

    /// Turns the notifications of one kind (`agent`, `reminder`, `meeting`, `battery`, `system`) on or off for a device.
    /// GNOME Shell only.
    async fn set_kind(
        &mut self,
        device_id: &str,
        kind: &str,
        on: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        serde_json::from_value::<Kind>(Value::String(kind.to_owned()))
            .map_err(|_| fdo::Error::InvalidArgs(format!("unknown kind `{kind}`")))?;
        if !self.devices.set_kind(device_id, kind, on) {
            return Err(fdo::Error::InvalidArgs(format!("no device `{device_id}` is paired")));
        }
        self.store.save(&self.devices);
        Ok(self.devices_changed(&emitter).await?)
    }

    /// Sets a device's loudness (0 to 100, 0 is mute), screen brightness (5 to 100) and language (codes like `id,en`, or
    /// empty for this computer's); the device is told at once. GNOME Shell only.
    async fn set_config(
        &mut self,
        device_id: &str,
        volume: u32,
        brightness: u32,
        language: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if volume > 100 || !(5..=100).contains(&brightness) {
            return Err(fdo::Error::InvalidArgs("volume is 0 to 100 and brightness 5 to 100".into()));
        }
        if language.len() > 24 || !language.chars().all(|c| c.is_ascii_alphabetic() || c == ',') {
            return Err(fdo::Error::InvalidArgs("a language is codes like `id,en`".into()));
        }
        if !self.devices.set_config(device_id, volume as u8, brightness as u8, language) {
            return Err(fdo::Error::InvalidArgs(format!("no device `{device_id}` is paired")));
        }
        self.store.save(&self.devices);
        if let Some(config) = self.config_for(device_id) {
            self.send_to(device_id, &config);
        }
        Ok(self.devices_changed(&emitter).await?)
    }

    /// Sets how a device's screen behaves: the picture's quarter turns clockwise (0 to 3), the seconds without news or a
    /// button until it dims (0 is never), the percentage of the brightness left then (5 to 100), and the seconds until a page
    /// gives way to Home (0 is never). The device is told at once. GNOME Shell only.
    #[allow(clippy::too_many_arguments)]
    async fn set_screen(
        &mut self,
        device_id: &str,
        turn: u32,
        dim_after_s: u32,
        dim_to: u32,
        page_s: u32,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if turn > 3 || dim_after_s > 3600 || !(5..=100).contains(&dim_to) || page_s > 3600 {
            return Err(fdo::Error::InvalidArgs("turn is 0 to 3, the times up to 3600 seconds and what is left 5 to 100".into()));
        }
        let screen = Screen { turn: turn as u8, dim_after_s: dim_after_s as u16, dim_to: dim_to as u8, page_s: page_s as u16 };
        if !self.devices.set_screen(device_id, screen) {
            return Err(fdo::Error::InvalidArgs(format!("no device `{device_id}` is paired")));
        }
        self.store.save(&self.devices);
        if let Some(config) = self.config_for(device_id) {
            self.send_to(device_id, &config);
        }
        Ok(self.devices_changed(&emitter).await?)
    }

    /// Turns waiting for "Momo Niro" on or off for a device; it is told at once. While it is on the device sends its
    /// microphone to this computer, which listens for the keyword and keeps nothing. GNOME Shell only.
    async fn set_wake(
        &mut self,
        device_id: &str,
        on: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if !self.devices.set_wake(device_id, on) {
            return Err(fdo::Error::InvalidArgs(format!("no device `{device_id}` is paired")));
        }
        info!("{device_id} is {} to wait for \"Momo Niro\"", if on { "asked" } else { "no longer asked" });
        self.store.save(&self.devices);
        if let Some(config) = self.config_for(device_id) {
            self.send_to(device_id, &config);
        }
        Ok(self.devices_changed(&emitter).await?)
    }

    /// Asks for a lesson: the user says "Momo Niro" twenty times and the clips are kept for them alone (see `lesson.rs`).
    /// Any program may ask, for asking records nothing: it starts when the user holds VOL− on the device, within two minutes.
    async fn start_lesson(&mut self) -> fdo::Result<()> {
        let listening = self.connections.iter().any(|connection| self.wants_wake(&connection.device_id));
        if !listening {
            return Err(fdo::Error::Failed("no Niro Device is listening: connect it, and turn on Momo Niro in Island".into()));
        }
        self.lesson = Some(Instant::now() + super::lesson::ARMED);
        Ok(())
    }

    /// Ends the lesson, started or not.
    async fn stop_lesson(&mut self) {
        self.end_lesson();
    }

    /// How a lesson goes: JSON, numbers only.
    #[zbus(signal)]
    pub(super) async fn lesson(emitter: &SignalEmitter<'_>, report: &str) -> zbus::Result<()>;

    /// Do Not Disturb, from the island: every device's slime goes to sleep (and wakes when it ends), and notifications that
    /// are not urgent are not shown meanwhile. GNOME Shell only.
    async fn set_quiet(
        &mut self,
        quiet: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if self.quiet != quiet {
            self.quiet = quiet;
            self.broadcast(&ToDevice::Face {
                name: if quiet { Face::Sleepy } else { Face::Idle },
            });
        }
        Ok(())
    }

    /// A button on a device was pressed: its number (0 UP, 1 BOOT, 2 DOWN) and `press`, `long` or `release`.
    /// UP is for talking and is not sent.
    #[zbus(signal)]
    pub(super) async fn button(emitter: &SignalEmitter<'_>, device_id: &str, id: u32, action: &str) -> zbus::Result<()>;

    /// Forgets a paired device: its key stops working. GNOME Shell only.
    async fn forget(
        &mut self,
        device_id: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if !self.devices.forget(device_id) {
            return Err(fdo::Error::InvalidArgs(format!(
                "no device `{device_id}` is paired"
            )));
        }
        self.drop_connections(device_id);
        self.store.save(&self.devices);
        self.poke();
        Ok(self.devices_changed(&emitter).await?)
    }

    /// The user's answer to a device that asks to pair. GNOME Shell only.
    async fn answer(
        &mut self,
        allow: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
    ) -> fdo::Result<()> {
        crate::caller::shell_only(connection, &header).await?;
        if !self.answer_request(allow) {
            return Err(fdo::Error::InvalidArgs("no device waits to pair".into()));
        }
        Ok(self.request_changed(&emitter).await?)
    }

    /// Shows a notification on every connected device; returns how many it reached. `kind` is one of
    /// `agent`, `reminder`, `meeting`, `battery`, `system`. GNOME Shell only.
    async fn notify(
        &self,
        kind: &str,
        title: &str,
        body: &str,
        urgent: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<u32> {
        crate::caller::shell_only(connection, &header).await?;
        let kind = serde_json::from_value::<Kind>(Value::String(kind.to_owned()))
            .map_err(|_| fdo::Error::InvalidArgs(format!("unknown kind `{kind}`")))?;
        let message = ToDevice::Notify {
            id: now_ms() as u64,
            kind,
            title: title.to_owned(),
            body: body.to_owned(),
            urgent,
            expire_ms: 30_000,
            from: String::new(),
            ago: None,
        };
        Ok(self.broadcast(&super::feed::fit(message)) as u32)
    }

    /// Sets the face on every connected device (`idle`, `listening`, `thinking`, `speaking`, `happy`, `alert`, `sleepy`,
    /// `sad`, `curious`, `love`); returns how many it reached. GNOME Shell only.
    async fn face(
        &self,
        name: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<u32> {
        crate::caller::shell_only(connection, &header).await?;
        let name = face_named(name).ok_or_else(|| fdo::Error::InvalidArgs(format!("unknown face `{name}`")))?;
        Ok(self.broadcast(&ToDevice::Face { name }) as u32)
    }

    /// JSON `{pending, device_id?, name?}`: a device that asks to pair and waits for `Answer`.
    #[zbus(property)]
    fn request(&self) -> String {
        self.request_json()
    }

    /// JSON array of `{device_id, name, paired_at_ms, online, status, muted}` (`muted`: the notification kinds turned off); never a key.
    #[zbus(property)]
    fn devices(&self) -> String {
        self.devices_json()
    }

    /// JSON `{active, expires_at_ms}`: whether a pairing code is open. Never the code.
    #[zbus(property)]
    fn pairing(&self) -> String {
        self.pairing_json()
    }
}

/// Closes the pairing code when its time is up, and tells the island.
pub async fn run(iface: InterfaceRef<DeviceService>) {
    let wake = iface.get().await.wake.clone();
    loop {
        let deadline = iface
            .get()
            .await
            .pairing
            .as_ref()
            .map(|active| active.expires_ms);
        if !wait_until(deadline, &wake).await {
            continue;
        }
        let mut service = iface.get_mut().await;
        if service.expire()
            && let Err(err) = service.pairing_changed(iface.signal_emitter()).await {
                warn!("could not tell that the pairing code ended: {err}");
            }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MAC: &str = "10:b4:1d:e9:9d:34";

    fn service(name: &str) -> (DeviceService, PathBuf) {
        let dir = std::env::temp_dir().join(format!("niro-devices-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("devices.json");
        (DeviceService::with_store(Store::at(path)), dir)
    }

    #[test]
    fn nothing_pairs_without_an_open_code() {
        let (mut service, dir) = service("closed");
        assert_eq!(service.complete_pairing(MAC, "Desk"), None);
        assert!(service.devices.devices.is_empty());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_muted_kind_is_not_sent_to_that_device_only() {
        let (mut service, _dir) = service("muted-kind");
        service.devices.add(MAC, "Desk", 1);
        let (outbox, mut received) = mpsc::unbounded_channel();
        service.connected(MAC, outbox);
        let notice = |kind| ToDevice::Notify { id: 1, kind, title: "t".into(), body: "b".into(), urgent: false, expire_ms: 1, from: String::new(), ago: None };
        assert_eq!(service.broadcast(&notice(Kind::Agent)), 1);
        service.devices.set_kind(MAC, "agent", false);
        assert_eq!(service.broadcast(&notice(Kind::Agent)), 0);
        assert_eq!(service.broadcast(&notice(Kind::Battery)), 1);
        // Faces and the rest are not notifications: they always go.
        assert_eq!(service.broadcast(&ToDevice::Pong), 1);
        assert!(received.try_recv().is_ok());
    }

    #[test]
    fn an_ai_s_last_reports_wait_for_a_device_that_connects_later() {
        let (mut service, dir) = service("told");
        let report = |id, body: &str, urgent| ToDevice::Notify {
            id, kind: Kind::Agent, title: format!("s{id}"), body: body.into(), urgent, expire_ms: 1, from: String::new(), ago: None,
        };
        service.open_pairing();
        service.complete_pairing("aa:bb:cc:dd:ee:01", "Desk").unwrap();
        for id in 1..=4 {
            assert_eq!(service.tell(report(id, "Fixed it.", false)), 0);
        }
        // Only waiting after it finished: its result stays, now urgent, and it is the newest.
        service.tell(report(2, crate::device::feed::WAITING, true));
        let told = service.told_to("aa:bb:cc:dd:ee:01");
        let ids: Vec<_> = told.iter().map(|m| match m { ToDevice::Notify { id, body, ago, .. } => (*id, body.as_str(), *ago), _ => panic!() }).collect();
        assert_eq!(ids, [(3, "Fixed it.", Some(0)), (4, "Fixed it.", Some(0)), (2, "Fixed it.", Some(0))]);
        service.devices.set_kind("aa:bb:cc:dd:ee:01", "agent", false);
        assert!(service.told_to("aa:bb:cc:dd:ee:01").is_empty() && !service.any_wants("agent"));
        // While quiet a result only goes to the page.
        service.devices.set_kind("aa:bb:cc:dd:ee:01", "agent", true);
        let (outbox, mut inbox) = tokio::sync::mpsc::unbounded_channel();
        service.connected("aa:bb:cc:dd:ee:01", outbox);
        service.quiet = true;
        assert_eq!(service.tell(report(5, "Done.", false)), 1);
        assert!(matches!(inbox.try_recv().unwrap(), ToDevice::Notify { ago: Some(0), .. }));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn while_quiet_only_what_is_urgent_is_shown() {
        let (mut service, _dir) = service("quiet");
        service.devices.add(MAC, "Desk", 1);
        let (outbox, _received) = mpsc::unbounded_channel();
        service.connected(MAC, outbox);
        let notice = |urgent| ToDevice::Notify { id: 1, kind: Kind::Agent, title: "t".into(), body: "b".into(), urgent, expire_ms: 1, from: String::new(), ago: None };
        service.quiet = true;
        assert_eq!(service.broadcast(&notice(false)), 0);
        assert_eq!(service.broadcast(&notice(true)), 1);
        service.quiet = false;
        assert_eq!(service.broadcast(&notice(false)), 1);
    }

    #[test]
    fn a_code_pairs_one_device_and_is_spent() {
        let (mut service, dir) = service("spent");
        let code = service.open_pairing();
        assert_eq!(code.len(), 6);
        let key = service.complete_pairing(MAC, "Desk").expect("paired");
        assert!(service.devices.key_matches(MAC, &key));
        // The same code cannot pair a second device.
        assert_eq!(service.complete_pairing("aa:bb", "Other"), None);
        assert_eq!(service.devices.devices.len(), 1);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_new_code_replaces_the_old_one() {
        let (mut service, dir) = service("replace");
        let first = service.open_pairing();
        let second = service.open_pairing();
        assert_eq!(service.pairing.as_ref().unwrap().pairing.code(), second);
        assert!(service.pairing_open());
        let _ = first;
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn cancelling_closes_the_code() {
        let (mut service, dir) = service("cancel");
        service.open_pairing();
        assert!(service.close_pairing());
        assert!(!service.close_pairing());
        assert_eq!(service.complete_pairing(MAC, "Desk"), None);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_code_past_its_time_is_dropped() {
        let (mut service, dir) = service("late");
        service.open_pairing();
        service.pairing.as_mut().unwrap().expires_ms = now_ms() - 1;
        assert!(!service.pairing_open());
        assert_eq!(service.complete_pairing(MAC, "Desk"), None);
        assert!(service.expire());
        assert!(service.pairing.is_none());
        assert!(!service.expire());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_face_is_known_by_its_name() {
        assert_eq!(face_named("happy"), Some(Face::Happy));
        assert_eq!(face_named("sleepy"), Some(Face::Sleepy));
        assert_eq!(face_named("Happy"), None);
        assert_eq!(face_named("waking"), None);
        assert_eq!(face_named(""), None);
    }

    #[test]
    fn bad_ids_and_names_are_refused() {
        let (mut service, dir) = service("text");
        service.open_pairing();
        assert_eq!(service.complete_pairing("", "Desk"), None);
        assert_eq!(service.complete_pairing(MAC, "  "), None);
        assert_eq!(service.complete_pairing(MAC, "line\nbreak"), None);
        assert_eq!(service.complete_pairing(MAC, &"x".repeat(65)), None);
        // Refusing a device does not spend the code.
        assert!(service.complete_pairing(MAC, " Desk ").is_some());
        assert_eq!(service.devices.find(MAC).map(|d| d.name.as_str()), Some("Desk"));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn the_properties_never_show_the_code_or_a_key() {
        let (mut service, dir) = service("secret");
        let code = service.open_pairing();
        let key = service.complete_pairing(MAC, "Desk").unwrap();
        service.open_pairing();
        let code2 = service.pairing.as_ref().unwrap().pairing.code().to_owned();
        let shown = format!("{}{}", service.pairing_json(), service.devices_json());
        for secret in [&code, &code2, &key] {
            assert!(!shown.contains(secret.as_str()), "{shown}");
        }
        assert!(service.pairing_json().contains("\"active\":true"));
        assert!(service.devices_json().contains(MAC));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn devices_come_back_after_a_restart() {
        let (mut service, dir) = service("restart");
        service.open_pairing();
        let key = service.complete_pairing(MAC, "Desk").unwrap();
        service.store.save_now(&service.devices);
        let mut again = DeviceService::with_store(Store::at(dir.join("devices.json")));
        assert!(again.devices.key_matches(MAC, &key));
        assert!(again.pairing.is_none());
        let _ = again.close_pairing();
        let _ = std::fs::remove_dir_all(dir);
    }
}
