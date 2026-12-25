// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! AI plan usage for the island: Claude's, ChatGPT's and Grok's limits, read where each CLI's /usage or
//! /status reads them (Codex's session logs fill in), and DeepSeek's balance, read with an API key. Warns once as a limit nears.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use log::warn;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tokio::sync::Notify;
use zbus::object_server::{InterfaceRef, SignalEmitter};
use zbus::{fdo, interface};

use crate::clock::now_ms;
use crate::store::Store;

/// Codex's local logs are read each minute while signed in; Claude is asked every 10, backing off to an
/// hour after failures so its server is never pressed. Nothing runs while locked or with usage off.
const LOCAL_EVERY: Duration = Duration::from_secs(60);
const CLAUDE_EVERY: Duration = Duration::from_secs(10 * 60);
const CLAUDE_BACKOFF: Duration = Duration::from_secs(60 * 60);
/// Without Codex signed in, the sign-in files are looked for this often, or when Claude is due.
const NOTHING_SIGNED_IN_EVERY: Duration = Duration::from_secs(30 * 60);
/// The shortest sleep, so a deadline just missed never spins.
const MIN_WAIT: Duration = Duration::from_secs(1);
/// Offline (as at login, before the network is up), Claude is asked again after these, then as usual.
const OFFLINE_RETRIES: [Duration; 4] = [
    Duration::from_secs(30),
    Duration::from_secs(60),
    Duration::from_secs(2 * 60),
    Duration::from_secs(5 * 60),
];
/// Only the end of a Codex log is read: its newest limits are written last.
const CODEX_TAIL: u64 = 256 * 1024;
/// Asked to refresh (the page opened), Claude is asked again only after this long.
const CLAUDE_AT_MOST: Duration = Duration::from_secs(2 * 60);
const CLAUDE_TIMEOUT: Duration = Duration::from_secs(10);
/// Only Codex's newest session logs are looked at.
const CODEX_FILES: usize = 8;
/// Where Codex's /status reads the plan and its limits.
const CODEX_USAGE: &str = "https://chatgpt.com/backend-api/wham/usage";
/// Where DeepSeek says how much is left of what was paid for and granted.
const DEEPSEEK_BALANCE: &str = "https://api.deepseek.com/user/balance";
/// Where an OpenCode Go plan's limits are read, with its API key. Not documented by opencode (its console shows them): the shape
/// is the one other tools read, `{usage: {rolling, weekly, monthly: {status, percent, resetsAt}}}`, and anything else is "could not read".
const OPENCODE_USAGE: &str = "https://opencode.ai/zen/go/v1/usage";

/// Every plan's limits, as the page draws them.
#[derive(Debug, Clone, Default, Serialize, PartialEq)]
pub struct Usage {
    pub providers: Vec<Provider>,
}

/// One AI's plan and its limits.
#[derive(Debug, Clone, Default, Serialize, PartialEq)]
pub struct Provider {
    pub id: String,
    pub name: String,
    pub plan: String,
    /// Each limit the plan has, as it reports them: a 5-hour session, a week, a model's week…
    pub windows: Vec<Window>,
    /// When the numbers were read; 0 when never.
    pub updated_ms: i64,
    /// Why the numbers may be old ("Open Claude Code to refresh its sign-in"); empty when fresh.
    pub note: String,
    /// With no limits to show, why ("Grok doesn’t share…"); empty for the page's own words.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub empty: String,
}

/// One limit: how much is used and when it starts over.
#[derive(Debug, Clone, Default, Serialize, PartialEq)]
pub struct Window {
    pub label: String,
    pub percent: f64,
    /// 0 when unknown.
    pub resets_at_ms: i64,
}

/// What the extension sends from Settings.
#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
struct Config {
    enabled: bool,
    claude: bool,
    codex: bool,
    /// Missing from an older extension: on, like the setting's own default.
    #[serde(default = "on")]
    grok: bool,
    /// Off until asked for (it needs an API key): the page has no DeepSeek card for anyone who did not.
    deepseek: bool,
    /// Missing from an older extension: on. The card shows only with an OpenCode Go sign-in.
    #[serde(default = "on")]
    opencode: bool,
    /// The AI assistant turned on: off, a plan seen here starts no AI to list its models.
    #[serde(default = "on")]
    assistant: bool,
    warn: f64,
    critical: f64,
}

/// Serde default for settings an older extension leaves out.
fn on() -> bool {
    true
}

impl Default for Config {
    /// Usage off, warnings at 80% and 95%.
    fn default() -> Self {
        // Off until the extension says otherwise, so nothing is asked of Claude unbidden.
        Self {
            enabled: false,
            claude: true,
            codex: true,
            grok: true,
            deepseek: false,
            opencode: true,
            assistant: true,
            warn: 80.0,
            critical: 95.0,
        }
    }
}

/// The usage page's D-Bus side: its config and the last numbers.
pub struct UsageService {
    usage: Usage,
    config: Config,
    refresh: Arc<Notify>,
}

impl UsageService {
    /// Also returns the handle that wakes the reading loop.
    pub fn new() -> (Self, Arc<Notify>) {
        let refresh = Arc::new(Notify::new());
        (
            Self {
                usage: Usage::default(),
                config: Config::default(),
                refresh: refresh.clone(),
            },
            refresh,
        )
    }

    /// The last numbers read.
    pub fn plans(&self) -> &[Provider] {
        &self.usage.providers
    }
}

#[interface(name = "org.niro.island.Usage1")]
impl UsageService {
    /// JSON `{enabled, claude, codex, grok, deepseek, opencode, assistant, warn, critical}`, from Settings.
    fn set_config(&mut self, config: &str) -> fdo::Result<()> {
        self.config =
            serde_json::from_str(config).map_err(|err| fdo::Error::InvalidArgs(err.to_string()))?;
        crate::assistant::set_assistant_on(self.config.assistant);
        self.refresh.notify_one();
        Ok(())
    }

    /// Reads the usage again now, Claude's too.
    fn refresh(&self) {
        self.refresh.notify_one();
    }

    /// JSON `{providers: [{id, name, plan, windows: [{label, percent, resets_at_ms}], updated_ms, note}]}`.
    #[zbus(property)]
    fn usage(&self) -> String {
        serde_json::to_string(&self.usage).unwrap_or_default()
    }

    /// A limit passed `percent` (the warning or the critical mark) of its window.
    #[zbus(signal)]
    async fn alert(
        emitter: &SignalEmitter<'_>,
        provider: &str,
        window: &str,
        percent: f64,
        resets_at_ms: i64,
    ) -> zbus::Result<()>;
}

/// The marks already warned about, by "provider/window/reset": 1 the warning, 2 the critical one.
type Alerted = BTreeMap<String, u8>;

