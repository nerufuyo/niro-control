// SPDX-License-Identifier: GPL-3.0-or-later

//! Orca's agents, for the owner's phones and for the island. The phone's Agents screen asks every couple of
//! seconds while it is open, and types a prompt or a key into one. The island (`Orca1`) shows those at work,
//! and says while it does. All of it goes through Orca's own command line, so none of Orca's private protocol
//! is copied. Only a terminal an agent runs in is ever typed into.

use std::path::PathBuf;
use std::process::Stdio;
use std::time::{Duration, Instant, SystemTime};

use log::warn;
use serde_json::{Value, json};
use tokio::process::Command;
use tokio::sync::watch;
use zbus::message::Header;
use zbus::object_server::InterfaceRef;
use zbus::{Connection, fdo, interface};

use crate::caller::{shell_only, shell_owner, tell_shell};

/// Orca's command line tells nobody of a change, so the island's list is read again this often: with its page open,
/// with agents at work, and with none (a reading costs about 0.03 s of processor time).
const PAGE_OPEN: Duration = Duration::from_secs(2);
const AT_WORK: Duration = Duration::from_secs(5);
const NONE: Duration = Duration::from_secs(15);
/// Orca closed, its command line takes half a second of processor time to say so: it is asked again once Orca has
/// started (`started`), which is looked up this often, and now and then in case that file ever moves.
const CLOSED: Duration = Duration::from_secs(20);
const ASK_ANYWAY: Duration = Duration::from_secs(15 * 60);

/// `orca-ide`, never bare `orca`: outside Orca's terminals that is GNOME's screen reader.
fn program() -> PathBuf {
    dirs::home_dir().map(|h| h.join(".local/bin/orca-ide")).filter(|p| p.exists()).unwrap_or_else(|| "orca-ide".into())
}

pub fn installed() -> bool {
    program().is_absolute()
        || std::env::var_os("PATH").is_some_and(|p| std::env::split_paths(&p).any(|d| d.join("orca-ide").exists()))
}

/// The reply to a phone's `agents-get` or `agent-send`.
pub async fn answer(msg: &Value) -> Value {
    let pane = msg["pane"].as_str().unwrap_or_default();
    if msg["t"] == "agent-send" {
        return match send(pane, msg).await {
            Ok(()) => json!({"t": "agent-sent", "ok": true}),
            Err(e) => json!({"t": "agent-sent", "ok": false, "error": e}),
        };
    }
    view(pane).await.unwrap_or_else(|e| json!({"t": "agents", "pane": pane, "error": e}))
}

/// Runs `orca-ide <args> --json`: its `result`, or why not.
async fn cli(args: &[&str]) -> Result<Value, String> {
    let run = Command::new(program()).args(args).arg("--json").stdin(Stdio::null()).kill_on_drop(true).output();
    let out = tokio::time::timeout(Duration::from_secs(10), run)
        .await
        .map_err(|_| "Orca didn't answer".to_owned())?
        .map_err(|e| format!("Orca's command line didn't start: {e}"))?;
    let mut reply: Value = serde_json::from_slice(&out.stdout).map_err(|_| "Orca didn't answer".to_owned())?;
    if reply["ok"] != true {
        return Err(reply["error"]["message"].as_str().unwrap_or("Orca refused").to_owned());
    }
    Ok(reply["result"].take())
}

struct Agent {
    /// What the list shows of it.
    row: Value,
    prompt: String,
    last: String,
    /// The terminal it runs in; none for an agent opened as a chat, which can only be read.
    handle: Option<String>,
}

async fn load() -> Result<Vec<Agent>, String> {
    let (ps, terminals) = tokio::try_join!(
        cli(&["worktree", "ps", "--limit", "500"]),
        cli(&["terminal", "list", "--limit", "500"])
    )?;
    Ok(agents(&ps, &terminals))
}

