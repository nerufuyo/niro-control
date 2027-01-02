// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! `island-daemon`: the Island background service, on the session bus as `org.niro.island.Daemon`.
//! See `docs/dbus-api.md` for the interfaces.

mod agents;
mod app_usage;
mod assistant;
mod calendar;
mod caller;
mod clipboard;
mod commands;
mod clock;
mod convert;
mod device;
mod eds;
mod flow;
mod http;
mod login_env;
mod media;
mod meeting;
mod mirror;
mod orca;
mod phone;
mod phone_files;
mod servers;
mod pomodoro;
mod reminders;
mod share;
mod shelf;
mod store;
mod system;
mod todo;
mod updates;
mod uri;
mod usage;

use anyhow::{Context, bail};
use futures_util::StreamExt;
use log::{info, warn};
use tokio::signal::unix::{SignalKind, signal};
use zbus::connection;
use zbus::fdo::{DBusProxy, RequestNameFlags, RequestNameReply};

use crate::agents::AgentsService;
use crate::app_usage::AppUsageService;
use crate::assistant::{AssistantService, DictationService, MeetingService};
use crate::calendar::CalendarService;
use crate::clipboard::ClipboardService;
use crate::media::MediaService;
use crate::pomodoro::PomodoroService;
use crate::reminders::RemindersService;
use crate::share::ShareService;
use crate::shelf::ShelfService;
use crate::system::SystemService;
use crate::device::DeviceService;
use crate::todo::TodoService;
use crate::updates::UpdatesService;
use crate::usage::UsageService;

const BUS_NAME: &str = "org.niro.island.Daemon";
const OBJECT_PATH: &str = "/org/niro/island/Daemon";
/// Songs whose cover and lyrics stay cached.
const CACHED_SONGS: usize = 500;

const HELP: &str = "island-daemon: the Island background service (started by systemd or D-Bus, not by hand)

Usage: island-daemon [--version | --doctor | --report | --niro-action ID [ARGS_JSON] | --flow COMMAND | --unhook-all | --help]
  --version     print the version
  --doctor      check the service, speech recognition, each AI's install and sign-in, and its alerts
  --report      everything a bug report needs: versions, the doctor's check and recent logs
  --niro-action run one of Niro's actions as the assistant would (the same checks, the same confirmations); prints the outcome
  --flow        Niro Flow, the workflow runtime (off until switched on): status, list, templates, actions, dry-run ID, history, enable, disable
  --unhook-all  take Island's alert hooks out of Claude Code's and Codex's settings
  --help        print this

Claude Code and Codex run `island-daemon --agent-hook claude|codex` themselves, once their alerts are on.";

/// glibc keeps freed memory to use again, so one big picture or download held island-daemon's memory up for
/// good: big blocks go back to the system once freed, and one pool serves both threads.
#[cfg(target_env = "gnu")]
fn keep_heap_small() {
    const BIG: libc::c_int = 64 * 1024;
    // SAFETY: tuning glibc's allocator, before any thread but this one exists.
    unsafe {
        libc::mallopt(libc::M_ARENA_MAX, 1);
        libc::mallopt(libc::M_MMAP_THRESHOLD, BIG);
        libc::mallopt(libc::M_TRIM_THRESHOLD, BIG);
    }
}

/// Runs the service, or one of the command-line tools in `HELP`.
fn main() -> anyhow::Result<()> {
    #[cfg(target_env = "gnu")]
    keep_heap_small();
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()?
        .block_on(run())
}