/// Reads the usage now and then, publishes it, and warns as limits near.
pub async fn run(iface: InterfaceRef<UsageService>, refresh: Arc<Notify>) {
    let mut store: Store<Alerted> = Store::new("usage-alerts");
    let mut alerted = store.load();
    let mut claude: Option<Provider> = None;
    let mut asked_claude: Option<Instant> = None;
    let mut claude_wait = CLAUDE_EVERY;
    // Failures in a row, and how the last ask went wrong (`None`: it did not).
    let mut failures = 0;
    let mut last_error = None;
    let mut grok: Option<Provider> = None;
    let mut asked_grok: Option<Instant> = None;
    let mut grok_wait = CLAUDE_EVERY;
    let mut grok_failures = 0;
    let mut grok_last_error = None;
    let mut opencode: Option<Provider> = None;
    let mut asked_opencode: Option<Instant> = None;
    let mut opencode_wait = CLAUDE_EVERY;
    let mut opencode_failures = 0;
    let mut opencode_last_error = None;
    let mut deepseek: Option<Provider> = None;
    let mut asked_deepseek: Option<Instant> = None;
    let mut codex = CodexReader::default();
    // Unlocking wakes the loop, to ask Claude if it came due meanwhile.
    let mut locked = crate::system::locked();
    // Until Settings sends its config, and while usage is off, no timer at all: `None`.
    let mut next = None;
    loop {
        let forced = match next {
            None => {
                refresh.notified().await;
                true
            }
            Some(wait) => tokio::select! {
                () = tokio::time::sleep(wait) => false,
                () = refresh.notified() => true,
                Ok(()) = locked.changed() => false,
            },
        };
        let paused = *locked.borrow_and_update();
        let config = iface.get().await.config.clone();
        if !config.enabled {
            next = None;
            publish(&iface, Usage::default()).await;
            continue;
        }
        let mut providers = Vec::new();
        if config.claude && claude_sign_in().exists() {
            let due = |every| asked_claude.is_none_or(|at: Instant| at.elapsed() >= every);
            // Opening the page asks sooner, but never while Claude's server is given time after failing.
            if (forced && page_wait(last_error).is_some_and(due)) || (!paused && due(claude_wait)) {
                asked_claude = Some(Instant::now());
                let fresh = tokio::task::spawn_blocking(read_claude).await.ok();
                failures = if matches!(fresh, Some(Ok(_))) {
                    0
                } else {
                    failures + 1
                };
                last_error = match &fresh {
                    Some(Err(why)) => Some(*why),
                    _ => None,
                };
                claude_wait = wait_after(fresh.as_ref().map(|r| r.as_ref().map(|_| ())), failures);
                // Another plan than the assistant knows: it looks at the models again.
                if let Some(Ok(fresh)) = &fresh {
                    crate::assistant::plan_seen("claude", &fresh.plan);
                }
                claude = match (fresh, claude.take()) {
                    (Some(Ok(fresh)), _) => Some(fresh),
                    // The last numbers stay, saying why they are old.
                    (Some(Err(why)), Some(mut last)) => Some(Provider {
                        note: why.note().into(),
                        ..std::mem::take(&mut last)
                    }),
                    (Some(Err(why)), None) => Some(Provider {
                        note: why.note().into(),
                        ..claude_shell()
                    }),
                    (None, last) => last,
                };
            }
            providers.extend(claude.clone());
        } else {
            claude = None;
        }
        if config.grok && grok_auth().exists() {
            let due = |every| asked_grok.is_none_or(|at: Instant| at.elapsed() >= every);
            if (forced && grok_page_wait(grok_last_error).is_some_and(due))
                || (!paused && due(grok_wait))
            {
                asked_grok = Some(Instant::now());
                let fresh = tokio::task::spawn_blocking(read_grok).await.ok();
                grok_failures = if matches!(fresh, Some(Ok(_))) {
                    0
                } else {
                    grok_failures + 1
                };
                grok_last_error = match &fresh {
                    Some(Err(why)) => Some(*why),
                    _ => None,
                };
                grok_wait = grok_wait_after(
                    fresh.as_ref().map(|r| r.as_ref().map(|_| ())),
                    grok_failures,
                );
                if let Some(Ok(fresh)) = &fresh {
                    crate::assistant::plan_seen("grok", &fresh.plan);
                }
                grok = match (fresh, grok.take()) {
                    (Some(Ok(fresh)), _) => Some(fresh),
                    (Some(Err(why)), Some(mut last)) => Some(Provider {
                        note: why.note().into(),
                        ..std::mem::take(&mut last)
                    }),
                    (Some(Err(why)), None) => Some(Provider {
                        note: why.note().into(),
                        ..grok_shell()
                    }),
                    (None, last) => last,
                };
            }
            providers.extend(grok.clone());
        } else {
            grok = None;
        }
        if config.opencode && crate::assistant::opencode_go_key().is_some() {
            let due = |every| asked_opencode.is_none_or(|at: Instant| at.elapsed() >= every);
            if (forced && opencode_page_wait(opencode_last_error).is_some_and(due))
                || (!paused && due(opencode_wait))
            {
                asked_opencode = Some(Instant::now());
                let fresh = tokio::task::spawn_blocking(read_opencode).await.ok();
                opencode_failures = if matches!(fresh, Some(Ok(_))) {
                    0
                } else {
                    opencode_failures + 1
                };
                opencode_last_error = match &fresh {
                    Some(Err(why)) => Some(*why),
                    _ => None,
                };
                opencode_wait = opencode_wait_after(
                    fresh.as_ref().map(|r| r.as_ref().map(|_| ())),
                    opencode_failures,
                );
                opencode = match (fresh, opencode.take()) {
                    (Some(Ok(fresh)), _) => Some(fresh),
                    // The last numbers stay, saying why they are old.
                    (Some(Err(why)), Some(mut last)) => Some(Provider {
                        note: why.note().into(),
                        ..std::mem::take(&mut last)
                    }),
                    (Some(Err(why)), None) => Some(Provider {
                        note: why.note().into(),
                        ..opencode_shell()
                    }),
                    (None, last) => last,
                };
            }
            providers.extend(opencode.clone());
        } else {
            opencode = None;
        }
        if config.deepseek {
            let due = |every| asked_deepseek.is_none_or(|at: Instant| at.elapsed() >= every);
            if deepseek_key().is_none() {
                // Asked for, but with no key yet: a card that says where to put it.
                deepseek = Some(deepseek_shell(DeepseekError::NoKey));
                // No deadline without a key: a past one would wake the loop every second.
                asked_deepseek = None;
            } else if (forced && due(CLAUDE_AT_MOST)) || (!paused && due(CLAUDE_EVERY)) {
                asked_deepseek = Some(Instant::now());
                let fresh = tokio::task::spawn_blocking(read_deepseek).await.ok();
                deepseek = match (fresh, deepseek.take()) {
                    (Some(Ok(fresh)), _) => Some(fresh),
                    // The last balance stays, saying why it is old.
                    (Some(Err(why)), Some(mut last)) if !last.id.is_empty() && last.updated_ms > 0 => Some(Provider {
                        note: why.note().into(),
                        ..std::mem::take(&mut last)
                    }),
                    (Some(Err(why)), _) => Some(deepseek_shell(why)),
                    (None, last) => last,
                };
            }
            providers.extend(deepseek.clone());
        } else {
            deepseek = None;
        }
        if config.codex && paused && !forced {
            // Locked, nobody sees them: the last numbers stand until unlocking wakes the loop.
            providers.extend(codex.shown.clone());
        } else if config.codex {
            // File work and a request: done on a blocking thread, as Claude's request is.
            let mut reader = std::mem::take(&mut codex);
            if let Ok((back, read)) = tokio::task::spawn_blocking(move || {
                let read = reader.read(forced, paused);
                (reader, read)
            })
            .await
            {
                codex = back;
                providers.extend(read);
            }
        }
        for provider in &mut providers {
            settle(provider, now_ms());
        }
        let warnings = marks_passed(&providers, &config, &mut alerted, now_ms());
        if !warnings.is_empty() {
            store.save(&alerted);
        }
        for (provider, window, percent, resets_at_ms) in warnings {
            let emitter = iface.signal_emitter();
            if let Err(err) =
                UsageService::alert(emitter, &provider, &window, percent, resets_at_ms).await
            {
                warn!("could not send a usage alert: {err}");
            }
        }
        let due_in = |asked: Option<Instant>, wait: Duration| {
            wait.saturating_sub(asked.map_or(Duration::ZERO, |at| at.elapsed()))
        };
        let claude_due_in = claude
            .as_ref()
            .filter(|_| !paused)
            .map(|_| due_in(asked_claude, claude_wait));
        let grok_due_in = grok
            .as_ref()
            .filter(|_| !paused)
            .map(|_| due_in(asked_grok, grok_wait));
        let opencode_due_in = opencode
            .as_ref()
            .filter(|_| !paused)
            .map(|_| due_in(asked_opencode, opencode_wait));
        let deepseek_due_in = deepseek
            .as_ref()
            .filter(|_| !paused)
            .and_then(|_| deepseek_due(asked_deepseek));
        let remote_due = [claude_due_in, grok_due_in, opencode_due_in, deepseek_due_in]
            .into_iter()
            .flatten()
            .min();
        next = Some(next_wait(
            config.codex && !paused && codex_signed_in(),
            remote_due,
            next_reset(&providers, now_ms()),
        ));
        publish(&iface, Usage { providers }).await;
    }
}

/// How long until DeepSeek is asked again, also after a failed first read; `None` when never asked.
fn deepseek_due(asked: Option<Instant>) -> Option<Duration> {
    asked.map(|at| CLAUDE_EVERY.saturating_sub(at.elapsed()))
}

/// How long to sleep: until Claude or Grok is due (`None`: not asked) or a window resets, and at most a
/// minute while Codex is signed in; otherwise only now and then, for a sign-in to come.
fn next_wait(
    codex_signed_in: bool,
    claude_due_in: Option<Duration>,
    next_reset: Option<Duration>,
) -> Duration {
    let longest = if codex_signed_in {
        LOCAL_EVERY
    } else {
        NOTHING_SIGNED_IN_EVERY
    };
    [claude_due_in, next_reset]
        .into_iter()
        .flatten()
        .fold(longest, Duration::min)
        .max(MIN_WAIT)
}

/// How long until the next window resets, when `settle` starts it over.
fn next_reset(providers: &[Provider], now: i64) -> Option<Duration> {
    providers
        .iter()
        .flat_map(|provider| &provider.windows)
        .filter(|window| window.resets_at_ms > now)
        .map(|window| Duration::from_millis((window.resets_at_ms - now) as u64))
        .min()
}

/// How long until Claude is asked again after `outcome` (`None` when the read itself broke), the
/// `failures`th failure in a row.
fn wait_after(outcome: Option<Result<(), &ClaudeError>>, failures: usize) -> Duration {
    match outcome {
        Some(Ok(())) => CLAUDE_EVERY,
        // Only the sign-in file was read: look again soon, for Claude Code renewing it.
        Some(Err(ClaudeError::NeedsRefresh)) => CLAUDE_AT_MOST,
        Some(Err(ClaudeError::Offline)) => OFFLINE_RETRIES
            .get(failures.saturating_sub(1))
            .copied()
            .unwrap_or(CLAUDE_EVERY),
        Some(Err(ClaudeError::SignIn)) => CLAUDE_EVERY,
        Some(Err(ClaudeError::Busy)) | None => {
            let doubled = 2u32.saturating_pow(u32::try_from(failures).unwrap_or(u32::MAX));
            CLAUDE_EVERY.saturating_mul(doubled).min(CLAUDE_BACKOFF)
        }
    }
}

/// How soon after the last ask opening the page asks Claude again, after `last` went wrong (`None`: it
/// did not); `None` while its server is given time after failing.
fn page_wait(last: Option<ClaudeError>) -> Option<Duration> {
    match last {
        Some(ClaudeError::Busy) => None,
        // Nothing reached the server: offline, or only the sign-in file was read.
        Some(ClaudeError::Offline | ClaudeError::NeedsRefresh) => Some(OFFLINE_RETRIES[0]),
        Some(ClaudeError::SignIn) | None => Some(CLAUDE_AT_MOST),
    }
}

/// Whether Codex is signed in, so its logs may yet bring limits worth a look each minute.
fn codex_signed_in() -> bool {
    newest_sign_in(&codex_homes()).is_some()
}

/// Where Codex keeps its sign-in and logs: the user's own home, and the one Orca gives each account. A Codex started
/// in Orca's terminals renews its sign-in only there, and the one in the user's home runs out.
pub fn codex_homes() -> Vec<PathBuf> {
    let accounts = dirs::config_dir().unwrap_or_default().join("orca/codex-accounts");
    let orca = std::fs::read_dir(accounts).into_iter().flatten().flatten();
    std::iter::once(crate::assistant::codex_home())
        .chain(orca.map(|account| account.path().join("home")))
        .collect()
}

/// The `auth.json` written last in `homes`, and when.
// shortcut: of several accounts in Orca this is the one renewed last, not the one picked there; ask Orca if that matters.
fn newest_sign_in(homes: &[PathBuf]) -> Option<(PathBuf, std::time::SystemTime)> {
    homes
        .iter()
        .filter_map(|home| {
            let file = home.join("auth.json");
            let written = std::fs::metadata(&file).and_then(|file| file.modified()).ok()?;
            Some((file, written))
        })
        .max_by_key(|(_, written)| *written)
}

