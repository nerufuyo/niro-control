// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! What a Niro Device shows of this computer: how busy and how warm it is and the room it has left, and what the user's own
//! program says (`~/.config/niro-control/corner`, as in the corners of the screen). The device only draws the words, so they can
//! change without new firmware.

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::LazyLock;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::Value;
use tokio::io::AsyncReadExt;
use tokio::process::Command;
use tokio::sync::watch;

use crate::assistant::system::{disk, memory, read};

/// From this many percent, or degrees, a row is orange.
const HIGH: f64 = 90.0;
const GB: f64 = 1024.0 * 1024.0 * 1024.0;

/// How often the user's program is asked and how long it may take, as in the corners.
const ASK_EVERY: Duration = Duration::from_secs(30);
const ASK_WAIT: Duration = Duration::from_secs(20);

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Computer {
    pub rows: Vec<Row>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub own: Option<Own>,
}

/// The user's own line. Without one the device has no page for it.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Own {
    title: String,
    text: String,
    detail: String,
    high: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Row {
    pub name: String,
    pub note: String,
    pub percent: u8,
    pub high: bool,
}

/// The processor's time so far, in ticks: working, and in all.
type Ticks = (u64, u64);

/// `before` holds the processor's time between two readings: its load is what it did since the last one.
pub async fn rows(before: &mut Option<Ticks>) -> Vec<Row> {
    let now = read("/proc/stat").and_then(|stat| ticks(&stat));
    let cpu = load(before.as_ref(), now.as_ref());
    *before = now;
    let mut rows = Vec::new();
    rows.extend(cpu.map(|percent| busy("CPU", percent, cpu_heat())));
    rows.extend(gpu().await.map(|(percent, heat)| busy("GPU", percent, heat)));
    rows.extend(read("/proc/meminfo").and_then(|info| memory(&info)).map(|room| space("RAM", room)));
    rows.extend(tokio::task::spawn_blocking(disk).await.ok().flatten().map(|room| space("Disk", room)));
    rows
}

fn busy(name: &str, percent: f64, heat: Option<f64>) -> Row {
    row(name, heat.map(|c| format!("{c:.0} °C")).unwrap_or_default(), percent, heat.is_some_and(|c| c >= HIGH))
}

/// Free and total bytes.
fn space(name: &str, (free, total): (f64, f64)) -> Row {
    row(name, format!("{:.0} GB free", free / GB), 100.0 * (1.0 - free / total.max(1.0)), false)
}

fn row(name: &str, note: String, percent: f64, hot: bool) -> Row {
    let percent = percent.clamp(0.0, 100.0).round();
    Row { name: name.into(), note, percent: percent as u8, high: hot || percent >= HIGH }
}

/// From /proc/stat's first line: user nice system idle iowait irq softirq steal (the guests after them are in user already).
fn ticks(stat: &str) -> Option<Ticks> {
    let times: Vec<u64> = stat.lines().next()?.strip_prefix("cpu ")?.split_whitespace().take(8).map_while(|t| t.parse().ok()).collect();
    let all = times.iter().sum::<u64>();
    Some((all - times.get(3)? - times.get(4)?, all))
}

/// Percent; `None` without an earlier reading, or no time since it.
fn load(before: Option<&Ticks>, now: Option<&Ticks>) -> Option<f64> {
    let ((busy_then, then), (busy_now, now)) = (before?, now?);
    let all = now.checked_sub(*then).filter(|all| *all > 0)?;
    Some(100.0 * busy_now.saturating_sub(*busy_then) as f64 / all as f64)
}

/// Degrees from a folder of hwmon.
fn heat(hwmon: PathBuf) -> Option<f64> {
    read(hwmon.join("temp1_input"))?.parse::<f64>().ok().map(|milli| milli / 1000.0).filter(|c| *c > 0.0)
}

fn cpu_heat() -> Option<f64> {
    let sensors = fs::read_dir("/sys/class/hwmon").ok()?.flatten().map(|entry| entry.path());
    sensors.filter(|dir| matches!(read(dir.join("name")).as_deref(), Some("k10temp" | "coretemp"))).find_map(heat)
}