/// The service, or a command-line tool, on the runtime `main` made.
async fn run() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args_os()
        .map(|arg| arg.to_string_lossy().into_owned())
        .collect();
    match args.get(1).map(String::as_str) {
        None => {}
        // Run by an AI's hook: says nothing and always succeeds.
        Some("--agent-hook") => {
            agents::hook::run(&args[2..]).await;
            return Ok(());
        }
        // The user's own "Momo Niro", said twenty times to a Niro Device: recorded, checked or deleted.
        Some("--momo") => return device::lesson(args.get(2).map(String::as_str)).await,
        // The assistant's way into Niro's action registry, by hand: for checks and scripts.
        Some("--niro-action") => {
            let Some(id) = args.get(2) else { bail!("--niro-action needs an action id (or \"list\")") };
            let parsed = match args.get(3) {
                Some(text) => serde_json::from_str(text).context("the arguments are not JSON")?,
                None => serde_json::json!({}),
            };
            let call = serde_json::json!({"type": "niro", "action": id, "args": parsed});
            let mut seen = assistant::niro_seen();
            println!("{}", assistant::niro_execute(&call, &mut seen).await);
            return Ok(());
        }
        // Niro Flow's files, by hand: never runs an action.
        Some("--flow") => return flow::cli(&args[2..]).await,
        Some("--unhook-all") => {
            agents::unhook_all();
            return Ok(());
        }
        Some("--version" | "-V") => {
            println!("island-daemon {}", env!("CARGO_PKG_VERSION"));
            return Ok(());
        }
        Some("--help" | "-h") => {
            println!("{HELP}");
            return Ok(());
        }
        Some("--doctor") => {
            doctor().await;
            return Ok(());
        }
        Some("--report") => {
            report().await;
            return Ok(());
        }
        Some(other) => bail!("unknown option {other}; see island-daemon --help"),
    }
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();
    // Before anything reads the environment or starts a thread.
    login_env::import();
    let session = connection::Builder::session()?
        .build()
        .await
        .context("could not connect to the session bus")?;
    // A second island-daemon (started by hand) leaves the running one alone, before it opens or prunes anything.
    if running(&session).await {
        bail!("island-daemon is already running");
    }
    // The clipboard history lives here; keep it from other users, including
    // folders made by older versions.
    if let Err(err) = store::create_private_dir(&store::data_dir()) {
        warn!(
            "could not make {} private: {err}",
            store::data_dir().display()
        );
    }

    // One cover and one lyrics file per song: only the latest few hundred are kept.
    tokio::task::spawn_blocking(|| {
        for kind in ["art", "lyrics"] {
            store::prune_newest(&store::cache_dir().join(kind), CACHED_SONGS);
        }
    });
    let (assistant, assistant_commands) = AssistantService::new();
    let (meeting, meeting_commands) = MeetingService::new();
    let (dictation, dictation_commands) = DictationService::new();
    let (usage, usage_refresh) = UsageService::new();
    let (updates, updates_wake) = UpdatesService::new();
    let (media, media_wishes) = MediaService::new();
    let server = session.object_server();
    server.at(OBJECT_PATH, media).await?;
    server.at(OBJECT_PATH, PomodoroService::load()).await?;
    server.at(OBJECT_PATH, TodoService::load()).await?;
    server.at(OBJECT_PATH, ShelfService::load()).await?;
    let shelf = server.interface::<_, ShelfService>(OBJECT_PATH).await?;
    phone_files::start(shelf.clone());
    server.at(OBJECT_PATH, convert::ConvertService { shelf }).await?;
    server.at(OBJECT_PATH, ShareService::default()).await?;
    server.at(OBJECT_PATH, ClipboardService::load()).await?;
    server.at(OBJECT_PATH, CalendarService::load()).await?;
    server.at(OBJECT_PATH, RemindersService::load()).await?;
    server.at(OBJECT_PATH, SystemService::default()).await?;
    server.at(OBJECT_PATH, AppUsageService::load()).await?;
    device::set_assistant(assistant.sender());
    server.at(OBJECT_PATH, assistant).await?;
    server.at(OBJECT_PATH, meeting).await?;
    server.at(OBJECT_PATH, dictation).await?;
    server.at(OBJECT_PATH, usage).await?;
    server.at(OBJECT_PATH, updates).await?;
    server.at(OBJECT_PATH, AgentsService::default()).await?;
    server.at(OBJECT_PATH, DeviceService::load()).await?;
    server.at(OBJECT_PATH, phone::PhoneService).await?;
    let (orca, orca_looks) = orca::OrcaService::new();
    server.at(OBJECT_PATH, orca).await?;
    server.at(OBJECT_PATH, commands::CommandsService::default()).await?;
    // Opt-in: loads its files and registers the object, but arms nothing until the switch is on.
    let (flow_object, flow, flow_signals) = flow::serve(server).await?;

    let media = server.interface::<_, MediaService>(OBJECT_PATH).await?;
    let pomodoro = server.interface::<_, PomodoroService>(OBJECT_PATH).await?;
    let todo = server.interface::<_, TodoService>(OBJECT_PATH).await?;
    let devices = server.interface::<_, DeviceService>(OBJECT_PATH).await?;
    let system = server.interface::<_, SystemService>(OBJECT_PATH).await?;
    let app_usage = server.interface::<_, AppUsageService>(OBJECT_PATH).await?;
    let assistant = server.interface::<_, AssistantService>(OBJECT_PATH).await?;
    let meeting = server.interface::<_, MeetingService>(OBJECT_PATH).await?;
    tokio::spawn(assistant::run_meeting(meeting, meeting_commands));
    let dictation = server.interface::<_, DictationService>(OBJECT_PATH).await?;
    tokio::spawn(assistant::run_dictation(dictation, dictation_commands));
    let usage = server.interface::<_, UsageService>(OBJECT_PATH).await?;
    tokio::spawn(usage::run(usage, usage_refresh));
    let updates = server.interface::<_, UpdatesService>(OBJECT_PATH).await?;
    tokio::spawn(updates::run(updates, updates_wake));
    let agents = server.interface::<_, AgentsService>(OBJECT_PATH).await?;
    tokio::spawn(agents::watch(agents));
    tokio::spawn(orca::run(server.interface::<_, orca::OrcaService>(OBJECT_PATH).await?, orca_looks));
    tokio::spawn(shelf::prune(
        server.interface::<_, ShelfService>(OBJECT_PATH).await?,
    ));
    tokio::spawn(clipboard::remake_thumbs(
        server.interface::<_, ClipboardService>(OBJECT_PATH).await?,
    ));
    let calendar = server.interface::<_, CalendarService>(OBJECT_PATH).await?;
    tokio::spawn(calendar::send_waiting(calendar.clone(), session.clone()));
    let own_data = assistant::Sources {
        todo: todo.clone(),
        calendar,
        reminders: server.interface::<_, RemindersService>(OBJECT_PATH).await?,
    };

    let session_for_media = session.clone();
    tokio::spawn(async move {
        if let Err(err) = media::watch(session_for_media, media, media_wishes).await {
            warn!("media monitoring stopped: {err}");
        }
    });
    tokio::spawn(todo::run(todo));
    tokio::spawn(device::run(devices.clone()));
    tokio::spawn(device::feed(devices.clone()));
    tokio::spawn(device::listen(devices));
    tokio::spawn(app_usage::run(app_usage));
    tokio::spawn(assistant::run(assistant, own_data, assistant_commands));
    tokio::spawn(flow::run(flow_object, flow, flow_signals));

    match zbus::Connection::system().await {
        Ok(bus) => system::spawn_watchers(bus, system),
        Err(err) => warn!("no system bus, so no battery, network or Bluetooth status: {err}"),
    }

    // Claim the name last, so callers never see a half-initialised service; never taking it from another.
    let claimed = session
        .request_name_with_flags(BUS_NAME, RequestNameFlags::DoNotQueue.into())
        .await
        .with_context(|| format!("could not own {BUS_NAME}"))?;
    if claimed != RequestNameReply::PrimaryOwner {
        bail!("island-daemon is already running");
    }
    info!("island-daemon is running as {BUS_NAME}");
    // Started only now: a restored phase that ran out while island-daemon was down finishes at once,
    // and clients only see its PhaseFinished signal if it comes from the claimed name.
    tokio::spawn(pomodoro::run(pomodoro));
    let phone = server.interface::<_, phone::PhoneService>(OBJECT_PATH).await?;
    tokio::spawn(phone::run(phone, session.clone()));
    tokio::spawn(servers::run());
    tokio::spawn(commands::run(server.interface::<_, commands::CommandsService>(OBJECT_PATH).await?));

    // Runs until the session bus goes (the session ended) or the name is lost; never outlives its
    // session, which would leave it polling with nobody to tell.
    let lost = zbus::MatchRule::builder()
        .msg_type(zbus::message::Type::Signal)
        .sender("org.freedesktop.DBus")?
        .interface("org.freedesktop.DBus")?
        .member("NameLost")?
        .build();
    let mut events = zbus::MessageStream::for_match_rule(lost, &session, None).await?;
    // systemd stops it with SIGTERM (at logout too).
    let mut terminate = signal(SignalKind::terminate())?;
    tokio::select! {
        event = events.next() => match event {
            Some(Ok(_)) => info!("lost {BUS_NAME}; stopping"),
            Some(Err(err)) => info!("the session bus went away ({err}); stopping"),
            None => info!("the session bus went away; stopping"),
        },
        _ = terminate.recv() => {
            info!("asked to stop");
            store::flush();
            // At once, as the signal itself did: a download or helper still running goes with it.
            std::process::exit(0);
        }
    }
    store::flush();
    Ok(())
}