/// Stores and signals new numbers; the same ones again send nothing.
async fn publish(iface: &InterfaceRef<UsageService>, usage: Usage) {
    let mut service = iface.get_mut().await;
    if service.usage == usage {
        return;
    }
    service.usage = usage;
    if let Err(err) = service.usage_changed(iface.signal_emitter()).await {
        warn!("could not publish the AI usage: {err}");
    }
}

/// A window whose reset has passed starts over at 0, until the numbers are read again.
fn settle(provider: &mut Provider, now: i64) {
    for window in &mut provider.windows {
        if window.resets_at_ms > 0 && window.resets_at_ms <= now {
            window.percent = 0.0;
        }
    }
}

/// The marks newly passed, as (provider, window, percent, reset); each is warned about once per window.
fn marks_passed(
    providers: &[Provider],
    config: &Config,
    alerted: &mut Alerted,
    now: i64,
) -> Vec<(String, String, f64, i64)> {
    // Windows that have reset are forgotten; one with no known reset (0) only once it is low again.
    alerted.retain(|key, _| {
        key.rsplit('/')
            .next()
            .and_then(|r| r.parse::<i64>().ok())
            .is_none_or(|r| r == 0 || r > now)
    });
    let mut passed = Vec::new();
    for provider in providers {
        for window in &provider.windows {
            let level = if window.percent >= config.critical {
                2
            } else if window.percent >= config.warn {
                1
            } else {
                0
            };
            // Money used so far in the label ("Today · $1.20", see `add_usage`) is no part of the window's name; a
            // model ("Week · Opus") is.
            let name = window
                .label
                .split_once(" · ")
                .filter(|(_, after)| !after.starts_with(char::is_alphabetic))
                .map_or(window.label.as_str(), |(name, _)| name);
            // A reset read again a moment off (its fraction of a second changes) is the same window.
            let prefix = format!("{}/{name}/", provider.id);
            let key = alerted
                .keys()
                .find(|key| {
                    key.strip_prefix(&prefix)
                        .and_then(|r| r.parse::<i64>().ok())
                        .is_some_and(|r| (r - window.resets_at_ms).abs() < 60_000)
                })
                .cloned()
                .unwrap_or_else(|| format!("{prefix}{}", window.resets_at_ms));
            if level == 0 && window.resets_at_ms == 0 {
                alerted.remove(&key);
            }
            if level > alerted.get(&key).copied().unwrap_or(0) {
                alerted.insert(key, level);
                passed.push((
                    provider.name.clone(),
                    window.label.clone(),
                    window.percent,
                    window.resets_at_ms,
                ));
            }
        }
    }
    passed
}

/// Why Claude's limits could not be read.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ClaudeError {
    /// The sign-in ran out; Claude Code renews it once opened.
    NeedsRefresh,
    /// No sign-in, or the server turned it down.
    SignIn,
    /// No network (yet).
    Offline,
    /// The server failed or answered in a way not understood.
    Busy,
}

impl ClaudeError {
    /// What the page says, under the last numbers.
    fn note(self) -> &'static str {
        match self {
            ClaudeError::NeedsRefresh => "Open Claude Code to refresh its sign-in",
            ClaudeError::SignIn => "Sign in again with Claude Code",
            ClaudeError::Offline => "Offline; showing the last numbers",
            ClaudeError::Busy => "Could not reach Claude; showing the last numbers",
        }
    }
}

/// Where Claude Code keeps its sign-in.
fn claude_sign_in() -> std::path::PathBuf {
    crate::assistant::claude_config_dir().join(".credentials.json")
}

/// Claude with its plan, before any limits are read.
fn claude_shell() -> Provider {
    Provider {
        id: "claude".into(),
        name: "Claude".into(),
        // As the assistant's Settings and Claude Code name it ("Team").
        plan: crate::assistant::claude_plan(),
        ..Provider::default()
    }
}

/// Claude's limits now, with Claude Code's sign-in (read, never refreshed: that is Claude Code's to do).
fn read_claude() -> Result<Provider, ClaudeError> {
    let text = std::fs::read_to_string(claude_sign_in()).map_err(|_| ClaudeError::SignIn)?;
    let sign_in: Value = serde_json::from_str(&text).map_err(|_| ClaudeError::SignIn)?;
    let oauth = &sign_in["claudeAiOauth"];
    let token = oauth["accessToken"].as_str().ok_or(ClaudeError::SignIn)?;
    if oauth["expiresAt"]
        .as_i64()
        .is_some_and(|expires| expires <= now_ms())
    {
        return Err(ClaudeError::NeedsRefresh);
    }
    let response: Value =
        crate::http::get("https://api.anthropic.com/api/oauth/usage", CLAUDE_TIMEOUT)
            .header("Authorization", &format!("Bearer {token}"))
            .header("anthropic-beta", "oauth-2025-04-20")
            // Said plainly who asks, never another app.
            .header("User-Agent", concat!("Island/", env!("CARGO_PKG_VERSION")))
            .call()
            .and_then(|mut reply| reply.body_mut().read_json())
            .map_err(|err| {
                warn!("could not read Claude's usage: {err}");
                match err {
                    ureq::Error::StatusCode(401 | 403) => ClaudeError::SignIn,
                    ureq::Error::StatusCode(_) | ureq::Error::Json(_) => ClaudeError::Busy,
                    _ => ClaudeError::Offline,
                }
            })?;
    Ok(Provider {
        windows: claude_windows(&response),
        updated_ms: now_ms(),
        ..claude_shell()
    })
}

/// The limits Claude reports for this plan, in its order: "5 hours", "Week", "Week · Opus"…
fn claude_windows(response: &Value) -> Vec<Window> {
    if let Some(limits) = response["limits"].as_array() {
        return limits
            .iter()
            .filter_map(|limit| {
                let label = match limit["group"].as_str().or(limit["kind"].as_str())? {
                    "session" => "5 hours".to_owned(),
                    "weekly" | "weekly_all" | "weekly_scoped" => "Week".to_owned(),
                    other => title_case(other),
                };
                let model = limit["scope"]["model"]["display_name"]
                    .as_str()
                    .filter(|m| !m.is_empty());
                Some(Window {
                    label: model.map_or(label.clone(), |model| format!("{label} · {model}")),
                    percent: limit["percent"].as_f64()?,
                    resets_at_ms: limit["resets_at"].as_str().map_or(0, rfc3339_ms),
                })
            })
            .collect();
    }
    // The older shape: one object per window.
    [
        ("five_hour", "5 hours"),
        ("seven_day", "Week"),
        ("seven_day_opus", "Week · Opus"),
    ]
    .iter()
    .filter_map(|(key, label)| {
        let window = response.get(*key).filter(|w| !w.is_null())?;
        Some(Window {
            label: (*label).into(),
            percent: window["utilization"].as_f64()?,
            resets_at_ms: window["resets_at"].as_str().map_or(0, rfc3339_ms),
        })
    })
    .collect()
}

/// Why an OpenCode Go plan's limits could not be read.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum OpencodeError {
    /// The key was turned down.
    SignIn,
    /// No network (yet).
    Offline,
    /// The server failed or answered in a way not understood.
    Busy,
}

impl OpencodeError {
    /// What the page says, under the last numbers.
    fn note(self) -> &'static str {
        match self {
            OpencodeError::SignIn => "opencode turned the Go key down; sign in again with opencode",
            OpencodeError::Offline => "Offline; showing the last numbers",
            OpencodeError::Busy => "Could not read opencode's limits; showing the last numbers",
        }
    }

    /// Its failures map onto Claude's, so all back off alike.
    fn as_claude(self) -> ClaudeError {
        match self {
            OpencodeError::SignIn => ClaudeError::SignIn,
            OpencodeError::Offline => ClaudeError::Offline,
            OpencodeError::Busy => ClaudeError::Busy,
        }
    }
}

/// The opencode card with nothing read yet.
fn opencode_shell() -> Provider {
    Provider {
        id: "opencode".into(),
        name: "opencode".into(),
        plan: "Go".into(),
        ..Provider::default()
    }
}

/// How long until opencode is asked again: the same pauses as Claude's.
fn opencode_wait_after(outcome: Option<Result<(), &OpencodeError>>, failures: usize) -> Duration {
    let mapped = outcome.map(|result| result.map_err(|err| err.as_claude()));
    wait_after(
        mapped.as_ref().map(|result| result.as_ref().map(|_| ())),
        failures,
    )
}

/// opencode's take on `page_wait`.
fn opencode_page_wait(last: Option<OpencodeError>) -> Option<Duration> {
    page_wait(last.map(OpencodeError::as_claude))
}

/// The OpenCode Go plan's limits now, with the plan's API key (never shown, logged or kept).
fn read_opencode() -> Result<Provider, OpencodeError> {
    let key = crate::assistant::opencode_go_key().ok_or(OpencodeError::SignIn)?;
    read_opencode_at(&key, OPENCODE_USAGE)
}

/// As `read_opencode`, asking `url`: tests ask a server of their own.
fn read_opencode_at(key: &str, url: &str) -> Result<Provider, OpencodeError> {
    let response: Value = crate::http::get(url, CLAUDE_TIMEOUT)
        .header("Authorization", &format!("Bearer {key}"))
        // Said plainly who asks, never another app.
        .header("User-Agent", concat!("Island/", env!("CARGO_PKG_VERSION")))
        .call()
        .and_then(|mut reply| reply.body_mut().read_json())
        .map_err(|err| {
            warn!("could not read opencode's usage: {err}");
            match err {
                ureq::Error::StatusCode(401 | 403) => OpencodeError::SignIn,
                ureq::Error::StatusCode(_) | ureq::Error::Json(_) => OpencodeError::Busy,
                _ => OpencodeError::Offline,
            }
        })?;
    opencode_live(&response, now_ms()).ok_or(OpencodeError::Busy)
}