/// The agents of `worktree ps`, those waiting for the user first, then the working ones.
fn agents(ps: &Value, terminals: &Value) -> Vec<Agent> {
    let text = |v: &Value, max: usize| v.as_str().unwrap_or_default().chars().take(max).collect::<String>();
    let mut all = Vec::new();
    for tree in ps["worktrees"].as_array().into_iter().flatten() {
        for a in tree["agents"].as_array().into_iter().flatten() {
            let pane = text(&a["paneKey"], 200);
            let handle = terminals["terminals"].as_array().into_iter().flatten().find(|t| {
                t["writable"] == true && format!("{}:{}", text(&t["tabId"], 99), text(&t["leafId"], 99)) == pane
            });
            let name = [&a["conversationName"], &a["taskTitle"], &tree["displayName"]]
                .iter()
                .find_map(|v| v.as_str().filter(|s| !s.is_empty()))
                .unwrap_or("Agent");
            let branch = text(&tree["branch"], 200);
            all.push(Agent {
                row: json!({
                    "pane": pane,
                    "name": name.chars().take(120).collect::<String>(),
                    "project": tree["repo"],
                    "branch": branch.trim_start_matches("refs/heads/"),
                    "agent": a["agentType"],
                    "state": a["state"],
                    "tool": a["toolName"],
                    "input": text(&a["toolInput"], 300),
                    "snippet": text(&a["lastAssistantMessage"], 160),
                    "since": a["stateStartedAt"],
                    "listed": a["activity"]["listed"],
                }),
                prompt: text(&a["prompt"], 2000),
                last: text(&a["lastAssistantMessage"], 8000),
                handle: handle.and_then(|t| t["handle"].as_str()).map(str::to_owned),
            });
        }
    }
    all.sort_by_key(|a| match a.row["state"].as_str() {
        Some("blocked" | "waiting") => 0,
        Some("working") => 1,
        _ => 2,
    });
    all
}

/// The agents working or waiting for the user, as the island shows them. What was typed, what was answered and what the
/// tool was given stay out: they can hold anything, and none of it is shown.
fn at_work(ps: &Value) -> Vec<Value> {
    agents(ps, &Value::Null)
        .iter()
        .map(|a| &a.row)
        .filter(|r| r["listed"] != false && matches!(r["state"].as_str(), Some("working" | "waiting" | "blocked")))
        .map(|r| {
            json!({
                "id": r["pane"],
                "name": r["name"],
                "project": r["project"],
                "agent": r["agent"],
                "waiting": r["state"] != "working",
                "tool": r["tool"],
                "since_ms": r["since"],
            })
        })
        .collect()
}

/// When Orca last started: it writes this file as it does.
fn started() -> Option<SystemTime> {
    dirs::config_dir()?.join("orca/orca-runtime.json").metadata().ok()?.modified().ok()
}

/// Who looks at the island's list, and whether on its open page.
#[derive(Clone)]
pub struct Looking {
    by: String,
    page: bool,
}

/// The agents at work, for the island: read only while it says it shows them.
pub struct OrcaService {
    /// JSON of `at_work`.
    agents: String,
    looking: watch::Sender<Option<Looking>>,
}

impl OrcaService {
    pub fn new() -> (Self, watch::Receiver<Option<Looking>>) {
        let (looking, looks) = watch::channel(None);
        (Self { agents: "[]".into(), looking }, looks)
    }
}

#[interface(name = "org.niro.island.Orca1")]
impl OrcaService {
    /// `watching`: the island shows the agents at work, so they are read; `page`: on their open page, so more often.
    /// GNOME Shell only.
    async fn set_watching(
        &self,
        watching: bool,
        page: bool,
        #[zbus(connection)] connection: &Connection,
        #[zbus(header)] header: Header<'_>,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        let by = header.sender().map(ToString::to_string).unwrap_or_default();
        self.looking.send_replace(watching.then_some(Looking { by, page }));
        Ok(())
    }

    /// JSON array of `{id, name, project, agent, waiting, tool, since_ms}`, those waiting for the user first.
    /// GNOME Shell only; its changes are sent by `show`, never by zbus.
    #[zbus(property(emits_changed_signal = "false"))]
    async fn agents(
        &self,
        #[zbus(connection)] connection: &Connection,
        #[zbus(header)] header: Option<Header<'_>>,
    ) -> fdo::Result<String> {
        let header = header.ok_or_else(|| fdo::Error::AccessDenied("no caller".into()))?;
        shell_only(connection, &header).await?;
        Ok(self.agents.clone())
    }
}