/// Hands memory freed after big, passing work (an image, an assistant's turn) back to the system.
fn trim_memory() {
    // SAFETY: malloc_trim only walks the allocator's own free lists.
    #[cfg(target_env = "gnu")]
    unsafe {
        libc::malloc_trim(0);
    }
}

/// Whether an island-daemon already owns the name on this session's bus.
async fn running(bus: &zbus::Connection) -> bool {
    let Ok(dbus) = DBusProxy::new(bus).await else {
        return false;
    };
    match BUS_NAME.try_into() {
        Ok(name) => dbus.name_has_owner(name).await.unwrap_or(false),
        Err(_) => false,
    }
}

/// Whether an island-daemon runs, from a connection of its own.
async fn is_running() -> bool {
    match zbus::Connection::session().await {
        Ok(bus) => running(&bus).await,
        Err(_) => false,
    }
}

/// `island-daemon --doctor`: what works and what to do about what does not.
async fn doctor() {
    println!("island-daemon {}", env!("CARGO_PKG_VERSION"));
    println!(
        "Service: {}",
        if is_running().await {
            "running"
        } else {
            "not running (systemctl --user restart island-daemon)"
        }
    );
    println!("Voice assistant:\n{}", assistant::report());
    println!("AI alerts:\n{}", agents::report());
}