/// The answer of the usage endpoint as a card: the 5-hour (rolling), weekly and monthly limits that came with a percentage.
/// `None` when none did (not the shape this reads), so the page says it could not read them rather than showing zeros.
fn opencode_live(response: &Value, now: i64) -> Option<Provider> {
    let usage = &response["usage"];
    let windows: Vec<Window> = [("rolling", "5 hours"), ("weekly", "Week"), ("monthly", "Month")]
        .into_iter()
        .filter_map(|(key, label)| {
            let percent = usage[key]["percent"].as_f64()?;
            Some(Window {
                label: label.into(),
                percent: percent.clamp(0.0, 100.0),
                resets_at_ms: usage[key]["resetsAt"].as_str().map(rfc3339_ms).unwrap_or(0),
            })
        })
        .collect();
    if windows.is_empty() {
        return None;
    }
    Some(Provider {
        windows,
        updated_ms: now,
        ..opencode_shell()
    })
}

/// Why DeepSeek's balance could not be read.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DeepseekError {
    /// No API key saved yet.
    NoKey,
    /// The key was turned down.
    BadKey,
    /// No network (yet).
    Offline,
    /// The server failed or answered in a way not understood.
    Busy,
}

impl DeepseekError {
    /// What the card says.
    fn note(self) -> &'static str {
        match self {
            DeepseekError::NoKey => "Add your DeepSeek API key in Settings > Island > AI Usage",
            DeepseekError::BadKey => "DeepSeek turned the API key down; check it in Settings",
            DeepseekError::Offline => "Offline; showing the last balance",
            DeepseekError::Busy => "Could not reach DeepSeek; showing the last balance",
        }
    }
}

/// Where the DeepSeek API key is kept: a file of the user's own (`~/.config/niro/deepseek-api-key`, mode 600, one line),
/// which Settings writes; or `DEEPSEEK_API_KEY` in the environment the daemon got from the login shell.
pub fn deepseek_key_file() -> PathBuf {
    dirs::config_dir()
        .unwrap_or_else(std::env::temp_dir)
        .join("niro")
        .join("deepseek-api-key")
}

/// The API key, or `None`: the file first, then the environment.
fn deepseek_key() -> Option<String> {
    let from_file = std::fs::read_to_string(deepseek_key_file())
        .ok()
        .map(|text| text.trim().to_string())
        .filter(|key| !key.is_empty());
    from_file.or_else(|| {
        std::env::var("DEEPSEEK_API_KEY")
            .ok()
            .map(|key| key.trim().to_string())
            .filter(|key| !key.is_empty())
    })
}

/// A DeepSeek card with nothing to read yet, saying why (a missing key is the card's own words, the rest a warning above).
fn deepseek_shell(why: DeepseekError) -> Provider {
    Provider {
        id: "deepseek".into(),
        name: "DeepSeek".into(),
        plan: "API".into(),
        note: if why == DeepseekError::NoKey { String::new() } else { why.note().into() },
        empty: why.note().into(),
        ..Provider::default()
    }
}

/// DeepSeek's balance now, with the API key (the request is the one DeepSeek documents for it), and what the
/// balance fell by today and this week: DeepSeek reports no usage, so it is read off the balance seen over time.
fn read_deepseek() -> Result<Provider, DeepseekError> {
    let key = deepseek_key().ok_or(DeepseekError::NoKey)?;
    let response = fetch_deepseek(&key, DEEPSEEK_BALANCE)?;
    let now = now_ms();
    let mut card = deepseek_live(&response, now).ok_or(DeepseekError::Busy)?;
    if let Some((symbol, total)) = deepseek_total(&response) {
        let file = deepseek_history_file();
        let mut samples: Vec<(i64, f64)> =
            std::fs::read(&file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        record(&mut samples, now, total);
        if let Some(dir) = file.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let _ = std::fs::write(&file, serde_json::to_vec(&samples).unwrap_or_default());
        add_usage(&mut card, symbol, total, &samples, now);
    }
    Ok(card)
}

/// The same, from `url` with `key`.
#[cfg(test)]
fn read_deepseek_at(key: &str, url: &str) -> Result<Provider, DeepseekError> {
    deepseek_live(&fetch_deepseek(key, url)?, now_ms()).ok_or(DeepseekError::Busy)
}

fn fetch_deepseek(key: &str, url: &str) -> Result<Value, DeepseekError> {
    crate::http::get(url, CLAUDE_TIMEOUT)
        .header("Authorization", &format!("Bearer {key}"))
        .header("Accept", "application/json")
        // Said plainly who asks, never another app.
        .header("User-Agent", concat!("Island/", env!("CARGO_PKG_VERSION")))
        .call()
        .and_then(|mut reply| reply.body_mut().read_json())
        .map_err(|err| {
            // Never the key in the log: the error carries the status, not the headers.
            warn!("could not read DeepSeek's balance: {err}");
            match err {
                ureq::Error::StatusCode(401 | 403) => DeepseekError::BadKey,
                ureq::Error::StatusCode(_) | ureq::Error::Json(_) => DeepseekError::Busy,
                _ => DeepseekError::Offline,
            }
        })
}

/// Where the balances seen are kept: `(when in ms, balance)`, a week or two of them.
fn deepseek_history_file() -> PathBuf {
    dirs::state_dir().or_else(dirs::data_local_dir).unwrap_or_default().join("niro-control").join("deepseek-balance.json")
}

/// The currency symbol and balance of the currency DeepSeek lists, USD before CNY.
fn deepseek_total(response: &Value) -> Option<(&'static str, f64)> {
    let infos = response["balance_infos"].as_array()?;
    let info = infos.iter().find(|i| i["currency"] == "USD").or(infos.first())?;
    let total = info["total_balance"].as_str().and_then(|t| t.parse().ok()).or_else(|| info["total_balance"].as_f64())?;
    Some((if info["currency"] == "CNY" { "¥" } else { "$" }, total))
}

/// Keeps the balance when it changed, or when the last one is old; forgets what is older than two weeks.
fn record(samples: &mut Vec<(i64, f64)>, now: i64, total: f64) {
    const OLD: i64 = 6 * 3_600_000;
    if samples.last().is_none_or(|&(at, last)| last != total || now - at >= OLD) {
        samples.push((now, total));
    }
    samples.retain(|&(at, _)| now - at <= 14 * 86_400_000);
}

/// What the balance fell by since `since` (a rise is a top-up, not a refund of use), and what it was worth then
/// with the top-ups since: the part used is the share of that.
fn used_since(samples: &[(i64, f64)], since: i64) -> Option<(f64, f64)> {
    let before = samples.iter().rev().find(|s| s.0 < since);
    let mut inside = samples.iter().filter(|s| s.0 >= since);
    let mut prev = before.or_else(|| inside.next())?.1;
    let (mut spent, mut base) = (0.0, prev);
    for &(_, balance) in inside {
        if balance < prev {
            spent += prev - balance;
        } else {
            base += balance - prev;
        }
        prev = balance;
    }
    Some((spent, base))
}

/// Today's and this week's use as limits: the balance's share used, starting over at midnight and on Monday.
fn add_usage(card: &mut Provider, symbol: &str, total: f64, samples: &[(i64, f64)], now: i64) {
    use chrono::{Datelike, Duration as Days, Local, TimeZone};
    card.plan = format!("API · {symbol}{total:.2}");
    let Some(today) = Local.timestamp_millis_opt(now).single().map(|t| t.date_naive()) else { return };
    let start = |day: chrono::NaiveDate| {
        day.and_hms_opt(0, 0, 0).and_then(|t| Local.from_local_datetime(&t).earliest()).map_or(0, |t| t.timestamp_millis())
    };
    let monday = today - Days::days(i64::from(today.weekday().num_days_from_monday()));
    for (name, from, until) in [("Today", today, today + Days::days(1)), ("Week", monday, monday + Days::days(7))] {
        let (spent, base) = used_since(samples, start(from)).unwrap_or((0.0, total));
        let percent = if base > 0.0 { (spent / base * 100.0).min(100.0) } else { 0.0 };
        card.windows.push(Window { label: format!("{name} · {symbol}{spent:.2}"), percent, resets_at_ms: start(until) });
    }
}

/// The answer of DeepSeek's balance endpoint as a card: no limits, the balance in words (one line for each currency).
fn deepseek_live(response: &Value, now: i64) -> Option<Provider> {
    let infos = response["balance_infos"].as_array()?;
    let money = |value: &Value| -> Option<f64> {
        value
            .as_str()
            .and_then(|text| text.parse::<f64>().ok())
            .or_else(|| value.as_f64())
    };
    let mut lines = Vec::new();
    for info in infos {
        let currency = info["currency"].as_str().unwrap_or("");
        let total = money(&info["total_balance"])?;
        let symbol = match currency {
            "USD" => "$",
            "CNY" => "¥",
            _ => "",
        };
        let mut line = format!("{symbol}{total:.2}{}", if symbol.is_empty() { format!(" {currency}") } else { String::new() });
        let granted = money(&info["granted_balance"]).unwrap_or(0.0);
        let topped = money(&info["topped_up_balance"]).unwrap_or(0.0);
        if granted > 0.0 || topped > 0.0 {
            line.push_str(&format!("  (topped up {topped:.2}, granted {granted:.2})"));
        }
        lines.push(line);
    }
    let available = response["is_available"].as_bool().unwrap_or(true);
    let empty = if lines.is_empty() {
        "No balance reported".to_string()
    } else {
        format!("Balance {}", lines.join("  ·  "))
    };
    Some(Provider {
        id: "deepseek".into(),
        name: "DeepSeek".into(),
        plan: "API".into(),
        updated_ms: now,
        note: if available { String::new() } else { "The balance is too low to call the API".into() },
        empty,
        ..Provider::default()
    })
}

/// Why Grok's allowance could not be read.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum GrokError {
    /// The sign-in ran out; Grok renews it once opened.
    NeedsRefresh,
    /// No sign-in, or the server turned it down.
    SignIn,
    /// No network (yet).
    Offline,
    /// The server failed or answered in a way not understood.
    Busy,
}

