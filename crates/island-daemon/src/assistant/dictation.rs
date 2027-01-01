// SPDX-License-Identifier: GPL-3.0-or-later

//! Dictation (Dictation1): the microphone from one press of the shortcut to the next, turned into text on this
//! computer. The extension writes the words into the app in front; no AI is asked, and no audio is kept.

use std::time::Duration;

use island_core::voice::{CHUNK_MS, rms};
use log::{info, warn};
use serde::Serialize;
use tokio::sync::mpsc;
use zbus::message::Header;
use zbus::names::BusName;
use zbus::object_server::{InterfaceRef, SignalEmitter};
use zbus::{Connection, fdo, interface};

use super::brain::Failure;
use super::mic::{self, Mic};
use super::whisper::{self, Whisper};
use super::{Context, MODEL_MISSING, MUTED, NO_AUDIO_TIMEOUT, NO_MIC, NOT_SET_UP, NOTHING_HEARD, SILENT_RMS, SPEECH_FAILED, or, set_up};
use crate::caller::{shell_only, shell_owner, tell_shell};
use crate::store::data_dir;

/// Left on by mistake, it stops by itself.
const LONGEST: Duration = Duration::from_secs(5 * 60);
/// Digital silence for this long means the microphone is muted: said now, not after everything was.
const MUTED_AFTER: Duration = Duration::from_secs(7);
/// What the recorder still holds of the last word as the shortcut is pressed.
const TAIL: Duration = Duration::from_millis(150);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Default)]
#[serde(rename_all = "lowercase")]
enum Phase {
    #[default]
    Idle,
    Listening,
    Writing,
    Error,
}

#[derive(Debug, Clone, PartialEq, Serialize, Default)]
struct State {
    phase: Phase,
    error: String,
    hint: String,
    /// island-setup-voice with `model` would put it right.
    set_up: bool,
    model: String,
}

pub enum Command {
    Start(Box<Context>),
    Stop,
    Cancel,
}

pub type Commands = mpsc::UnboundedReceiver<Command>;

/// The Dictation1 D-Bus object: its state for the island, and a line to the loop.
pub struct DictationService {
    state: String,
    commands: mpsc::UnboundedSender<Command>,
}

impl DictationService {
    pub fn new() -> (Self, Commands) {
        let (commands, receiver) = mpsc::unbounded_channel();
        let state = serde_json::to_string(&State::default()).expect("a state is JSON");
        (Self { state, commands }, receiver)
    }

    fn send(&self, command: Command) -> fdo::Result<()> {
        self.commands
            .send(command)
            .map_err(|_| fdo::Error::Failed("Dictation stopped. Try again.".into()))
    }
}

#[interface(name = "org.niro.island.Dictation1")]
impl DictationService {
    /// `{phase, error, hint, set_up, model}` (see docs/island-dbus-api.md). GNOME Shell only; its changes are sent
    /// by `publish`, never by zbus.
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

    /// Listens. `context` is the assistant's (the speech model and languages picked in Settings). GNOME Shell only.
    async fn start(
        &self,
        context: &str,
        #[zbus(header)] header: Header<'_>,
        #[zbus(connection)] connection: &Connection,
    ) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        let context: Context = serde_json::from_str(context).map_err(|e| fdo::Error::InvalidArgs(e.to_string()))?;
        self.send(Command::Start(Box::new(context)))
    }

    /// Ends listening; what was said comes as `Heard`. GNOME Shell only.
    async fn stop(&self, #[zbus(header)] header: Header<'_>, #[zbus(connection)] connection: &Connection) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        self.send(Command::Stop)
    }

    /// Forgets what was said, and puts an error away. GNOME Shell only.
    async fn cancel(&self, #[zbus(header)] header: Header<'_>, #[zbus(connection)] connection: &Connection) -> fdo::Result<()> {
        shell_only(connection, &header).await?;
        self.send(Command::Cancel)
    }

    /// What was said, once, to GNOME Shell alone.
    #[zbus(signal)]
    async fn heard(emitter: &SignalEmitter<'_>, text: &str) -> zbus::Result<()>;
}

