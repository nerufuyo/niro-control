// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Meeting notes: the microphone ("me") and what the computer plays ("them") are turned into a live transcript
//! (the same whisper.cpp the voice assistant uses), the AI picked in Settings answers the questions it hears,
//! and once the meeting ends it writes the notes: a summary, decisions, action items and a follow-up email.
//! The transcript and notes are kept in `~/.local/share/island/meetings`; the AI's own copy of the conversation is
//! deleted when the meeting ends.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use island_core::voice::{Endpointer, Verdict, rms};
use log::{debug, warn};
use serde::Serialize;
use serde_json::{Value, json};
use tokio::sync::{Mutex, mpsc, watch};
use tokio::task::JoinSet;
use zbus::message::Header;
use zbus::object_server::InterfaceRef;
use zbus::{Connection, fdo, interface};

use super::brain::{Brain, Provider, explain};
use super::chat::now_ms;
use super::mic::Mic;
use super::whisper::{self, Whisper};
use super::{Context, or};
use crate::caller::{shell_only, tell_shell};
use crate::store::{Store, create_private_dir, data_dir, prune_newest};

/// The lines the state carries (the island shows a few; the whole transcript goes to the notes and the file).
const SHOWN: usize = 40;
/// The longest transcript the AI is sent for an answer, and for the notes (characters, the newest kept).
const ANSWER_CHARS: usize = 6_000;
const NOTES_CHARS: usize = 60_000;
/// How long the AI may take for one answer, and for the notes.
const ANSWER_TIMEOUT: Duration = Duration::from_secs(90);
const NOTES_TIMEOUT: Duration = Duration::from_secs(240);
const START_TIMEOUT: Duration = Duration::from_secs(20);
const TRANSCRIBE_TIMEOUT: Duration = Duration::from_secs(60);
/// Meetings kept on disk, newest.
const KEPT: usize = 30;

const ROLE: &str = "You are a live copilot for the user in a meeting or an interview. In the transcript, \"Me\" is the user and \
\"Them\" the others; it comes from speech recognition, so a word or a name can be wrong. Answer in the language the \
question was asked in. Put your whole reply in the `say` field. Be brief and concrete: the user reads it while talking.";

const DIAGRAM_ASK: &str = r#"If a diagram would show it better than words (a system design, a flow, a sequence), end your reply with one fenced block, and at most 10 nodes with short labels:
```diagram
{"nodes":[{"id":"a","label":"Client"},{"id":"b","label":"API"}],"edges":[{"from":"a","to":"b","label":"HTTPS"}]}
```"#;

const NOTES_ASK: &str = "Write the notes of this meeting, in the language most of it was spoken in. Use exactly these four headings and nothing outside them:
## Summary
(a short paragraph)
## Decisions
(one `- ` line each; none if there were none)
## Action items
(one `- Who: task` line each; none if there were none)
## Follow-up email
(ready to send: its first line is `Subject: …`)";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Default)]
#[serde(rename_all = "lowercase")]
enum Phase {
    #[default]
    Idle,
    Recording,
    /// The meeting ended; the notes are being written.
    Writing,
    Done,
    Failed,
}

/// One thing said: `who` is "me" or "them".
#[derive(Debug, Clone, PartialEq, Serialize)]
struct Line {
    who: &'static str,
    text: String,
    at: i64,
}

/// An answer to a question heard (or typed); `status` is "thinking", "done" or "error".
#[derive(Debug, Clone, PartialEq, Serialize)]
struct Reply {
    question: String,
    say: String,
    /// `{nodes: [{id, label}], edges: [{from, to, label}]}` or null.
    diagram: Value,
    status: &'static str,
    /// It answered by itself (Auto Answer), not on a request.
    auto: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Default)]
struct Notes {
    summary: String,
    decisions: Vec<String>,
    actions: Vec<String>,
    email: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Default)]
struct State {
    phase: Phase,
    started_ms: i64,
    ended_ms: i64,
    /// The newest lines.
    lines: Vec<Line>,
    /// How many lines in all.
    heard: usize,
    reply: Option<Reply>,
    notes: Option<Notes>,
    /// Questions heard from the others are answered without asking.
    auto: bool,
    error: String,
    hint: String,
}

pub enum Command {
    Start(Box<Context>, bool),
    Stop,
    /// A question to answer now; empty means the last thing the others said.
    Ask(String),
    Auto(bool),
    /// Back to nothing once the notes were read.
    Dismiss,
}

pub type Commands = mpsc::UnboundedReceiver<Command>;