impl GrokError {
    /// What the page says, under the last numbers.
    fn note(self) -> &'static str {
        match self {
            GrokError::NeedsRefresh => "Open Grok to refresh its sign-in",
            GrokError::SignIn => "Sign in again with Grok",
            GrokError::Offline => "Offline; showing the last numbers",
            GrokError::Busy => "Could not reach Grok; showing the last numbers",
        }
    }

    /// Grok's failures map onto Claude's, so both back off alike.
    fn as_claude(self) -> ClaudeError {
        match self {
            GrokError::NeedsRefresh => ClaudeError::NeedsRefresh,
            GrokError::SignIn => ClaudeError::SignIn,
            GrokError::Offline => ClaudeError::Offline,
            GrokError::Busy => ClaudeError::Busy,
        }
    }
}

/// Where Grok keeps its sign-in.
fn grok_auth() -> std::path::PathBuf {
    crate::assistant::grok_home().join("auth.json")
}

/// Grok with its plan, before its allowance is read.
fn grok_shell() -> Provider {
    Provider {
        id: "grok".into(),
        name: "Grok".into(),
        plan: crate::assistant::grok_plan(),
        ..Provider::default()
    }
}

/// How long until Grok is asked again; the same pauses as Claude's, it is the same kind of request.
fn grok_wait_after(outcome: Option<Result<(), &GrokError>>, failures: usize) -> Duration {
    let mapped = outcome.map(|result| result.map_err(|err| err.as_claude()));
    wait_after(
        mapped.as_ref().map(|result| result.as_ref().map(|_| ())),
        failures,
    )
}

/// Grok's take on `page_wait`.
fn grok_page_wait(last: Option<GrokError>) -> Option<Duration> {
    page_wait(last.map(GrokError::as_claude))
}

/// Grok's allowance now, with Grok's sign-in (read, never refreshed: that is Grok's to do).
fn read_grok() -> Result<Provider, GrokError> {
    Ok(grok_live(&grok_billing()?, now_ms()))
}

/// What Grok's billing says for this sign-in, as its CLI's /usage asks.
fn grok_billing() -> Result<Value, GrokError> {
    let sign_in = crate::assistant::grok_sign_in().ok_or(GrokError::SignIn)?;
    if sign_in.expires_ms > 0 && sign_in.expires_ms <= now_ms() {
        return Err(GrokError::NeedsRefresh);
    }
    let mut request = crate::http::get(&crate::assistant::grok_billing_url(), CLAUDE_TIMEOUT)
        .header("Authorization", &format!("Bearer {}", sign_in.token))
        .header("X-XAI-Token-Auth", "xai-grok-cli")
        .header("x-userid", &sign_in.user_id)
        // Said plainly who asks, never another app.
        .header("User-Agent", concat!("Island/", env!("CARGO_PKG_VERSION")));
    if let Some(version) = crate::assistant::grok_client_version() {
        request = request.header("x-grok-client-version", &version);
    }
    let response: Value = request
        .call()
        .and_then(|mut reply| reply.body_mut().read_json())
        .map_err(|err| {
            warn!("could not read Grok's usage: {err}");
            match err {
                ureq::Error::StatusCode(401 | 403) => GrokError::SignIn,
                ureq::Error::StatusCode(_) | ureq::Error::Json(_) => GrokError::Busy,
                _ => GrokError::Offline,
            }
        })?;
    Ok(response)
}

/// The allowance Grok's /usage shows: the included share of this period, and on-demand once it is used.
fn grok_live(response: &Value, now: i64) -> Provider {
    let config = &response["config"];
    let mut windows = Vec::new();
    let resets = config["currentPeriod"]["end"]
        .as_str()
        .or(config["billingPeriodEnd"].as_str())
        .map(rfc3339_ms)
        .unwrap_or(0);
    if let Some(percent) = config["creditUsagePercent"].as_f64() {
        windows.push(Window {
            label: grok_period(config["currentPeriod"]["type"].as_str().unwrap_or_default()),
            percent,
            resets_at_ms: resets,
        });
    } else if let (Some(limit), Some(used)) = (
        config["monthlyLimit"]["val"]
            .as_i64()
            .or(config["monthly_limit"]["val"].as_i64()),
        config["used"]["val"].as_i64(),
    ) && limit > 0
    {
        windows.push(Window {
            label: "Month".into(),
            percent: used as f64 / limit as f64 * 100.0,
            resets_at_ms: resets,
        });
    }
    let cap = config["onDemandCap"]["val"].as_i64().unwrap_or(0);
    let extra = config["onDemandUsed"]["val"].as_i64().unwrap_or(0);
    if cap > 0 && extra > 0 {
        windows.push(Window {
            label: "On demand".into(),
            percent: extra as f64 / cap as f64 * 100.0,
            resets_at_ms: resets,
        });
    }
    // A Free plan reports its week but no share of it: nothing to draw, so the page says why.
    let empty = if windows.is_empty() {
        "Grok doesn’t share how much of this plan is used".into()
    } else {
        String::new()
    };
    Provider {
        windows,
        updated_ms: now,
        empty,
        ..grok_shell()
    }
}

/// Grok's period type ("WEEKLY") as a window label.
fn grok_period(kind: &str) -> String {
    let kind = kind.to_ascii_lowercase();
    if kind.contains("week") {
        "Week".into()
    } else if kind.contains("month") {
        "Month".into()
    } else if kind.contains("day") {
        "Day".into()
    } else {
        "Limit".into()
    }
}

/// ChatGPT's plan and limits: asked as Codex's /status does, as often as Claude's, and in between as Codex
/// last saw them in its logs (read again only when its newest log changed).
#[derive(Default)]
struct CodexReader {
    seen: Option<(PathBuf, std::time::SystemTime)>,
    last: Option<Provider>,
    live: Option<Provider>,
    asked: Option<Instant>,
    /// When `auth.json` was written, as ChatGPT refused the sign-in in it (see `still_refused`).
    refused: Option<std::time::SystemTime>,
    /// What `read` gave last, shown again while the screen is locked.
    shown: Option<Provider>,
}

/// Whether the sign-in ChatGPT refused is still the one on disk (`sign_in`: when `auth.json` was written last). Asked
/// again on its own it is only refused again, every ten minutes for as long as Codex is not opened to renew it.
fn still_refused(refused: Option<std::time::SystemTime>, sign_in: Option<std::time::SystemTime>) -> bool {
    refused.is_some() && refused == sign_in
}

impl CodexReader {
    /// The newest of what ChatGPT said and what Codex logged, with the plan as ChatGPT says it now (an
    /// upgrade shows at once); `None` without Codex. `forced`: the page opened; `paused`: the screen is locked.
    fn read(&mut self, forced: bool, paused: bool) -> Option<Provider> {
        let due = |every| self.asked.is_none_or(|at: Instant| at.elapsed() >= every);
        let homes = codex_homes();
        let (file, sign_in) = newest_sign_in(&homes).unzip();
        // Opening the page still asks: the sign-in may work again.
        if (forced && due(CLAUDE_AT_MOST))
            || (!paused && due(CLAUDE_EVERY) && !still_refused(self.refused, sign_in))
        {
            self.asked = Some(Instant::now());
            // Failed (offline, signed out), the last answer stands and the logs fill in.
            match file.ok_or(false).and_then(|file| read_codex_live(&file)) {
                Ok(fresh) => {
                    // Another plan than the assistant knows: it looks at the models again.
                    crate::assistant::plan_seen("codex", &fresh.plan);
                    self.live = Some(fresh);
                    self.refused = None;
                }
                Err(true) => self.refused = sign_in,
                Err(false) => {}
            }
        }
        let logged = self.read_logs(&homes);
        self.shown = match (self.live.clone(), logged) {
            (Some(live), Some(logged)) if logged.updated_ms > live.updated_ms => Some(Provider {
                plan: live.plan,
                ..logged
            }),
            (Some(live), _) => Some(live),
            (None, logged) => logged,
        };
        self.shown.clone()
    }

    /// The limits in Codex's newest logs. Both the user's Codex (`homes`) and Island's are looked at.
    fn read_logs(&mut self, homes: &[PathBuf]) -> Option<Provider> {
        // Each folder's newest, so a long history of the user's own never hides Island's fresh ones.
        let mut files = Vec::new();
        let island = crate::store::data_dir().join("codex");
        for home in homes.iter().chain([&island]) {
            let mut newest = Vec::new();
            newest_logs(&home.join("sessions"), &mut newest);
            files.extend(newest);
        }
        let modified = |file: &PathBuf| std::fs::metadata(file).and_then(|m| m.modified()).ok();
        files.sort_by_key(|file| std::cmp::Reverse(modified(file)));
        let newest = files
            .first()
            .and_then(|file| Some((file.clone(), modified(file)?)));
        if newest.is_some() && newest == self.seen {
            return self.last.clone();
        }
        self.seen = newest;
        self.last = files
            .iter()
            .take(CODEX_FILES)
            .find_map(|file| codex_limits(file));
        self.last.clone()
    }
}

/// ChatGPT's plan and limits now, with Codex's sign-in in `file` (read, never refreshed: that is Codex's to do);
/// `Err` when signed out, offline or refused: `Err(true)` when ChatGPT refused the sign-in itself.
fn read_codex_live(file: &Path) -> Result<Provider, bool> {
    let text = std::fs::read_to_string(file).map_err(|_| false)?;
    let sign_in: Value = serde_json::from_str(&text).map_err(|_| false)?;
    let token = sign_in["tokens"]["access_token"].as_str().ok_or(false)?;
    let mut request = crate::http::get(CODEX_USAGE, CLAUDE_TIMEOUT)
        .header("Authorization", &format!("Bearer {token}"))
        // Said plainly who asks, never another app.
        .header("User-Agent", concat!("Island/", env!("CARGO_PKG_VERSION")));
    if let Some(account) = sign_in["tokens"]["account_id"].as_str() {
        request = request.header("ChatGPT-Account-Id", account);
    }
    let response: Value = request
        .call()
        .and_then(|mut reply| reply.body_mut().read_json())
        .map_err(|err| {
            warn!("could not read ChatGPT's usage: {err}");
            matches!(err, ureq::Error::StatusCode(401 | 403))
        })?;
    Ok(codex_live(&response, now_ms()))
}