/// `island-daemon --report`: what a bug report needs, to paste whole; it holds no clipboard, tasks or chats.
/// Printed as it goes; a reader that stops early (`| head`) just ends it.
async fn report() {
    // Rust's println! panics on a closed pipe; quitting quietly is what a shell tool does.
    // SAFETY: restores SIGPIPE's default disposition; no handler of ours is involved.
    unsafe { libc::signal(libc::SIGPIPE, libc::SIG_DFL) };
    let run = |program: &str, args: &[&str]| -> String {
        std::process::Command::new(program)
            .args(args)
            .output()
            .map(|out| String::from_utf8_lossy(&out.stdout).trim().to_owned())
            .unwrap_or_else(|err| format!("({program} failed: {err})"))
    };
    let env = |name: &str| std::env::var(name).unwrap_or_else(|_| "(unset)".into());
    let distro = std::fs::read_to_string("/etc/os-release")
        .ok()
        .and_then(|text| {
            text.lines()
                .find_map(|line| line.strip_prefix("PRETTY_NAME="))
                .map(|name| name.trim_matches('"').to_owned())
        })
        .unwrap_or_default();
    println!("## Island report\n");
    println!("- island-daemon: {}", env!("CARGO_PKG_VERSION"));
    println!("- {}", run("gnome-shell", &["--version"]));
    println!("- System: {distro} ({})", run("uname", &["-m"]));
    println!(
        "- Session: {} on {}",
        env("XDG_SESSION_TYPE"),
        env("XDG_CURRENT_DESKTOP")
    );
    println!(
        "\n### Extension\n\n```\n{}\n```",
        run("gnome-extensions", &["info", "island@niro.local"])
    );
    println!("\n### Doctor\n\n```");
    doctor().await;
    println!("```");
    println!(
        "\n### island-daemon's log\n\n```\n{}\n```",
        run(
            "journalctl",
            &[
                "--user",
                "-u",
                "island-daemon",
                // Not niro-phone's lines: they give the phones' addresses.
                "_COMM=island-daemon",
                "_COMM=systemd",
                "-n",
                "60",
                "--no-pager",
                "-o",
                "cat"
            ]
        )
    );
    let shell_log = run(
        "journalctl",
        &[
            "-b",
            "-n",
            "4000",
            "--no-pager",
            "-o",
            "cat",
            "/usr/bin/gnome-shell",
        ],
    );
    let island_lines: Vec<&str> = shell_log
        .lines()
        .filter(|line| line.contains("Island") || line.contains("island@niro"))
        .collect();
    let recent = &island_lines[island_lines.len().saturating_sub(40)..];
    println!(
        "\n### GNOME Shell's log about Island\n\n```\n{}\n```",
        recent.join("\n")
    );
}