/// Keeps `list` and tells GNOME Shell, if it changed.
async fn show(service: &InterfaceRef<OrcaService>, list: &[Value]) {
    let json = json!(list).to_string();
    let mut iface = service.get_mut().await;
    if iface.agents == json {
        return;
    }
    iface.agents.clone_from(&json);
    drop(iface);
    if let Err(err) = tell_shell(service.signal_emitter(), "org.niro.island.Orca1", "Agents", json).await {
        warn!("could not tell the island of Orca's agents: {err}");
    }
}

/// Reads the agents at work for as long as the island shows them, and nothing otherwise.
pub async fn run(service: InterfaceRef<OrcaService>, mut looks: watch::Receiver<Option<Looking>>) {
    // Orca's last start and when it was asked, if it didn't answer.
    let mut silent: Option<(Option<SystemTime>, Instant)> = None;
    loop {
        let looking = looks.borrow_and_update().clone();
        // A GNOME Shell that crashed never says it stopped looking.
        let there = match &looking {
            Some(l) => shell_owner(service.signal_emitter().connection()).await.as_ref() == Some(&l.by),
            None => false,
        };
        let Some(looking) = looking.filter(|_| there && installed()) else {
            show(&service, &[]).await;
            if looks.changed().await.is_err() {
                return;
            }
            continue;
        };
        let wait = if silent.is_some_and(|(at, asked)| at == started() && asked.elapsed() < ASK_ANYWAY) {
            CLOSED
        } else {
            let at = started();
            let read = cli(&["worktree", "ps", "--limit", "500"]).await;
            silent = read.is_err().then(|| (at, Instant::now()));
            let list = read.as_ref().map(at_work).unwrap_or_default();
            show(&service, &list).await;
            match (silent.is_some(), looking.page, list.is_empty()) {
                (true, ..) => CLOSED,
                (_, true, _) => PAGE_OPEN,
                (.., true) => NONE,
                _ => AT_WORK,
            }
        };
        tokio::select! {
            () = tokio::time::sleep(wait) => {}
            changed = looks.changed() => if changed.is_err() { return },
        }
    }
}

/// The list, and with a `pane` that one's last prompt, reply and terminal as it looks now.
async fn view(pane: &str) -> Result<Value, String> {
    let found = load().await?;
    let list: Vec<&Value> = found.iter().map(|a| &a.row).collect();
    let mut reply = json!({"t": "agents", "pane": pane, "list": list});
    if let Some(a) = found.iter().find(|a| a.row["pane"] == pane) {
        reply["prompt"] = json!(a.prompt);
        reply["last"] = json!(a.last);
        if let Some(handle) = &a.handle {
            let read = cli(&["terminal", "read", "--terminal", handle, "--screen"]).await?;
            reply["screen"] = json!(screen(&read["terminal"]["tail"]));
        }
    }
    Ok(reply)
}

/// The terminal's rows for a narrow screen: long rules shortened, no empty rows at the end.
fn screen(rows: &Value) -> String {
    let mut out = String::new();
    for row in rows.as_array().into_iter().flatten().filter_map(Value::as_str) {
        let mut rule = 0;
        for c in row.chars().take(500) {
            rule = if c == '─' || c == '━' { rule + 1 } else { 0 };
            if rule <= 20 {
                out.push(c);
            }
        }
        out.push('\n');
    }
    out.trim_end().to_owned()
}

/// What `terminal send` types for a phone's message: a prompt, or one key by name (never bytes from the phone).
fn input(msg: &Value) -> Result<Vec<String>, String> {
    if let Some(key) = msg["key"].as_str() {
        let bytes = match key {
            "esc" => "\x1b",
            "tab" => "\t",
            "shift-tab" => "\x1b[Z",
            "enter" => "\r",
            "up" => "\x1b[A",
            "down" => "\x1b[B",
            "ctrl-c" => "\x03",
            _ => return Err("Unknown key".into()),
        };
        return Ok(vec![format!("--text={bytes}")]);
    }
    let text = msg["text"].as_str().unwrap_or_default();
    if text.trim().is_empty() || text.len() > 16 * 1024 {
        return Err("A prompt is 1 to 16,000 characters".into());
    }
    // `--text=…` in one argument: a prompt that starts with "-" stays a prompt.
    Ok(vec![format!("--text={text}"), "--enter".into()])
}