/// The answer of ChatGPT's usage endpoint as a provider read at `now`.
fn codex_live(response: &Value, now: i64) -> Provider {
    let limits = &response["rate_limit"];
    let windows = ["primary_window", "secondary_window"]
        .iter()
        .filter_map(|key| {
            let window = limits.get(*key).filter(|w| !w.is_null())?;
            Some(Window {
                label: window_label(window["limit_window_seconds"].as_i64().unwrap_or(0) / 60),
                percent: window["used_percent"].as_f64()?,
                resets_at_ms: window["reset_at"].as_i64().map_or(0, |s| s * 1000),
            })
        })
        .collect();
    Provider {
        id: "codex".into(),
        name: "ChatGPT".into(),
        plan: crate::assistant::codex_plan(response["plan_type"].as_str().unwrap_or_default()),
        windows,
        updated_ms: now,
        ..Provider::default()
    }
}

/// The newest limits in one Codex log, from its last part.
fn codex_limits(file: &Path) -> Option<Provider> {
    use std::io::{Read, Seek, SeekFrom};
    let mut log = std::fs::File::open(file).ok()?;
    let length = log.metadata().ok()?.len();
    log.seek(SeekFrom::Start(length.saturating_sub(CODEX_TAIL)))
        .ok()?;
    let mut tail = Vec::new();
    log.read_to_end(&mut tail).ok()?;
    let text = String::from_utf8_lossy(&tail);
    let (limits, at) = text.lines().rev().find_map(|line| {
        // Most lines are messages; only parse the ones that can hold limits.
        if !line.contains("rate_limits") {
            return None;
        }
        let event: Value = serde_json::from_str(line).ok()?;
        let limits = find_key(&event, "rate_limits")?.clone();
        Some((limits, event["timestamp"].as_str().map_or(0, rfc3339_ms)))
    })?;
    let modified = std::fs::metadata(file)
        .and_then(|m| m.modified())
        .map(|t| chrono::DateTime::<chrono::Local>::from(t).timestamp_millis())
        .unwrap_or(0);
    Some(Provider {
        id: "codex".into(),
        name: "ChatGPT".into(),
        plan: crate::assistant::codex_plan(limits["plan_type"].as_str().unwrap_or_default()),
        windows: codex_windows(&limits),
        updated_ms: if at > 0 { at } else { modified },
        note: "As of Codex’s last use".into(),
        ..Provider::default()
    })
}

/// Codex's session logs, newest first: sessions/<year>/<month>/<day>/*.jsonl.
fn newest_logs(dir: &Path, files: &mut Vec<PathBuf>) {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    let mut entries: Vec<PathBuf> = entries.flatten().map(|e| e.path()).collect();
    entries.sort_by(|a, b| b.cmp(a));
    for path in entries {
        if files.len() >= CODEX_FILES {
            return;
        }
        if path.is_dir() {
            newest_logs(&path, files);
        } else if path.extension().is_some_and(|e| e == "jsonl") {
            files.push(path);
        }
    }
}

/// The primary and secondary limits ChatGPT reports.
fn codex_windows(limits: &Value) -> Vec<Window> {
    ["primary", "secondary"]
        .iter()
        .filter_map(|key| {
            let window = limits.get(*key).filter(|w| !w.is_null())?;
            Some(Window {
                label: window_label(window["window_minutes"].as_i64().unwrap_or(0)),
                percent: window["used_percent"].as_f64()?,
                resets_at_ms: window["resets_at"].as_i64().map_or(0, |s| s * 1000),
            })
        })
        .collect()
}

/// A window of `minutes` as people say it: "5 hours", "Week", "30 days".
fn window_label(minutes: i64) -> String {
    match minutes {
        300 => "5 hours".to_owned(),
        10080 => "Week".to_owned(),
        m if m > 0 && m % 1440 == 0 => format!("{} days", m / 1440),
        m if m > 0 => format!("{} hours", (m + 30) / 60),
        _ => "Limit".to_owned(),
    }
}

/// The first value under `key`, at any depth.
fn find_key<'a>(value: &'a Value, key: &str) -> Option<&'a Value> {
    match value {
        Value::Object(map) => map
            .get(key)
            .filter(|v| !v.is_null())
            .or_else(|| map.values().find_map(|v| find_key(v, key))),
        Value::Array(items) => items.iter().find_map(|v| find_key(v, key)),
        _ => None,
    }
}

/// 0 when the time does not parse.
fn rfc3339_ms(text: &str) -> i64 {
    chrono::DateTime::parse_from_rfc3339(text).map_or(0, |t| t.timestamp_millis())
}