/// What the capture and writer tasks tell the loop.
enum Event {
    Heard(Line),
    /// A side's recorder stopped on its own, or speech recognition failed: said once, in words.
    Trouble(&'static str),
    /// A side's capture ended (after its last words were made out).
    Ended,
    Replied(Result<(String, Value), (String, String)>),
    Noted(Result<Notes, (String, String)>),
}

/// What the loop asks of the AI, one at a time.
enum Job {
    Answer { question: String, transcript: String },
    Notes { transcript: String },
}

/// The Meeting1 D-Bus object: its state for the island, and a line to the loop.
pub struct MeetingService {
    state: String,
    commands: mpsc::UnboundedSender<Command>,
}

impl MeetingService {
    pub fn new() -> (Self, Commands) {
        let (commands, receiver) = mpsc::unbounded_channel();
        let state = serde_json::to_string(&State::default()).expect("a state is JSON");
        (Self { state, commands }, receiver)
    }

    fn send(&self, command: Command) -> fdo::Result<()> {
        self.commands
            .send(command)
            .map_err(|_| fdo::Error::Failed("Meeting notes stopped. Try again.".into()))
    }
}

#[interface(name = "org.niro.island.Meeting1")]
impl MeetingService {
    /// `{phase, started_ms, ended_ms, lines, heard, reply, notes, auto, error, hint}` (see docs/island-dbus-api.md).
    /// GNOME Shell only; its changes are sent by `publish`, never by zbus.
    #[zbus(property(emits_changed_signal = "false"))]
    async fn state(
        &self,
        #[zbus(connection)] connection: &Connection,
        #[zbus(header)] header: Option<Header<'_>>,
    ) -> fdo::Result<String> {
        let header = header.ok_or_else(|| fdo::Error::AccessDenied("no caller".into()))?;
        shell_only(connection, &header).await?;
        Ok(self.state.clone())
    }

    /// Starts a meeting: the transcript begins. `context` is the assistant's (the AI and speech model picked in Settings).
    /// `auto`: questions the others ask are answered without asking. GNOME Shell only.
    async fn start(
        &self,
        context: &str,
        auto: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        let context: Context =
            serde_json::from_str(context).map_err(|e| fdo::Error::InvalidArgs(e.to_string()))?;
        self.send(Command::Start(Box::new(context), auto))
    }

    /// Ends the meeting; the notes are written. GNOME Shell only.
    async fn stop(
        &self,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        self.send(Command::Stop)
    }

    /// Answers `question` now, with the meeting so far as its context; empty: what the others said last. GNOME Shell only.
    async fn ask(
        &self,
        question: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        self.send(Command::Ask(question.trim().chars().take(500).collect()))
    }

    /// Turns the answers to questions the others ask on or off. GNOME Shell only.
    async fn set_auto(
        &self,
        on: bool,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        self.send(Command::Auto(on))
    }

