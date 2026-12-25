// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! What the daemon already knows (an AI that needs the user, a low battery) on its way to the Niro Devices.
//! Other modules call [`push`] and forget it; [`run`] hands each message to every connected device.
//! With no device paired nothing is kept and nothing is sent.

use std::hash::{Hash, Hasher};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use zbus::object_server::InterfaceRef;

use super::proto::{Kind, ToDevice};
use super::service::DeviceService;
use crate::agents::Event;
use crate::agents::session::{self, Session};
use crate::system::SystemEvent;

static FEED: OnceLock<UnboundedSender<Fed>> = OnceLock::new();

enum Fed {
    Message(ToDevice),
    Agent(Event),
}

/// How long a notification stays on the device's screen.
const SHOWN_MS: u64 = 30_000;
/// The most a message may be: `LINK_PAYLOAD_MAX` in the firmware's `link.h`, less what `ago` may add.
const MOST: usize = 1024 - 32;
/// What stands for an AI's words when it only waits: [`DeviceService::tell`] puts back what it said before.
pub(super) const WAITING: &str = "Is waiting for you";

fn feed(what: Fed) {
    if let Some(feed) = FEED.get() {
        let _ = feed.send(what);
    }
}

/// Sends `message` to every connected device; does nothing before [`run`] has started.
pub fn push(message: ToDevice) {
    feed(Fed::Message(message));
}

/// Shows an AI's report on the devices, with its session's name and what it said.
pub fn push_agent(event: Event) {
    feed(Fed::Agent(event));
}

/// An AI's report as the device shows it: the session's name (else the project's, else the AI's) over what it said or asks.
fn from_agent(event: &Event, session: Session) -> ToDevice {
    let who = match event.provider.as_str() {
        "claude" => "Claude",
        "codex" => "ChatGPT",
        "opencode" if session.model.to_lowercase().contains("deepseek") => "DeepSeek",
        "opencode" => "OpenCode",
        "grok" => "Grok",
        other => other,
    };
    let mut parts: Vec<&str> = [who, event.project.as_str(), session.name.as_str()].into_iter().filter(|part| !part.is_empty()).collect();
    let title = parts.pop().unwrap_or_default().to_owned();
    let said = if event.message.is_empty() { &session.said } else { &event.message };
    // Words, not the marks around them: the screen has one weight.
    let said = said.replace("**", "").replace('`', "");
    let said = said.trim_start_matches(['#', '>', ' ']);
    let done = event.kind == "done";
    let body = match event.kind.as_str() {
        "waiting" if said.is_empty() || said.ends_with("is waiting for your input") => WAITING,
        "permission" if said.is_empty() => "Needs your permission",
        "done" if said.is_empty() => "Finished",
        _ => said,
    };
    // One place on the device's AI page for each session, whatever it reports.
    let mut place = std::hash::DefaultHasher::new();
    (&event.provider, if event.session.is_empty() { &event.project } else { &event.session }).hash(&mut place);
    fit(ToDevice::Notify {
        id: place.finish() >> 32,
        kind: Kind::Agent,
        title,
        body: body.to_owned(),
        urgent: !done,
        expire_ms: SHOWN_MS,
        from: parts.join(" · "),
        ago: None,
    })
}

/// A change of the PC's battery, shown on the device; `None` for the rest.
pub fn from_system(event: &SystemEvent) -> Option<ToDevice> {
    match event {
        SystemEvent::BatteryLow { percent } => Some(notice(
            Kind::Battery,
            "PC battery low".into(),
            format!("{}% left", percent.round()),
            true,
        )),
        SystemEvent::BatteryFull => Some(notice(Kind::Battery, "PC battery full".into(), "Unplug the charger".into(), false)),
        _ => None,
    }
}

fn notice(kind: Kind, title: String, body: String, urgent: bool) -> ToDevice {
    fit(ToDevice::Notify {
        id: SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64),
        kind,
        title,
        body,
        urgent,
        expire_ms: SHOWN_MS,
        from: String::new(),
        ago: None,
    })
}