/// A limit's kind as a label: "weekly_opus" reads "Weekly Opus".
fn title_case(text: &str) -> String {
    text.split(['_', ' '])
        .filter(|word| !word.is_empty())
        .map(|word| {
            let mut chars = word.chars();
            chars.next().map_or(String::new(), |first| {
                first.to_uppercase().chain(chars).collect()
            })
        })
        .collect::<Vec<_>>()
        .join(" ")
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn reads_deepseeks_balance_in_each_currency() {
        let both = json!({"is_available": true, "balance_infos": [
            {"currency": "USD", "total_balance": "12.50", "granted_balance": "2.50", "topped_up_balance": "10.00"},
            {"currency": "CNY", "total_balance": "110.00", "granted_balance": "0.00", "topped_up_balance": "110.00"}]});
        let card = deepseek_live(&both, 5_000).unwrap();
        assert_eq!((card.id.as_str(), card.name.as_str(), card.updated_ms), ("deepseek", "DeepSeek", 5_000));
        assert!(card.windows.is_empty() && card.note.is_empty());
        assert!(card.empty.contains("$12.50") && card.empty.contains("topped up 10.00, granted 2.50"), "{}", card.empty);
        assert!(card.empty.contains("¥110.00"), "{}", card.empty);
        // An account that cannot call the API says so.
        let empty = json!({"is_available": false, "balance_infos": [
            {"currency": "USD", "total_balance": "0.00", "granted_balance": "0.00", "topped_up_balance": "0.00"}]});
        assert_eq!(deepseek_live(&empty, 1).unwrap().note, "The balance is too low to call the API");
        // An answer that is not a balance is refused, not shown as zero.
        assert!(deepseek_live(&json!({"error": {"message": "nope"}}), 1).is_none());
        assert!(deepseek_live(&json!({"balance_infos": [{"currency": "USD", "total_balance": "abc"}]}), 1).is_none());
    }

    /// A one-answer HTTP server on a free port: reads the request, sends `status` and `body`, hands back what was asked.
    fn serve_once(status: &'static str, body: &'static str) -> (String, std::thread::JoinHandle<String>) {
        use std::io::{Read, Write};
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/user/balance", listener.local_addr().unwrap());
        let handle = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut asked = Vec::new();
            let mut buffer = [0u8; 1024];
            while !asked.windows(4).any(|w| w == b"\r\n\r\n") {
                let n = stream.read(&mut buffer).unwrap();
                if n == 0 {
                    break;
                }
                asked.extend_from_slice(&buffer[..n]);
            }
            let reply = format!(
                "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            stream.write_all(reply.as_bytes()).unwrap();
            String::from_utf8_lossy(&asked).to_string()
        });
        (url, handle)
    }

    #[test]
    fn asks_deepseek_with_the_key_and_shows_the_balance() {
        let (url, server) = serve_once(
            "200 OK",
            r#"{"is_available":true,"balance_infos":[{"currency":"USD","total_balance":"3.25","granted_balance":"0.00","topped_up_balance":"3.25"}]}"#,
        );
        let card = read_deepseek_at("sk-test-key-123", &url).expect("a balance");
        let asked = server.join().unwrap();
        assert!(asked.starts_with("GET /user/balance"), "{asked}");
        assert!(asked.to_lowercase().contains("authorization: bearer sk-test-key-123"), "{asked}");
        assert!(card.empty.contains("$3.25"), "{}", card.empty);
    }

    #[test]
    fn deepseek_use_is_what_the_balance_fell_by() {
        let day = 86_400_000;
        // 10.00 → 9.00 (used 1.00) → topped up to 29.00 → 28.50 (used 0.50): 1.50 used of 10 + 20 in.
        let seen = [(day, 10.0), (day + 1, 9.0), (day + 2, 29.0), (day + 3, 28.5)];
        let (spent, base) = used_since(&seen, day).unwrap();
        assert!((spent - 1.5).abs() < 1e-9 && (base - 30.0).abs() < 1e-9, "{spent} {base}");
        assert_eq!(used_since(&seen, 5 * day), Some((0.0, 28.5)), "nothing since: from the last balance seen");
        assert_eq!(used_since(&[], 0), None);
        let mut kept = vec![(1, 5.0)];
        record(&mut kept, 2, 5.0);
        assert_eq!(kept.len(), 1, "the same balance, soon: not kept twice");
        record(&mut kept, 3, 4.0);
        assert_eq!(kept.len(), 2);
    }

    #[test]
    fn deepseek_is_due_once_asked() {
        assert_eq!(deepseek_due(None), None);
        let wait = deepseek_due(Some(Instant::now())).unwrap();
        assert!(wait > Duration::ZERO && wait <= CLAUDE_EVERY);
    }

    #[test]
    fn deepseek_failures_are_told_apart() {
        let (url, server) = serve_once("401 Unauthorized", r#"{"error":{"message":"Authentication Fails"}}"#);
        assert_eq!(read_deepseek_at("sk-bad", &url).unwrap_err(), DeepseekError::BadKey);
        server.join().unwrap();
        let (url, server) = serve_once("500 Internal Server Error", "{}");
        assert_eq!(read_deepseek_at("sk-x", &url).unwrap_err(), DeepseekError::Busy);
        server.join().unwrap();
        let (url, server) = serve_once("200 OK", "not json");
        assert_eq!(read_deepseek_at("sk-x", &url).unwrap_err(), DeepseekError::Busy);
        server.join().unwrap();
        // Nothing listening: offline.
        let closed = {
            let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            format!("http://{}/user/balance", listener.local_addr().unwrap())
        };
        assert_eq!(read_deepseek_at("sk-x", &closed).unwrap_err(), DeepseekError::Offline);
    }

    #[test]
    fn reads_opencodes_three_limits() {
        let reply = json!({"usage": {
            "rolling": {"status": "ok", "percent": 12, "resetsAt": "2026-08-14T07:51:13Z"},
            "weekly": {"status": "ok", "percent": 41.5, "resetsAt": "2026-08-17T00:00:00Z"},
            "monthly": {"status": "ok", "percent": 140, "resetsAt": "2026-08-21T13:05:13Z"},
        }});
        let card = opencode_live(&reply, 9_000).unwrap();
        assert_eq!((card.id.as_str(), card.name.as_str(), card.plan.as_str(), card.updated_ms), ("opencode", "opencode", "Go", 9_000));
        let shown: Vec<_> = card.windows.iter().map(|w| (w.label.as_str(), w.percent)).collect();
        // A percentage past the limit is drawn as the limit.
        assert_eq!(shown, [("5 hours", 12.0), ("Week", 41.5), ("Month", 100.0)]);
        assert_eq!(card.windows[0].resets_at_ms, rfc3339_ms("2026-08-14T07:51:13Z"));
        // A limit with no percentage is left out; none at all is not this shape.
        let part = json!({"usage": {"weekly": {"status": "ok", "percent": 3}, "monthly": {"status": "ok"}}});
        assert_eq!(opencode_live(&part, 1).unwrap().windows.len(), 1);
        assert_eq!(opencode_live(&part, 1).unwrap().windows[0].resets_at_ms, 0);
        assert!(opencode_live(&json!({"usage": {}}), 1).is_none());
        assert!(opencode_live(&json!({"error": "nope"}), 1).is_none());
    }

    #[test]
    fn asks_opencode_with_the_go_key() {
        let (url, server) = serve_once(
            "200 OK",
            r#"{"usage":{"rolling":{"status":"ok","percent":0,"resetsAt":"2026-08-14T07:51:13Z"}}}"#,
        );
        let card = read_opencode_at("sk-go-test-1", &url).expect("limits");
        let asked = server.join().unwrap();
        assert!(asked.starts_with("GET /"), "{asked}");
        assert!(asked.to_lowercase().contains("authorization: bearer sk-go-test-1"), "{asked}");
        assert!(asked.contains("Island/"), "{asked}");
        assert_eq!(card.windows.len(), 1);
    }

    #[test]
    fn opencode_failures_are_told_apart() {
        let (url, server) = serve_once("401 Unauthorized", "{}");
        assert_eq!(read_opencode_at("sk-bad", &url).unwrap_err(), OpencodeError::SignIn);
        server.join().unwrap();
        let (url, server) = serve_once("500 Internal Server Error", "{}");
        assert_eq!(read_opencode_at("sk-x", &url).unwrap_err(), OpencodeError::Busy);
        server.join().unwrap();
        let (url, server) = serve_once("200 OK", r#"{"unrelated": true}"#);
        assert_eq!(read_opencode_at("sk-x", &url).unwrap_err(), OpencodeError::Busy);
        server.join().unwrap();
        let closed = {
            let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            format!("http://{}/zen/go/v1/usage", listener.local_addr().unwrap())
        };
        assert_eq!(read_opencode_at("sk-x", &closed).unwrap_err(), OpencodeError::Offline);
    }

    #[test]
    fn opencodes_key_never_shows_in_what_the_page_gets() {
        let page = serde_json::to_string(&opencode_shell()).unwrap();
        assert!(!page.contains("sk-"), "{page}");
        assert!(OpencodeError::SignIn.note().contains("sign in again"));
    }

    #[test]
    fn deepseeks_key_never_shows_in_what_the_page_gets() {
        let card = deepseek_shell(DeepseekError::NoKey);
        let sent = serde_json::to_string(&card).unwrap();
        assert!(sent.contains("API key") && !sent.contains("sk-"));
        assert!(DeepseekError::BadKey.note().contains("key"));
    }

    #[test]
    fn reads_chatgpts_plan_and_limits_as_status_does() {
        // A free account, as the endpoint answered on 2026-10-26: one 30-day window.
        let free = json!({"plan_type": "free", "rate_limit": {"allowed": true, "limit_reached": false,
            "primary_window": {"used_percent": 82, "limit_window_seconds": 2_592_000,
                "reset_after_seconds": 2_464_312, "reset_at": 1_795_444_424},
            "secondary_window": null}});
        let codex = codex_live(&free, 1_000);
        assert_eq!((codex.id.as_str(), codex.plan.as_str()), ("codex", "Free"));
        assert_eq!(codex.updated_ms, 1_000);
        assert_eq!(
            codex.windows,
            [Window {
                label: "30 days".into(),
                percent: 82.0,
                resets_at_ms: 1_795_444_424_000
            }]
        );
        // A paid one: 5 hours and a week.
        let pro = json!({"plan_type": "prolite", "rate_limit": {
            "primary_window": {"used_percent": 5, "limit_window_seconds": 18_000, "reset_at": 10},
            "secondary_window": {"used_percent": 23, "limit_window_seconds": 604_800, "reset_at": 20}}});
        let codex = codex_live(&pro, 0);
        // As Codex names it.
        assert_eq!(codex.plan, "Pro");
        let labels: Vec<&str> = codex.windows.iter().map(|w| w.label.as_str()).collect();
        assert_eq!(labels, ["5 hours", "Week"]);
    }

    #[test]
    fn reads_groks_weekly_allowance() {
        // As Grok's billing endpoint answered: one weekly pool, on-demand unused, products are slices of it.
        let response = json!({"config": {
            "creditUsagePercent": 51.0,
            "currentPeriod": {"type": "USAGE_PERIOD_TYPE_WEEKLY",
                "end": "2026-10-27T09:17:29.281618+00:00"},
            "onDemandCap": {"val": 10},
            "onDemandUsed": {"val": 0},
            "productUsage": [{"product": "GrokBuild", "usagePercent": 14.0}]
        }});
        let grok = grok_live(&response, 1_000);
        assert_eq!((grok.id.as_str(), grok.name.as_str()), ("grok", "Grok"));
        assert_eq!(grok.updated_ms, 1_000);
        assert_eq!(grok.windows.len(), 1);
        assert_eq!(grok.windows[0].label, "Week");
        assert_eq!(grok.windows[0].percent, 51.0);
        assert!(grok.windows[0].resets_at_ms > 0);
        // On-demand shows once it is actually used.
        let over = json!({"config": {"creditUsagePercent": 100.0,
            "currentPeriod": {"type": "USAGE_PERIOD_TYPE_MONTHLY", "end": "2026-11-01T00:00:00Z"},
            "onDemandCap": {"val": 500}, "onDemandUsed": {"val": 125}}});
        let grok = grok_live(&over, 0);
        let labels: Vec<&str> = grok.windows.iter().map(|w| w.label.as_str()).collect();
        assert_eq!(labels, ["Month", "On demand"]);
        assert_eq!(grok.windows[1].percent, 25.0);
    }

    #[test]
    fn sleeps_until_something_is_due() {
        let minutes = |m: u64| Duration::from_secs(m * 60);
        // Codex signed in: its logs each minute.
        assert_eq!(next_wait(true, Some(minutes(10)), None), LOCAL_EVERY);
        // Only Claude: until it is due, not each minute.
        assert_eq!(next_wait(false, Some(minutes(10)), None), minutes(10));
        assert_eq!(next_wait(false, Some(minutes(60)), None), minutes(30));
        // A window that resets sooner wakes it, to start that window over.
        assert_eq!(
            next_wait(false, Some(minutes(10)), Some(minutes(3))),
            minutes(3)
        );
        // Claude not asked (locked, or signed out): only for a sign-in.
        assert_eq!(next_wait(false, None, None), NOTHING_SIGNED_IN_EVERY);
        // Overdue never spins.
        assert_eq!(next_wait(true, Some(Duration::ZERO), None), MIN_WAIT);
    }

    #[test]
    fn finds_the_next_reset() {
        let provider = |resets: &[i64]| Provider {
            windows: resets
                .iter()
                .map(|&resets_at_ms| Window {
                    resets_at_ms,
                    ..Window::default()
                })
                .collect(),
            ..Provider::default()
        };
        let providers = [provider(&[0, 5_000]), provider(&[900, 3_000])];
        assert_eq!(
            next_reset(&providers, 1_000),
            Some(Duration::from_millis(2_000))
        );
        assert_eq!(next_reset(&providers, 6_000), None);
    }

    #[test]
    fn offline_is_tried_again_soon_and_a_failing_server_ever_later() {
        let offline = Some(Err(&ClaudeError::Offline));
        let waits: Vec<u64> = (1..=6).map(|n| wait_after(offline, n).as_secs()).collect();
        assert_eq!(waits, [30, 60, 120, 300, 600, 600]);
        let busy = Some(Err(&ClaudeError::Busy));
        assert_eq!(wait_after(busy, 1), CLAUDE_EVERY * 2);
        assert_eq!(wait_after(busy, 9), CLAUDE_BACKOFF);
        assert_eq!(wait_after(Some(Ok(())), 0), CLAUDE_EVERY);
        assert_eq!(
            wait_after(Some(Err(&ClaudeError::NeedsRefresh)), 3),
            CLAUDE_AT_MOST
        );
    }

    #[test]
    fn a_sign_in_chatgpt_refused_is_not_offered_again_until_codex_renews_it() {
        let written = std::time::UNIX_EPOCH + Duration::from_secs(1_000);
        assert!(!still_refused(None, Some(written)));
        assert!(still_refused(Some(written), Some(written)));
        assert!(!still_refused(Some(written), Some(written + Duration::from_secs(60))));
        // The file gone: there is nothing left to be refused (and nothing to ask with).
        assert!(!still_refused(Some(written), None));
    }

    #[test]
    fn the_sign_in_codex_renewed_last_is_used() {
        let root = std::env::temp_dir().join(format!("island-codex-homes-{}", std::process::id()));
        let homes = [root.join("own"), root.join("orca"), root.join("signed-out")];
        for (home, written) in homes.iter().zip([1_000, 2_000]) {
            std::fs::create_dir_all(home).unwrap();
            let file = std::fs::File::create(home.join("auth.json")).unwrap();
            file.set_modified(std::time::UNIX_EPOCH + Duration::from_secs(written)).unwrap();
        }
        let newest = |homes: &[PathBuf]| newest_sign_in(homes).map(|(file, _)| file);
        assert_eq!(newest(&homes), Some(homes[1].join("auth.json")));
        assert_eq!(newest(&homes[..1]), Some(homes[0].join("auth.json")));
        assert_eq!(newest(&homes[2..]), None);
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn opening_the_page_asks_claude_at_most_every_two_minutes() {
        assert_eq!(page_wait(None), Some(CLAUDE_AT_MOST));
        assert_eq!(page_wait(Some(ClaudeError::SignIn)), Some(CLAUDE_AT_MOST));
        assert_eq!(
            page_wait(Some(ClaudeError::Offline)),
            Some(OFFLINE_RETRIES[0])
        );
        assert_eq!(page_wait(Some(ClaudeError::Busy)), None);
    }

    #[test]
    fn reads_claudes_limits_whatever_the_plan_has() {
        let team = json!({"five_hour": {"utilization": 21.0}, "limits": [
            {"kind": "session", "group": "session", "percent": 21, "resets_at": "2026-10-21T16:10:00+00:00"},
            {"kind": "weekly_scoped", "group": "weekly", "percent": 0, "resets_at": "2026-10-24T21:00:00+00:00",
             "scope": {"model": {"display_name": "Fable"}}}]});
        let windows = claude_windows(&team);
        assert_eq!(windows.len(), 2);
        assert_eq!(
            (windows[0].label.as_str(), windows[0].percent),
            ("5 hours", 21.0)
        );
        assert_eq!(
            windows[0].resets_at_ms,
            rfc3339_ms("2026-10-21T16:10:00+00:00")
        );
        assert_eq!(windows[1].label, "Week · Fable");
        let older = json!({"five_hour": {"utilization": 4.0, "resets_at": null}, "seven_day": {"utilization": 31.5},
            "seven_day_opus": null});
        let windows = claude_windows(&older);
        assert_eq!(
            windows.iter().map(|w| w.label.as_str()).collect::<Vec<_>>(),
            ["5 hours", "Week"]
        );
    }

    #[test]
    fn reads_what_codex_saw() {
        let pro = json!({"primary": {"used_percent": 9.0, "window_minutes": 10080, "resets_at": 1793084579},
            "secondary": null, "plan_type": "prolite"});
        let windows = codex_windows(&pro);
        assert_eq!(windows.len(), 1);
        assert_eq!(
            (windows[0].label.as_str(), windows[0].percent),
            ("Week", 9.0)
        );
        assert_eq!(windows[0].resets_at_ms, 1_793_084_579_000);
        assert_eq!(crate::assistant::codex_plan("prolite"), "Pro");
        let plus = json!({"primary": {"used_percent": 50.0, "window_minutes": 300}, "secondary":
            {"used_percent": 20.0, "window_minutes": 10080}});
        let labels: Vec<_> = codex_windows(&plus).into_iter().map(|w| w.label).collect();
        assert_eq!(labels, ["5 hours", "Week"]);
        let line = json!({"timestamp": "2026-10-21T08:59:00Z", "payload": {"info": {}, "rate_limits": pro}});
        assert_eq!(
            find_key(&line, "rate_limits").unwrap()["plan_type"],
            "prolite"
        );
    }

    #[test]
    fn warns_once_per_mark_and_window() {
        let config = Config {
            enabled: true,
            ..Config::default()
        };
        let mut alerted = Alerted::new();
        let at = |percent: f64| {
            vec![Provider {
                id: "claude".into(),
                name: "Claude".into(),
                windows: vec![Window {
                    label: "5 hours".into(),
                    percent,
                    resets_at_ms: 2_000,
                }],
                ..Provider::default()
            }]
        };
        assert!(marks_passed(&at(50.0), &config, &mut alerted, 1_000).is_empty());
        assert_eq!(
            marks_passed(&at(82.0), &config, &mut alerted, 1_000).len(),
            1
        );
        assert!(marks_passed(&at(85.0), &config, &mut alerted, 1_000).is_empty());
        assert_eq!(
            marks_passed(&at(96.0), &config, &mut alerted, 1_000).len(),
            1
        );
        assert!(marks_passed(&at(99.0), &config, &mut alerted, 1_000).is_empty());
        // Once the window has reset, it may warn again.
        assert!(marks_passed(&[], &config, &mut alerted, 3_000).is_empty() && alerted.is_empty());
    }

    #[test]
    fn a_reset_read_a_moment_off_is_the_same_window() {
        let config = Config {
            enabled: true,
            ..Config::default()
        };
        let mut alerted = Alerted::new();
        let at = |percent: f64, resets_at_ms: i64| {
            vec![Provider {
                id: "claude".into(),
                name: "Claude".into(),
                windows: vec![Window {
                    label: "5 hours".into(),
                    percent,
                    resets_at_ms,
                }],
                ..Provider::default()
            }]
        };
        let reset = 1_793_084_579_000;
        assert_eq!(
            marks_passed(&at(82.0, reset + 123), &config, &mut alerted, 1_000).len(),
            1
        );
        assert!(marks_passed(&at(83.0, reset + 456), &config, &mut alerted, 2_000).is_empty());
        assert!(marks_passed(&at(84.0, reset - 80), &config, &mut alerted, 3_000).is_empty());
        assert_eq!(
            marks_passed(&at(96.0, reset + 7), &config, &mut alerted, 4_000).len(),
            1
        );
        // The next window, hours later, warns again.
        let next = reset + 5 * 3600 * 1000;
        assert_eq!(
            marks_passed(&at(82.0, next), &config, &mut alerted, 5_000).len(),
            1
        );
    }

    #[test]
    fn money_in_the_label_does_not_make_it_another_window() {
        let config = Config {
            enabled: true,
            ..Config::default()
        };
        let mut alerted = Alerted::new();
        let mut passed = |labels: &[&str]| {
            let window = |label: &&str| Window {
                label: (*label).into(),
                percent: 85.0,
                resets_at_ms: 2_000,
            };
            let provider = Provider {
                id: "deepseek".into(),
                windows: labels.iter().map(window).collect(),
                ..Provider::default()
            };
            marks_passed(&[provider], &config, &mut alerted, 1_000).len()
        };
        assert_eq!(passed(&["Today · $1.20", "Week · $1.20"]), 2);
        assert_eq!(passed(&["Today · $1.35", "Week · 1.35"]), 0);
        // A model's own limit is another window.
        assert_eq!(passed(&["Week · Opus", "Week · Sonnet 5"]), 2);
    }

    #[test]
    fn a_limit_with_no_known_reset_warns_once_until_it_is_low_again() {
        let config = Config {
            enabled: true,
            ..Config::default()
        };
        let mut alerted = Alerted::new();
        let at = |percent: f64| {
            vec![Provider {
                id: "codex".into(),
                name: "ChatGPT".into(),
                windows: vec![Window {
                    label: "Week".into(),
                    percent,
                    resets_at_ms: 0,
                }],
                ..Provider::default()
            }]
        };
        assert_eq!(
            marks_passed(&at(85.0), &config, &mut alerted, 1_000).len(),
            1
        );
        // A minute later, and later still: no repeat.
        assert!(marks_passed(&at(85.0), &config, &mut alerted, 61_000).is_empty());
        assert!(marks_passed(&at(86.0), &config, &mut alerted, 121_000).is_empty());
        // Low again (a reset nobody announced), then high: a new warning.
        assert!(marks_passed(&at(5.0), &config, &mut alerted, 181_000).is_empty());
        assert_eq!(
            marks_passed(&at(83.0), &config, &mut alerted, 241_000).len(),
            1
        );
    }

    #[test]
    fn reads_the_newest_limits_from_the_end_of_a_codex_log() {
        let file = std::env::temp_dir().join(format!("island-codex-{}.jsonl", std::process::id()));
        let line = |percent: f64| {
            json!({"timestamp": "2026-10-21T08:00:00Z", "payload": {"rate_limits": {"plan_type": "plus",
                "primary": {"used_percent": percent, "window_minutes": 300, "resets_at": 1793084579}}}})
            .to_string()
        };
        let filler = "x".repeat(300 * 1024);
        std::fs::write(
            &file,
            format!(
                "{}\n{filler}\n{}\n{{\"other\":1}}\n",
                line(10.0),
                line(42.0)
            ),
        )
        .unwrap();
        let codex = codex_limits(&file).unwrap();
        assert_eq!(
            (codex.plan.as_str(), codex.windows[0].percent),
            ("Plus", 42.0)
        );
        std::fs::remove_file(file).unwrap();
    }

    #[test]
    fn a_window_past_its_reset_starts_over() {
        let mut provider = Provider {
            windows: vec![Window {
                label: "Week".into(),
                percent: 70.0,
                resets_at_ms: 1_000,
            }],
            ..Provider::default()
        };
        settle(&mut provider, 2_000);
        assert_eq!(provider.windows[0].percent, 0.0);
    }

    #[test]
    #[ignore = "asks ChatGPT's server with this computer's sign-in"]
    fn reads_the_real_chatgpt_usage() {
        let sign_in = newest_sign_in(&codex_homes()).map(|(file, _)| file);
        println!("chatgpt: {:?}", sign_in.map(|file| read_codex_live(&file)));
    }

    #[test]
    #[ignore = "asks Grok's server with this computer's sign-in"]
    fn reads_the_real_grok_usage() {
        match grok_billing() {
            Ok(response) => println!(
                "grok billing: {response}\ngrok: {:?}",
                grok_live(&response, now_ms())
            ),
            Err(err) => println!("grok: {err:?}"),
        }
    }
}