    /// Clears a finished meeting from the page. GNOME Shell only.
    async fn dismiss(
        &self,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        self.send(Command::Dismiss)
    }
}

/// Everything a running meeting holds.
struct Session {
    whisper_stop: watch::Sender<bool>,
    jobs: mpsc::UnboundedSender<Job>,
    /// Captures started, and how many ended.
    sides: usize,
    ended: usize,
    /// Every line, for the notes and the file.
    lines: Vec<Line>,
    /// Where the meeting is kept.
    file: Store<Value>,
    /// How many of them the AI has been told already: it keeps the conversation, so it is sent only the new ones.
    told: usize,
    /// A question is with the AI; the newest one that came meanwhile waits.
    answering: bool,
    waiting: Option<(String, bool)>,
    /// The speech model and the AI, kept up by the tasks; dropped with the session.
    _tasks: Vec<tokio::task::JoinHandle<()>>,
}

/// Runs the meeting: commands from the island, and what the tasks heard and wrote.
pub async fn run(iface: InterfaceRef<MeetingService>, mut commands: Commands) {
    let (events_tx, mut events) = mpsc::unbounded_channel::<Event>();
    let mut state = State::default();
    let mut session: Option<Session> = None;
    loop {
        tokio::select! {
            Some(command) = commands.recv() => match command {
                Command::Start(context, auto) => {
                    if session.is_none() {
                        state = State { auto, ..State::default() };
                        let started_ms = now_ms();
                        match begin(*context, started_ms, &events_tx) {
                            Ok(started) => {
                                state.phase = Phase::Recording;
                                state.started_ms = started_ms;
                                if started.sides < 2 {
                                    state.hint = "Only your microphone is heard: what the computer plays could not be recorded.".into();
                                }
                                session = Some(started);
                            }
                            Err((error, hint)) => {
                                state.phase = Phase::Failed;
                                state.error = error;
                                state.hint = hint;
                            }
                        }
                    }
                }
                Command::Stop => {
                    if let Some(open) = session.as_mut().filter(|_| state.phase == Phase::Recording) {
                        state.phase = Phase::Writing;
                        state.ended_ms = now_ms();
                        let _ = open.whisper_stop.send(true);
                        if open.ended == open.sides {
                            finish(open, &mut state);
                        }
                    }
                }
                Command::Ask(question) => {
                    if let Some(open) = session.as_mut().filter(|_| state.phase == Phase::Recording) {
                        let question = if question.is_empty() {
                            open.lines.iter().rev().find(|l| l.who == "them").or(open.lines.last()).map(|l| l.text.clone())
                        } else {
                            Some(question)
                        };
                        if let Some(question) = question {
                            ask(open, &mut state, question, false);
                        }
                    }
                }
                Command::Auto(on) => state.auto = on,
                Command::Dismiss => {
                    if matches!(state.phase, Phase::Done | Phase::Failed) {
                        state = State { auto: state.auto, ..State::default() };
                        session = None;
                    }
                }
            },
            Some(event) = events.recv() => match event {
                Event::Heard(line) => {
                    if let Some(open) = session.as_mut() {
                        let question = state.auto && state.phase == Phase::Recording && line.who == "them" && is_question(&line.text);
                        let text = line.text.clone();
                        open.lines.push(line.clone());
                        state.heard = open.lines.len();
                        state.lines = open.lines[open.lines.len().saturating_sub(SHOWN)..].to_vec();
                        // Now, not with the notes: a logout or a crash loses nothing said so far.
                        save(&open.file, &state, &open.lines);
                        if question {
                            ask(open, &mut state, text, true);
                        }
                    }
                }
                Event::Trouble(hint) => state.hint = hint.into(),
                Event::Ended => {
                    if let Some(open) = session.as_mut() {
                        open.ended += 1;
                        if open.ended == open.sides {
                            // Both recorders gone (or the user stopped): the notes, if anything was said.
                            if state.phase == Phase::Recording {
                                state.phase = Phase::Writing;
                                state.ended_ms = now_ms();
                            }
                            finish(open, &mut state);
                        }
                    }
                }
                Event::Replied(result) => {
                    if let Some(open) = session.as_mut() {
                        open.answering = false;
                        if let Some(reply) = state.reply.as_mut() {
                            match result {
                                Ok((say, diagram)) => {
                                    reply.say = say;
                                    reply.diagram = diagram;
                                    reply.status = "done";
                                }
                                Err((error, _)) => {
                                    reply.say = error;
                                    reply.status = "error";
                                    // The next answer is a new conversation's (see `write`): it hears all of it.
                                    open.told = 0;
                                }
                            }
                        }
                        if let Some((question, auto)) = open.waiting.take()
                            && state.phase == Phase::Recording
                        {
                            ask(open, &mut state, question, auto);
                        }
                    }
                }
                Event::Noted(result) => {
                    if let Some(open) = session.take() {
                        match result {
                            Ok(notes) => state.notes = Some(notes),
                            Err((error, hint)) => {
                                state.error = error;
                                state.hint = hint;
                            }
                        }
                        state.phase = Phase::Done;
                        save(&open.file, &state, &open.lines);
                        tokio::task::spawn_blocking(|| prune_newest(&meetings_dir(), KEPT));
                    }
                }
            },
            else => break,
        }
        // Over, with no notes to wait for (nothing was said, or it could not start): nothing is held any more.
        if matches!(state.phase, Phase::Done | Phase::Failed) {
            session = None;
        }
        if publish(&iface, &state).await {
            crate::phone::meeting(json!(state));
        }
    }
}

/// Starts the speech model, both recorders and the AI's writer. `Err` is (what went wrong, what to do).
fn begin(context: Context, started_ms: i64, events: &mpsc::UnboundedSender<Event>) -> Result<Session, (String, String)> {
    let model = or(&context.whisper_model, "small").to_owned();
    if !whisper::installed() {
        return Err(("Speech recognition is not set up".into(), format!("Run island-setup-voice {model}.")));
    }
    let whisper = Whisper::start(&model, &context.language).map_err(|err| {
        warn!("{err:#}");
        ("Speech recognition could not start".to_owned(), format!("Run island-setup-voice {model}."))
    })?;
    let whisper = Arc::new(Mutex::new(whisper));
    let (stop, stopped) = watch::channel(false);
    let mut tasks = Vec::new();
    let mut sides = 0;
    for (who, mic) in [("me", Mic::start()), ("them", Mic::system())] {
        match mic {
            Ok(mic) => {
                sides += 1;
                tasks.push(tokio::spawn(listen(who, mic, whisper.clone(), events.clone(), stopped.clone())));
            }
            Err(err) => warn!("meeting notes: could not record {who}: {err}"),
        }
    }
    if sides == 0 {
        return Err(("No microphone".into(), "Check that PipeWire runs (pw-record).".into()));
    }
    let (jobs, queue) = mpsc::unbounded_channel();
    tasks.push(tokio::spawn(write(context, queue, events.clone())));
    Ok(Session {
        whisper_stop: stop,
        jobs,
        sides,
        ended: 0,
        lines: Vec::new(),
        file: Store::at(meetings_dir().join(format!("{started_ms}.json"))),
        told: 0,
        answering: false,
        waiting: None,
        _tasks: tasks,
    })
}

/// Hands `question` to the AI, or keeps it for when the one before is answered.
fn ask(open: &mut Session, state: &mut State, question: String, auto: bool) {
    if open.answering {
        open.waiting = Some((question, auto));
        return;
    }
    let transcript = transcript(&open.lines[open.told.min(open.lines.len())..], ANSWER_CHARS);
    if open.jobs.send(Job::Answer { question: question.clone(), transcript }).is_ok() {
        open.told = open.lines.len();
        open.answering = true;
        state.reply = Some(Reply { question, say: String::new(), diagram: Value::Null, status: "thinking", auto });
    }
}

/// The meeting is over and both captures ended: the notes, unless nothing was said.
fn finish(open: &mut Session, state: &mut State) {
    let said = transcript(&open.lines, NOTES_CHARS);
    if said.is_empty() {
        state.phase = Phase::Done;
        state.hint = "Nothing was said, so there are no notes.".into();
    } else if open.jobs.send(Job::Notes { transcript: said }).is_err() {
        state.phase = Phase::Done;
        state.error = "The AI stopped".into();
    }
}

/// Keeps the state for the island and tells it, if it changed; whether it did.
async fn publish(iface: &InterfaceRef<MeetingService>, state: &State) -> bool {
    let json = serde_json::to_string(state).expect("a state is JSON");
    let mut service = iface.get_mut().await;
    if service.state == json {
        return false;
    }
    service.state = json.clone();
    if let Err(err) = tell_shell(iface.signal_emitter(), "org.niro.island.Meeting1", "State", json).await {
        warn!("could not publish the meeting: {err}");
    }
    true
}

/// One side's capture: cuts what it hears into sentences at the pauses and makes each out, until told to stop
/// (its last words are made out first) or its recorder ends.
async fn listen(
    who: &'static str,
    mut mic: Mic,
    whisper: Arc<Mutex<Whisper>>,
    events: mpsc::UnboundedSender<Event>,
    mut stop: watch::Receiver<bool>,
) {
    // What the computer plays has no room noise (see `Endpointer::digital`); the microphone has.
    let fresh = || if who == "them" { Endpointer::digital() } else { Endpointer::new() };
    let mut endpointer = fresh();
    let mut audio: Vec<i16> = Vec::new();
    let mut work = JoinSet::new();
    loop {
        tokio::select! {
            _ = stop.changed() => break,
            chunk = mic.chunk() => {
                let Some(chunk) = chunk else {
                    let _ = events.send(Event::Trouble(if who == "me" {
                        "Your microphone stopped."
                    } else {
                        "What the computer plays can no longer be recorded."
                    }));
                    break;
                };
                audio.extend_from_slice(&chunk);
                match endpointer.push(rms(&chunk)) {
                    Verdict::Listening => {}
                    Verdict::NoSpeech => {
                        audio.clear();
                        endpointer = fresh();
                    }
                    Verdict::Done => {
                        work.spawn(make_out(who, std::mem::take(&mut audio), whisper.clone(), events.clone()));
                        endpointer = fresh();
                    }
                }
            }
        }
    }
    drop(mic);
    if endpointer.heard_speech() {
        work.spawn(make_out(who, audio, whisper.clone(), events.clone()));
    }
    while work.join_next().await.is_some() {}
    let _ = events.send(Event::Ended);
}

/// Turns one sentence's audio into a line, one at a time through the one speech model.
async fn make_out(who: &'static str, audio: Vec<i16>, whisper: Arc<Mutex<Whisper>>, events: mpsc::UnboundedSender<Event>) {
    let at = now_ms();
    debug!("meeting notes: {who}: making out {} ms of speech", audio.len() * 1000 / 16_000);
    // The limit is for making it out, not for waiting its turn.
    let heard = whisper.lock().await.transcribe_within(&audio, TRANSCRIBE_TIMEOUT).await;
    match heard {
        Some(Ok(text)) => {
            debug!("meeting notes: {who}: {} characters heard", text.chars().count());
            if let Some(text) = spoken(&text) {
                let _ = events.send(Event::Heard(Line { who, text, at }));
            }
        }
        Some(Err(err)) => {
            warn!("meeting notes: speech recognition failed: {err:#}");
            let _ = events.send(Event::Trouble("Speech recognition failed for a moment."));
        }
        None => {
            warn!("meeting notes: speech recognition took too long");
            let _ = events.send(Event::Trouble("Speech recognition took too long for a moment."));
        }
    }
}

/// The words of `text`, or `None` when it is only a noise tag ("[BLANK_AUDIO]", "(music)") or too short to mean anything.
fn spoken(text: &str) -> Option<String> {
    let text = text.trim();
    let tag = (text.starts_with('[') && text.ends_with(']')) || (text.starts_with('(') && text.ends_with(')'));
    (!tag && text.chars().count() >= 2).then(|| text.to_owned())
}

/// The AI's side: answers and notes, one at a time. It starts as the meeting does, so the first answer need not wait.
async fn write(context: Context, mut jobs: mpsc::UnboundedReceiver<Job>, events: mpsc::UnboundedSender<Event>) {
    let provider = Provider::pick(or(&context.provider, "auto"));
    let mut brain = None;
    let mut failure = None;
    match start(provider, &context).await {
        Ok(started) => brain = Some(started),
        Err(err) => failure = Some(err),
    }
    while let Some(job) = jobs.recv().await {
        // The notes come from a clean conversation, without the answers the copilot gave on the way.
        if matches!(job, Job::Notes { .. }) && brain.is_some() {
            forget(brain.take());
        }
        if brain.is_none() {
            match start(provider, &context).await {
                Ok(started) => brain = Some(started),
                Err(err) => failure = Some(err),
            }
        }
        let (prompt, limit) = match &job {
            Job::Answer { question, transcript } => (
                format!("{ROLE}\n\nWhat was said since your last answer (oldest first):\n{transcript}\n\nAnswer this: {question}\n\n{DIAGRAM_ASK}"),
                ANSWER_TIMEOUT,
            ),
            Job::Notes { transcript } => (format!("{ROLE}\n\nThe meeting, oldest first:\n{transcript}\n\n{NOTES_ASK}"), NOTES_TIMEOUT),
        };
        let result = match brain.as_mut() {
            Some(brain) => match tokio::time::timeout(limit, brain.ask(&prompt, None, None)).await {
                Ok(Ok(answer)) => Ok(answer.say),
                Ok(Err(err)) => {
                    warn!("meeting notes: {err:#}");
                    let failure = provider.map_or_else(|| ("The AI failed".into(), String::new()), |p| {
                        let f = explain(p, &format!("{err:#}"));
                        (f.error, f.hint)
                    });
                    Err(failure)
                }
                Err(_) => Err(("The AI took too long".to_owned(), "Try again in a moment.".to_owned())),
            },
            None => Err(failure.clone().unwrap_or(("No AI is set up".into(), "Install and sign in to one in Settings.".into()))),
        };
        // Cut short, its answer may still come, and would be taken for the next one's.
        if result.is_err() {
            forget(brain.take());
        }
        let event = match job {
            Job::Answer { .. } => Event::Replied(result.map(|say| split_diagram(&say))),
            Job::Notes { .. } => Event::Noted(result.and_then(|text| {
                let notes = parse_notes(&text);
                if notes == Notes::default() { Err(("The AI wrote no notes".into(), "Try again.".into())) } else { Ok(notes) }
            })),
        };
        let notes = matches!(event, Event::Noted(_));
        let _ = events.send(event);
        if notes {
            break;
        }
    }
    forget(brain);
}

/// Starts the AI picked in Settings (offline: it reads no web page for a meeting).
async fn start(provider: Option<Provider>, context: &Context) -> Result<Brain, (String, String)> {
    let provider = provider.ok_or_else(|| {
        (
            "No AI is set up".to_owned(),
            "Install Claude Code, Codex, Grok, opencode or Antigravity (agy) and sign in, then pick it in Settings.".to_owned(),
        )
    })?;
    let picked = match provider {
        Provider::Agy => &context.agy_model,
        Provider::Claude => &context.claude_model,
        Provider::Codex => &context.codex_model,
        Provider::Grok => &context.grok_model,
        Provider::Opencode => &context.opencode_model,
    };
    // shortcut: no plan lookup for the default model (the assistant's `choice`); upgrade if a default is refused.
    let model = if picked.is_empty() && provider == Provider::Claude { "sonnet" } else { picked.as_str() };
    // Where the assistant keeps its own: `Brain::forget` and the daily prune look only there.
    let workspace = data_dir().join("assistant");
    create_private_dir(&workspace).map_err(|e| (format!("Could not make {}", workspace.display()), e.to_string()))?;
    let started = Brain::start(provider, model, None, &workspace, ROLE, false);
    match tokio::time::timeout(START_TIMEOUT, started).await {
        Ok(Ok(brain)) => Ok(brain),
        Ok(Err(err)) => {
            warn!("{err:#}");
            let f = explain(provider, &format!("{err:#}"));
            Err((f.error, f.hint))
        }
        Err(_) => Err((format!("{} took too long to start", provider.name()), "Try again in a moment.".into())),
    }
}

/// Deletes the AI's own copy of a conversation: a meeting is not left in its history.
fn forget(brain: Option<Brain>) {
    if let Some(brain) = brain
        && let Some(id) = brain.conversation()
    {
        let provider = brain.provider();
        drop(brain);
        tokio::task::spawn_blocking(move || Brain::forget(provider, &id));
    }
}

/// "Me: …" and "Them: …" lines, the newest `max` characters of them.
fn transcript(lines: &[Line], max: usize) -> String {
    let mut kept = Vec::new();
    let mut size = 0;
    for line in lines.iter().rev() {
        let text = format!("{}: {}", if line.who == "me" { "Me" } else { "Them" }, line.text);
        size += text.chars().count() + 1;
        if size > max && !kept.is_empty() {
            break;
        }
        kept.push(text);
    }
    kept.reverse();
    kept.join("\n")
}

/// Whether what the others said is a question for the user: it ends with "?", or it opens like one.
fn is_question(text: &str) -> bool {
    const OPENERS: [&str; 24] = [
        "what", "why", "how", "when", "where", "who", "which", "can", "could", "would", "do", "does", "did", "is",
        "are", "apa", "kenapa", "mengapa", "bagaimana", "gimana", "kapan", "siapa", "berapa", "apakah",
    ];
    let text = text.trim();
    if text.split_whitespace().count() < 3 {
        return false;
    }
    let first = text
        .split_whitespace()
        .next()
        .map(|w| w.trim_matches(|c: char| !c.is_alphanumeric()).to_lowercase())
        .unwrap_or_default();
    text.ends_with('?') || OPENERS.contains(&first.as_str())
}

/// The notes in the AI's text: its four headings and what is under each.
fn parse_notes(text: &str) -> Notes {
    let mut notes = Notes::default();
    let mut section = None;
    for line in text.lines() {
        if let Some(heading) = line.trim_start().strip_prefix("##") {
            let heading = heading.trim().to_lowercase();
            section = ["summary", "decision", "action", "email"].iter().position(|word| heading.contains(word));
            continue;
        }
        let item = line.trim().trim_start_matches(['-', '*']).trim();
        let listed = line.trim_start().starts_with(['-', '*']);
        match section {
            Some(0) => push_line(&mut notes.summary, line.trim()),
            Some(1) if listed && is_item(item) => notes.decisions.push(item.to_owned()),
            Some(2) if listed && is_item(item) => notes.actions.push(item.to_owned()),
            Some(3) => push_line(&mut notes.email, line.trim_end()),
            _ => {}
        }
    }
    notes.summary = notes.summary.trim().to_owned();
    notes.email = notes.email.trim().to_owned();
    notes
}

/// A list line that says something: the AI writes "- None" under a heading with nothing to list.
fn is_item(item: &str) -> bool {
    const NOTHING: [&str; 5] = ["none", "n/a", "nothing", "tidak ada", "nihil"];
    let bare = item.trim_matches(|c: char| !c.is_alphanumeric() && c != '/').to_lowercase();
    !bare.is_empty() && !NOTHING.contains(&bare.as_str())
}

fn push_line(into: &mut String, line: &str) {
    if !into.is_empty() || !line.is_empty() {
        into.push_str(line);
        into.push('\n');
    }
}

/// An answer's words, and the diagram it ends with (a fenced `diagram` block) if it is a sound one.
fn split_diagram(say: &str) -> (String, Value) {
    let Some(start) = say.find("```diagram") else {
        return (say.trim().to_owned(), Value::Null);
    };
    let body = &say[start + "```diagram".len()..];
    let (json, after) = body.split_once("```").unwrap_or((body, ""));
    let diagram = serde_json::from_str::<Value>(json.trim()).ok().and_then(|d| clean_diagram(&d));
    (format!("{}\n{}", say[..start].trim(), after.trim()).trim().to_owned(), diagram.unwrap_or(Value::Null))
}

/// A diagram the island may draw: 1 to 12 nodes (unique ids, short labels), at most 24 edges between them.
fn clean_diagram(diagram: &Value) -> Option<Value> {
    let short = |v: &Value, max: usize| v.as_str().map(|s| s.trim().chars().take(max).collect::<String>());
    let mut nodes: Vec<(String, String)> = Vec::new();
    for node in diagram["nodes"].as_array()?.iter().take(12) {
        let id = short(&node["id"], 24).filter(|id| !id.is_empty())?;
        let label = short(&node["label"], 40).filter(|l| !l.is_empty()).unwrap_or_else(|| id.clone());
        if nodes.iter().any(|(known, _)| *known == id) {
            return None;
        }
        nodes.push((id, label));
    }
    if nodes.is_empty() {
        return None;
    }
    let known = |id: &str| nodes.iter().any(|(n, _)| n == id);
    let edges: Vec<Value> = diagram["edges"]
        .as_array()
        .map(|edges| edges.iter().take(24).collect::<Vec<_>>())
        .unwrap_or_default()
        .into_iter()
        .filter_map(|edge| {
            let (from, to) = (short(&edge["from"], 24)?, short(&edge["to"], 24)?);
            (known(&from) && known(&to)).then(|| json!({"from": from, "to": to, "label": short(&edge["label"], 24).unwrap_or_default()}))
        })
        .collect();
    Some(json!({"nodes": nodes.iter().map(|(id, label)| json!({"id": id, "label": label})).collect::<Vec<_>>(), "edges": edges}))
}

fn meetings_dir() -> PathBuf {
    data_dir().join("meetings")
}

/// Keeps the meeting so far (private to the user), the transcript in full; `notes` is null until they are written.
fn save(file: &Store<Value>, state: &State, lines: &[Line]) {
    file.save(&json!({"started_ms": state.started_ms, "ended_ms": state.ended_ms, "lines": lines, "notes": state.notes}));
}

#[cfg(test)]
mod tests {
    use futures_util::StreamExt;
    use zbus::message::Type;
    use zbus::{MatchRule, MessageStream};