/// Runs one dictation at a time.
pub async fn run(iface: InterfaceRef<DictationService>, mut commands: Commands) {
    whisper::forget_recordings(&dirs::runtime_dir().unwrap_or_else(data_dir));
    while let Some(command) = commands.recv().await {
        let state = match command {
            Command::Start(context) => match dictate(&iface, &context, &mut commands).await {
                Ok(text) => {
                    if let Some(text) = text {
                        tell(&iface, &text).await;
                    }
                    State::default()
                }
                Err(failure) => State {
                    phase: Phase::Error,
                    error: failure.error,
                    hint: failure.hint,
                    set_up: failure.set_up,
                    model: failure.model,
                },
            },
            // Nothing runs: an error shown goes.
            Command::Stop | Command::Cancel => State::default(),
        };
        publish(&iface, &state).await;
    }
}

/// From the first press to the words; `None` when it was cancelled.
async fn dictate(iface: &InterfaceRef<DictationService>, context: &Context, commands: &mut Commands) -> Result<Option<String>, Failure> {
    let model = or(&context.whisper_model, "small");
    if !whisper::installed() {
        return Err(set_up(NOT_SET_UP, model));
    }
    // It loads its model while the user speaks, and quits with this function.
    let mut whisper = Whisper::start(model, &context.language).map_err(|err| {
        warn!("{err:#}");
        set_up(NOT_SET_UP, model)
    })?;
    let mut mic = Mic::start().map_err(|err| {
        warn!("could not record: {err}");
        Failure::from(NO_MIC)
    })?;
    publish(iface, &State { phase: Phase::Listening, ..State::default() }).await;
    let Some(audio) = record(&mut mic.chunks, commands, LONGEST).await? else {
        return Ok(None);
    };
    drop(mic);
    publish(iface, &State { phase: Phase::Writing, ..State::default() }).await;

    // On a slow processor long speech takes about as long as it took to say.
    let said = Duration::from_secs(audio.len() as u64 / u64::from(mic::RATE));
    let transcribed = tokio::time::timeout(super::TRANSCRIBE_TIMEOUT + 2 * said, whisper.transcribe(&audio));
    tokio::pin!(transcribed);
    let text = loop {
        tokio::select! {
            result = &mut transcribed => break result,
            command = commands.recv() => if let Some(Command::Cancel) | None = command {
                return Ok(None);
            },
        }
    };
    match text {
        Ok(Ok(text)) if text.trim().is_empty() => Err((NOTHING_HEARD.0, "Check the microphone and dictate again.").into()),
        Ok(Ok(text)) => Ok(Some(text.trim().to_owned())),
        Ok(Err(err)) => {
            warn!("speech recognition failed: {err:#}");
            let missing = format!("{err:#}").contains("not downloaded");
            Err(set_up(if missing { MODEL_MISSING } else { SPEECH_FAILED }, model))
        }
        Err(_) => Err(set_up(SPEECH_FAILED, model)),
    }
}