/// Cut to what a screen shows and a frame carries: a longer frame would end the connection.
pub(super) fn fit(mut message: ToDevice) -> ToDevice {
    let ToDevice::Notify { title, body, .. } = &mut message else { return message };
    *title = title.chars().take(80).collect();
    *body = body.chars().take(240).collect();
    while serde_json::to_vec(&message).is_ok_and(|json| json.len() > MOST) {
        let ToDevice::Notify { title, body, .. } = &mut message else { break };
        let longest = if body.len() > title.len() { body } else { title };
        for _ in 0..8 {
            longest.pop();
        }
        longest.push('…');
    }
    message
}

/// Starts the feed and serves it until the daemon ends.
pub async fn run(devices: InterfaceRef<DeviceService>) {
    let (send, mut messages): (_, UnboundedReceiver<Fed>) = unbounded_channel();
    if FEED.set(send).is_err() {
        return;
    }
    while let Some(message) = messages.recv().await {
        match message {
            Fed::Message(message) => {
                devices.get().await.broadcast(&message);
            }
            Fed::Agent(event) if devices.get().await.any_wants("agent") => {
                // Looking its session up may take a second: nothing else waits for it.
                let devices = devices.clone();
                tokio::spawn(async move {
                    let session = session::look(&event.provider, &event.session).await;
                    devices.get_mut().await.tell(from_agent(&event, session));
                });
            }
            Fed::Agent(_) => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn event(kind: &str, message: &str) -> Event {
        Event {
            provider: "claude".into(),
            kind: kind.into(),
            project: "niro".into(),
            message: message.into(),
            ..Event::default()
        }
    }

    fn named(name: &str) -> Session {
        Session { name: name.into(), ..Session::default() }
    }

    #[test]
    fn a_report_names_its_session_and_says_the_result() {
        let ToDevice::Notify { id, title, from, body, urgent, kind, .. } = from_agent(&event("done", "**Fixed** the `build`."), named("Repair CI")) else { panic!() };
        assert_eq!((title.as_str(), from.as_str(), body.as_str()), ("Repair CI", "Claude · niro", "Fixed the build."));
        assert_eq!((urgent, kind), (false, Kind::Agent));
        // The same session asking for something later has the same place, and is urgent.
        let ToDevice::Notify { id: later, body, urgent, .. } = from_agent(&event("permission", "Run rm?"), named("Repair CI")) else { panic!() };
        assert_eq!((later, body.as_str(), urgent), (id, "Run rm?", true));
    }

    #[test]
    fn without_a_name_or_words_it_still_says_who_and_what() {
        let ToDevice::Notify { title, from, body, .. } = from_agent(&event("done", ""), Session::default()) else { panic!() };
        assert_eq!((title.as_str(), from.as_str(), body.as_str()), ("niro", "Claude", "Finished"));
        let deep = Event { provider: "opencode".into(), kind: "done".into(), ..Event::default() };
        let session = Session { model: "deepseek/deepseek-chat".into(), said: "All links work.".into(), ..Session::default() };
        let ToDevice::Notify { title, from, body, .. } = from_agent(&deep, session) else { panic!() };
        assert_eq!((title.as_str(), from.as_str(), body.as_str()), ("DeepSeek", "", "All links work."));
    }

    #[test]
    fn a_long_one_still_fits_a_frame() {
        let long = Event { project: "😀".repeat(60), message: "\"😀".repeat(80), ..event("done", "") };
        let message = from_agent(&long, named(&"\\é".repeat(300)));
        assert!(serde_json::to_vec(&message).unwrap().len() <= MOST);
        let ToDevice::Notify { title, body, .. } = message else { panic!() };
        assert!(title.len() > 60 && body.len() > 60);
    }

    #[test]
    fn only_the_battery_reaches_the_device_from_the_system() {
        let ToDevice::Notify { body, urgent, .. } = from_system(&SystemEvent::BatteryLow { percent: 14.6 }).unwrap() else { panic!() };
        assert_eq!((body.as_str(), urgent), ("15% left", true));
        assert!(from_system(&SystemEvent::BatteryFull).is_some());
        assert!(from_system(&SystemEvent::Power { plugged: true, percent: 50.0 }).is_none());
    }

    #[test]
    fn pushing_before_the_feed_runs_is_harmless() {
        push(ToDevice::Pong);
    }
}