    use super::*;
    use crate::caller::test_bus::Bus;

    fn line(who: &'static str, text: &str) -> Line {
        Line { who, text: text.into(), at: 0 }
    }

    #[test]
    fn a_meeting_is_kept_before_its_notes_are_written() {
        let path = std::env::temp_dir().join(format!("island-meeting-{}/1.json", std::process::id()));
        let file = Store::at(path.clone());
        let state = State { phase: Phase::Recording, started_ms: 1, ..State::default() };
        save(&file, &state, &[line("me", "hello"), line("them", "hi")]);
        let kept: Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
        assert_eq!((kept["lines"].as_array().unwrap().len(), &kept["notes"]), (2, &Value::Null));
        std::fs::remove_dir_all(path.parent().unwrap()).ok();
    }

    /// What is said in a meeting is the shell's to read, and no other program's on the bus.
    #[tokio::test]
    async fn a_meeting_is_told_to_gnome_shell_alone() {
        let Some(bus) = Bus::start() else {
            eprintln!("no dbus-daemon: skipped");
            return;
        };
        let (islandd, shell, other) = (bus.connect().await, bus.connect().await, bus.connect().await);
        shell.request_name("org.gnome.Shell").await.unwrap();
        let (service, _commands) = MeetingService::new();
        islandd.object_server().at("/m", service).await.unwrap();
        let iface = islandd.object_server().interface::<_, MeetingService>("/m").await.unwrap();
        let name = islandd.unique_name().unwrap();
        let ask = async |conn: &Connection| {
            conn.call_method(Some(name), "/m", Some("org.freedesktop.DBus.Properties"), "Get", &("org.niro.island.Meeting1", "State")).await
        };
        let changes = async |conn: &Connection| {
            let rule = MatchRule::builder().msg_type(Type::Signal).member("PropertiesChanged").unwrap().build();
            MessageStream::for_match_rule(rule, conn, None).await.unwrap()
        };
        let (mut told, mut overheard) = (changes(&shell).await, changes(&other).await);

        publish(&iface, &State { hint: "secret".into(), ..State::default() }).await;
        let change = tokio::time::timeout(Duration::from_secs(5), told.next()).await.expect("the shell is told");
        assert!(format!("{:?}", change.unwrap().unwrap().body().deserialize::<zbus::zvariant::Structure>().unwrap()).contains("secret"));
        assert!(format!("{:?}", ask(&shell).await.unwrap().body().deserialize::<zbus::zvariant::Value>().unwrap()).contains("secret"));
        assert!(ask(&other).await.is_err(), "any program may read it");
        // A signal to all would have come before that answer.
        assert!(tokio::time::timeout(Duration::from_millis(200), overheard.next()).await.is_err(), "any program is told");
    }