/// The GPU that draws the screen.
/// shortcut: a laptop's second GPU is left out, as asking it every few seconds keeps it from sleeping; read it while awake if someone asks.
static GPU: LazyLock<Option<PathBuf>> = LazyLock::new(|| {
    let mut devices = fs::read_dir("/sys/bus/pci/devices").ok()?.flatten().map(|entry| entry.path());
    devices.find(|dir| read(dir.join("boot_vga")).as_deref() == Some("1"))
});

/// Percent and degrees: AMD from /sys, NVIDIA from its own tool; Intel says neither.
async fn gpu() -> Option<(f64, Option<f64>)> {
    let dir = GPU.as_ref()?;
    if let Some(percent) = read(dir.join("gpu_busy_percent")) {
        let sensors = fs::read_dir(dir.join("hwmon")).ok().into_iter().flatten().flatten();
        return Some((percent.parse().ok()?, sensors.map(|entry| entry.path()).find_map(heat)));
    }
    if !dir.join("driver").canonicalize().ok()?.ends_with("nvidia") {
        return None;
    }
    let mut tool = Command::new("nvidia-smi");
    tool.arg("-i").arg(dir.file_name()?).args(["--query-gpu=utilization.gpu,temperature.gpu", "--format=csv,noheader,nounits"]);
    // The device's connection waits for this: a driver that hangs must not hold it up.
    let out = tokio::time::timeout(Duration::from_secs(1), tool.kill_on_drop(true).output()).await.ok()?.ok()?;
    nvidia(&String::from_utf8_lossy(&out.stdout))
}

/// "11, 59"; words such as "[N/A]" stand for what a card does not tell.
fn nvidia(out: &str) -> Option<(f64, Option<f64>)> {
    let (percent, heat) = out.trim().split_once(',')?;
    Some((percent.trim().parse().ok()?, heat.trim().parse().ok()))
}

/// Asks the user's program for as long as someone listens.
pub async fn ask(tell: watch::Sender<Option<Own>>) {
    let program = dirs::config_dir().unwrap_or_default().join("niro-control/corner");
    while tell.send(said(&program).await).is_ok() {
        tokio::time::sleep(ASK_EVERY).await;
    }
}

async fn said(program: &Path) -> Option<Own> {
    let mut child = Command::new(program).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null()).kill_on_drop(true).spawn().ok()?;
    let mut out = Vec::new();
    let mut first = child.stdout.take()?.take(4096);
    tokio::time::timeout(ASK_WAIT, first.read_to_end(&mut out)).await.ok()?.ok()?;
    own(&String::from_utf8_lossy(&out))
}