/// Records until Stop, or for `longest`; `None` when it was cancelled.
async fn record(
    chunks: &mut mpsc::Receiver<Vec<i16>>,
    commands: &mut Commands,
    longest: Duration,
) -> Result<Option<Vec<i16>>, Failure> {
    let samples = |time: Duration| (time.as_millis() as usize) * mic::RATE as usize / 1000;
    let mut audio: Vec<i16> = Vec::new();
    let mut loudest = 0f32;
    let silence = tokio::time::sleep(NO_AUDIO_TIMEOUT);
    tokio::pin!(silence);
    loop {
        tokio::select! {
            () = &mut silence, if audio.is_empty() => {
                warn!("the microphone sent nothing in {NO_AUDIO_TIMEOUT:?}");
                return Err(NO_MIC.into());
            }
            chunk = chunks.recv() => {
                // The recorder stopped (the microphone was unplugged): what was said before it did still counts.
                let Some(chunk) = chunk else { break };
                loudest = loudest.max(rms(&chunk));
                audio.extend_from_slice(&chunk);
                if loudest < SILENT_RMS && audio.len() >= samples(MUTED_AFTER) {
                    break;
                }
                if audio.len() >= samples(longest) {
                    info!("dictation stopped by itself after {longest:?}");
                    break;
                }
            }
            command = commands.recv() => match command {
                Some(Command::Stop) => {
                    for _ in 0..TAIL.as_millis() as u32 / CHUNK_MS {
                        if let Ok(Some(chunk)) = tokio::time::timeout(TAIL, chunks.recv()).await {
                            loudest = loudest.max(rms(&chunk));
                            audio.extend_from_slice(&chunk);
                        }
                    }
                    break;
                }
                Some(Command::Cancel) | None => return Ok(None),
                Some(Command::Start(_)) => {}
            },
        }
    }
    if audio.is_empty() {
        return Err(NO_MIC.into());
    }
    if loudest < SILENT_RMS {
        return Err((MUTED.0, "Unmute it and dictate again.").into());
    }
    Ok(Some(audio))
}

/// Hands the words to GNOME Shell, and to no other program on the bus.
async fn tell(iface: &InterfaceRef<DictationService>, text: &str) {
    let emitter = iface.signal_emitter();
    let Some(shell) = shell_owner(emitter.connection()).await.and_then(|name| BusName::try_from(name).ok()) else { return };
    if let Err(err) = DictationService::heard(&emitter.clone().set_destination(shell), text).await {
        warn!("could not hand over what was dictated: {err}");
    }
}

/// Keeps the state for the island and tells it, if it changed.
async fn publish(iface: &InterfaceRef<DictationService>, state: &State) {
    let json = serde_json::to_string(state).expect("a state is JSON");
    let mut service = iface.get_mut().await;
    if service.state == json {
        return;
    }
    service.state = json.clone();
    if let Err(err) = tell_shell(iface.signal_emitter(), "org.niro.island.Dictation1", "State", json).await {
        warn!("could not publish the dictation: {err}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const CHUNK: usize = (mic::RATE * CHUNK_MS / 1000) as usize;

    /// Records from a microphone that sends chunks of `level` for ever, with `commands` already given.
    async fn hear(level: i16, given: Vec<Command>, longest: Duration) -> Result<Option<Vec<i16>>, Failure> {
        let (sender, mut commands) = mpsc::unbounded_channel();
        for command in given {
            sender.send(command).ok();
        }
        let (mic, mut chunks) = mpsc::channel(1);
        tokio::spawn(async move { while mic.send(vec![level; CHUNK]).await.is_ok() {} });
        record(&mut chunks, &mut commands, longest).await
    }

    #[tokio::test]
    async fn a_press_ends_it_with_the_last_word() {
        let audio = hear(3000, vec![Command::Stop], LONGEST).await.unwrap().unwrap();
        assert!(audio.len() >= 3 * CHUNK, "{}", audio.len());
    }

    #[tokio::test]
    async fn cancelled_it_keeps_nothing() {
        assert_eq!(hear(3000, vec![Command::Cancel], LONGEST).await, Ok(None));
    }

    #[tokio::test]
    async fn left_on_it_stops_by_itself() {
        let audio = hear(3000, vec![], Duration::from_secs(1)).await.unwrap().unwrap();
        assert_eq!(audio.len(), mic::RATE as usize);
    }

    #[tokio::test]
    async fn a_muted_or_missing_microphone_is_said() {
        assert_eq!(hear(0, vec![], LONGEST).await.unwrap_err().error, MUTED.0);
        let (mic, mut chunks) = mpsc::channel(1);
        drop(mic);
        let (_sender, mut commands) = mpsc::unbounded_channel();
        assert_eq!(record(&mut chunks, &mut commands, LONGEST).await.unwrap_err().error, NO_MIC.0);
    }
}