    #[test]
    fn questions_are_told_from_statements() {
        assert!(is_question("What is your experience with Kubernetes?"));
        assert!(is_question("how would you design a rate limiter"));
        assert!(is_question("Apa kelebihan Rust dibanding Go"));
        assert!(!is_question("Thanks for joining today."));
        // Too short to be asked of anyone.
        assert!(!is_question("Right?"));
    }

    #[test]
    fn noise_tags_and_blips_are_not_lines() {
        assert_eq!(spoken(" [BLANK_AUDIO] "), None);
        assert_eq!(spoken("(music)"), None);
        assert_eq!(spoken("a"), None);
        assert_eq!(spoken(" Hello there. ").as_deref(), Some("Hello there."));
    }

    #[test]
    fn transcript_keeps_the_newest_lines_that_fit() {
        let lines = [line("them", "first question"), line("me", "my answer"), line("them", "second question")];
        assert_eq!(transcript(&lines, 1000), "Them: first question\nMe: my answer\nThem: second question");
        assert_eq!(transcript(&lines, 40), "Me: my answer\nThem: second question");
        // The newest line is kept even if it alone is too long.
        assert_eq!(transcript(&lines, 3), "Them: second question");
        assert_eq!(transcript(&[], 100), "");
    }

    #[test]
    fn notes_are_read_from_the_headings() {
        let text = "## Summary\nWe agreed the launch date.\n\n## Decisions\n- Launch on 5 Jan\n* Keep the budget\n## Action items\n- Rina: send the plan\n- Budi: book the room\n## Follow-up email\nSubject: Launch\n\nHi all,\nThanks.\n";
        let notes = parse_notes(text);
        assert_eq!(notes.summary, "We agreed the launch date.");
        assert_eq!(notes.decisions, ["Launch on 5 Jan", "Keep the budget"]);
        assert_eq!(notes.actions, ["Rina: send the plan", "Budi: book the room"]);
        assert_eq!(notes.email, "Subject: Launch\n\nHi all,\nThanks.");
        assert_eq!(parse_notes("no headings at all"), Notes::default());
        // "- None" under a heading is not an item.
        let empty = parse_notes("## Summary\nShort.\n## Decisions\n- None\n## Action items\n- N/A.\n- Tidak ada\n");
        assert!(empty.decisions.is_empty() && empty.actions.is_empty());
    }