async fn send(pane: &str, msg: &Value) -> Result<(), String> {
    let input = input(msg)?;
    let found = load().await?;
    let handle = found
        .iter()
        .find(|a| a.row["pane"] == pane)
        .and_then(|a| a.handle.as_deref())
        .ok_or("That agent has no terminal now")?;
    let mut args = vec!["terminal", "send", "--terminal", handle];
    args.extend(input.iter().map(String::as_str));
    cli(&args).await.map(|_| ())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn agents_waiting_come_first_and_only_their_terminals_are_typed_into() {
        let ps = json!({"worktrees": [{"repo": "shop", "branch": "refs/heads/main", "displayName": "main", "agents": [
            {"paneKey": "t1:a", "agentType": "claude", "state": "done", "conversationName": "Fix login"},
            {"paneKey": "t2:b", "agentType": "codex", "state": "waiting", "conversationName": ""},
            {"paneKey": "t3:c", "agentType": "claude", "state": "working", "taskTitle": "Tests"},
        ]}]});
        let terminals = json!({"terminals": [
            {"tabId": "t2", "leafId": "b", "handle": "term_2", "writable": true},
            {"tabId": "t3", "leafId": "c", "handle": "term_3", "writable": false},
            {"tabId": "t4", "leafId": "d", "handle": "term_shell", "writable": true},
        ]});
        let all = agents(&ps, &terminals);
        let got: Vec<_> = all.iter().map(|a| (a.row["name"].as_str().unwrap(), a.handle.as_deref())).collect();
        assert_eq!(got, [("main", Some("term_2")), ("Tests", None), ("Fix login", None)]);
        assert_eq!(all[0].row["branch"], "main");
    }

    #[test]
    fn the_island_gets_those_at_work_and_nothing_they_were_given() {
        let ps = json!({"worktrees": [{"repo": "shop", "displayName": "main", "agents": [
            {"paneKey": "t1:a", "agentType": "claude", "state": "done", "conversationName": "Fix login"},
            {"paneKey": "t2:b", "agentType": "codex", "state": "working", "conversationName": "Tests", "stateStartedAt": 5,
             "toolName": "Bash", "toolInput": "deploy --with=private", "prompt": "private", "lastAssistantMessage": "private",
             "activity": {"listed": true}},
            {"paneKey": "t3:c", "agentType": "claude", "state": "waiting", "taskTitle": "Docs", "stateStartedAt": 9},
            {"paneKey": "t4:d", "agentType": "claude", "state": "working", "activity": {"listed": false}},
        ]}]});
        let list = at_work(&ps);
        assert_eq!(list, [
            json!({"id": "t3:c", "name": "Docs", "project": "shop", "agent": "claude", "waiting": true, "tool": null, "since_ms": 9}),
            json!({"id": "t2:b", "name": "Tests", "project": "shop", "agent": "codex", "waiting": false, "tool": "Bash", "since_ms": 5}),
        ]);
        assert!(!json!(list).to_string().contains("private"));
        assert!(at_work(&Value::Null).is_empty());
    }

    #[test]
    fn a_prompt_is_one_argument_and_keys_are_only_the_known_ones() {
        assert_eq!(input(&json!({"text": "--help me"})).unwrap(), ["--text=--help me", "--enter"]);
        assert_eq!(input(&json!({"key": "shift-tab"})).unwrap(), ["--text=\x1b[Z"]);
        assert!(input(&json!({"key": "\x04"})).is_err());
        assert!(input(&json!({"text": "  \n"})).is_err());
        assert!(input(&json!({"text": "a".repeat(20_000)})).is_err());
    }

    #[test]
    fn long_rules_are_shortened() {
        let rows = json!([format!("a {}", "─".repeat(90)), "b", "", ""]);
        assert_eq!(screen(&rows), format!("a {}\nb", "─".repeat(20)));
    }
}