/// Its first line: JSON, or plain text. The parts of the detail stand under each other.
fn own(out: &str) -> Option<Own> {
    let line = out.trim().lines().next()?;
    let said = serde_json::from_str::<Value>(line).ok().filter(Value::is_object).unwrap_or_else(|| serde_json::json!({ "text": line }));
    // The most bytes: the buffers of `computer_t` in the firmware's `screen.h`. No control characters: each is six bytes in JSON.
    let words = |key: &str, most: usize| {
        let text = said[key].as_str().unwrap_or_default().split_whitespace().collect::<Vec<_>>().join(" ").replace(char::is_control, "");
        text[..text.floor_char_boundary(most)].to_owned()
    };
    let title = Some(words("title", 24)).filter(|title| !title.is_empty()).unwrap_or_else(|| "Your own line".into());
    let high = matches!(said["tone"].as_str(), Some("warn" | "bad"));
    Some(Own { title, text: words("text", 80), detail: words("detail", 120).replace(" · ", "\n"), high }).filter(|own| !own.text.is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::device::proto::ToDevice;

    #[test]
    fn the_users_line_is_read_as_in_the_corners() {
        let of = |out: &str| own(out).map(|own| (own.title, own.text, own.detail, own.high));
        let want = |title: &str, text: &str, detail: &str, high| Some((title.to_owned(), text.to_owned(), detail.to_owned(), high));
        assert_eq!(of(r#"{"title":"Jobs","text":"Sent (+3)","detail":"158 sent · 80 waiting","tone":"bad"}"#), want("Jobs", "Sent (+3)", "158 sent\n80 waiting", true));
        assert_eq!(of("\n 12 left \nmore"), want("Your own line", "12 left", "", false));
        assert_eq!(of("42"), want("Your own line", "42", "", false));
        for nothing in ["", "\n", "{}", r#"{"text":7}"#] {
            assert_eq!(of(nothing), None);
        }
    }

    #[test]
    fn the_longest_words_fit_the_device() {
        let worst = "\"\\é\u{1}".repeat(60);
        let own = own(&serde_json::json!({"title": worst, "text": worst, "detail": worst}).to_string());
        let rows = vec![Row { name: "Memory".into(), note: "99999 GB free".into(), percent: 100, high: false }; 4];
        let json = serde_json::to_string(&ToDevice::Computer(Computer { rows, own })).unwrap();
        assert!(json.len() <= 1024 && json.starts_with(r#"{"t":"computer","rows":[{"name":"#), "{} {json}", json.len());
    }

    #[tokio::test]
    async fn a_program_that_is_missing_says_nothing() {
        assert_eq!(said(Path::new("/nonexistent/corner")).await, None);
        assert_eq!(said(Path::new("/usr/bin/true")).await, None);
    }

    #[test]
    fn load_is_what_was_done_since_the_last_reading() {
        let then = ticks("cpu  1000 0 500 8000 500 0 0 0 700 0\ncpu0 1 2 3").unwrap();
        let now = ticks("cpu  1500 0 600 8300 600 0 0 0 900 0\n").unwrap();
        assert_eq!(then, (1500, 10_000));
        assert_eq!(load(Some(&then), Some(&now)), Some(60.0));
        assert_eq!(load(None, Some(&now)), None);
        assert_eq!(load(Some(&now), Some(&now)), None);
        assert_eq!(load(Some(&now), Some(&then)), None);
        assert_eq!(ticks("cpu  1 2 3"), None);
        assert_eq!(ticks(""), None);
    }

    #[test]
    fn a_row_is_high_when_full_or_hot() {
        let of = |row: Row| (row.note, row.percent, row.high);
        assert_eq!(of(busy("CPU", 12.4, Some(70.6))), ("71 °C".into(), 12, false));
        assert_eq!(of(busy("CPU", 12.4, Some(91.0))), ("91 °C".into(), 12, true));
        assert_eq!(of(busy("GPU", 97.0, None)), (String::new(), 97, true));
        assert_eq!(of(space("Disk", (84.0 * GB, 236.0 * GB))), ("84 GB free".into(), 64, false));
        assert_eq!(of(space("RAM", (1.0 * GB, 16.0 * GB))), ("1 GB free".into(), 94, true));
        assert_eq!(space("Disk", (0.0, 0.0)).percent, 100);
    }

    #[test]
    fn reads_nvidia() {
        assert_eq!(nvidia("11, 59\n"), Some((11.0, Some(59.0))));
        assert_eq!(nvidia("11, [N/A]\n"), Some((11.0, None)));
        assert_eq!(nvidia("[N/A], 59\n"), None);
        assert_eq!(nvidia("NVIDIA-SMI has failed\n"), None);
    }

    /// `cargo test -p island-daemon -- --ignored --nocapture this_computer`: what the page says here, now.
    #[tokio::test]
    #[ignore = "reads this computer"]
    async fn this_computer() {
        let mut before = None;
        assert!(rows(&mut before).await.iter().all(|row| row.name != "CPU"));
        tokio::time::sleep(Duration::from_secs(1)).await;
        let rows = rows(&mut before).await;
        println!("{rows:#?}");
        assert_eq!(rows[0].name, "CPU");
    }
}