    #[test]
    fn a_diagram_is_split_off_and_cleaned() {
        let say = "Use a queue.\n```diagram\n{\"nodes\":[{\"id\":\"a\",\"label\":\"Client\"},{\"id\":\"b\",\"label\":\"API\"}],\"edges\":[{\"from\":\"a\",\"to\":\"b\",\"label\":\"HTTPS\"},{\"from\":\"a\",\"to\":\"gone\"}]}\n```\nDone.";
        let (words, diagram) = split_diagram(say);
        assert_eq!(words, "Use a queue.\nDone.");
        assert_eq!(diagram["nodes"].as_array().unwrap().len(), 2);
        // The edge to a node that is not there is dropped.
        assert_eq!(diagram["edges"].as_array().unwrap().len(), 1);
        assert_eq!(diagram["edges"][0]["label"], "HTTPS");
    }

    #[test]
    fn a_broken_diagram_leaves_the_words() {
        let (words, diagram) = split_diagram("Plain answer.");
        assert_eq!((words.as_str(), &diagram), ("Plain answer.", &Value::Null));
        assert_eq!(split_diagram("x\n```diagram\nnot json\n```").1, Value::Null);
        // Two nodes with one id, or none at all, are not a diagram.
        assert!(clean_diagram(&json!({"nodes": [{"id": "a"}, {"id": "a"}]})).is_none());
        assert!(clean_diagram(&json!({"nodes": []})).is_none());
    }
}
