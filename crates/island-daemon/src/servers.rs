// SPDX-License-Identifier: GPL-3.0-or-later

//! The user's servers on the Niro Devices page and on the phones: each one's processor, memory, disk and
//! network, read over SSH every minute. They are listed in `~/.config/niro-control/servers.json`:
//! `[{"name": "web-1", "ssh": "root@203.0.113.7", "key": "~/.ssh/id_ed25519"}]` (`key` and `port` may be
//! left out). Nothing is installed on them: one shell line reads /proc and df, and the SSH connection is
//! kept open between reads, so a server logs one login, not one a minute.

use std::collections::HashMap;
use std::path::PathBuf;
use std::process::Stdio;
use std::time::{Duration, Instant};

use serde::Deserialize;
use serde_json::{Value, json};
use tokio::process::Command;

use crate::phone;

const EVERY: Duration = Duration::from_secs(60);
const WAIT: Duration = Duration::from_secs(25);

/// Plain POSIX sh with awk and sed, as on any Linux server: `key values` lines.
const READ: &str = "echo load $(cut -d' ' -f1 /proc/loadavg); echo cores $(nproc); \
awk '/^MemTotal:/{t=$2}/^MemAvailable:/{a=$2}END{print \"mem\",t,a}' /proc/meminfo; head -1 /proc/stat; \
echo up $(cut -d' ' -f1 /proc/uptime); df -B1 -P / | awk 'NR==2{print \"disk\",$3,$2}'; \
i=$(awk '$2==\"00000000\"{print $1;exit}' /proc/net/route); sed 's/:/ /' /proc/net/dev | awk -v i=\"$i\" '$1==i{print \"net\",$2,$10}'";

#[derive(Deserialize)]
struct Server {
    name: String,
    /// user@host, as for ssh.
    ssh: String,
    #[serde(default)]
    key: Option<String>,
    #[serde(default)]
    port: Option<u16>,
}

/// The counters a rate needs: processor time (busy, all), bytes in and out, and when.
#[derive(Clone, Copy)]
struct Sample {
    busy: u64,
    all: u64,
    rx: u64,
    tx: u64,
    at: Instant,
}

pub async fn run() {
    let mut before: HashMap<String, Sample> = HashMap::new();
    loop {
        let mut list = Vec::new();
        for server in load() {
            let read = tokio::time::timeout(WAIT, ssh(&server)).await.unwrap_or_else(|_| Err("no answer".into()));
            list.push(match read {
                Ok(out) => {
                    let (shown, sample) = reading(&server.name, &out, before.get(&server.name), Instant::now());
                    if let Some(sample) = sample {
                        before.insert(server.name.clone(), sample);
                    }
                    shown
                }
                Err(e) => json!({"name": server.name, "ok": false, "warn": true, "line": format!("Unreachable: {e}")}),
            });
        }
        phone::set_servers(list).await;
        tokio::time::sleep(EVERY).await;
    }
}

fn load() -> Vec<Server> {
    let file = dirs::config_dir().unwrap_or_default().join("niro-control/servers.json");
    std::fs::read(file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

async fn ssh(server: &Server) -> Result<String, String> {
    let runtime = std::env::var("XDG_RUNTIME_DIR").unwrap_or_else(|_| "/tmp".into());
    let mut command = Command::new("ssh");
    command.args(["-o", "BatchMode=yes", "-o", "ConnectTimeout=10", "-o", "ServerAliveInterval=30", "-o", "ControlMaster=auto"]);
    command.args(["-o", &format!("ControlPath={runtime}/niro-ssh-%C"), "-o", "ControlPersist=180"]);
    if let Some(key) = &server.key {
        command.arg("-i").arg(home(key));
    }
    if let Some(port) = server.port {
        command.arg("-p").arg(port.to_string());
    }
    // "--" first: a name from the file can't pass for an option.
    let out = command.args(["--", &server.ssh, READ]).stdin(Stdio::null()).kill_on_drop(true).output().await.map_err(|e| e.to_string())?;
    if !out.status.success() {
        let why = String::from_utf8_lossy(&out.stderr);
        return Err(why.lines().last().unwrap_or("ssh failed").trim().chars().take(120).collect());
    }
    Ok(String::from_utf8_lossy(&out.stdout).into_owned())
}

fn home(path: &str) -> PathBuf {
    match path.strip_prefix("~/") {
        Some(rest) => dirs::home_dir().unwrap_or_default().join(rest),
        None => path.into(),
    }
}

/// What the page and the phones show of one reading, and the counters for the next.
fn reading(name: &str, out: &str, before: Option<&Sample>, at: Instant) -> (Value, Option<Sample>) {
    let lines: HashMap<&str, Vec<u64>> = out
        .lines()
        .filter_map(|l| {
            let mut words = l.split_whitespace();
            let key = words.next()?;
            Some((key, words.map(|w| w.split('.').next().unwrap_or("0").parse().unwrap_or(0)).collect()))
        })
        .collect();
    let load: f64 = out.lines().find_map(|l| l.strip_prefix("load ")).and_then(|v| v.trim().parse().ok()).unwrap_or(0.0);
    let get = |key: &str, i: usize| lines.get(key).and_then(|v| v.get(i)).copied();
    let cpu = lines.get("cpu").map(|v| (v.iter().sum::<u64>(), v.get(3).copied().unwrap_or(0) + v.get(4).copied().unwrap_or(0)));
    let sample = cpu.map(|(all, idle)| Sample { busy: all - idle.min(all), all, rx: get("net", 0).unwrap_or(0), tx: get("net", 1).unwrap_or(0), at });

    let mut words = Vec::new();
    let mut warn = false;
    // A rate needs a reading before it: the first shows the load instead.
    match (sample, before) {
        (Some(now), Some(then)) if now.all > then.all => {
            let pct = (now.busy.saturating_sub(then.busy)) * 100 / (now.all - then.all);
            warn |= pct >= 90;
            words.push(format!("CPU {pct}%"));
        }
        _ => words.push(format!("Load {load:.2}")),
    }
    if let (Some(total), Some(free)) = (get("mem", 0), get("mem", 1)) {
        let used = total.saturating_sub(free);
        warn |= total > 0 && used * 10 >= total * 9;
        words.push(format!("RAM {} of {} GB", gb(used * 1024), gb(total * 1024)));
    }
    if let (Some(used), Some(total)) = (get("disk", 0), get("disk", 1)) {
        warn |= total > 0 && used * 10 >= total * 9;
        words.push(format!("Disk {} of {} GB", gb(used), gb(total)));
    }
    if let (Some(now), Some(then)) = (sample, before) {
        let secs = now.at.duration_since(then.at).as_secs_f64().max(1.0);
        let rate = |a: u64, b: u64| per_second((a.saturating_sub(b)) as f64 / secs);
        words.push(format!("↓ {} ↑ {}", rate(now.rx, then.rx), rate(now.tx, then.tx)));
    }
    if let Some(up) = get("up", 0) {
        words.push(if up >= 2 * 86_400 { format!("up {} days", up / 86_400) } else { format!("up {} h", up / 3600) });
    }
    (json!({"name": name, "ok": true, "warn": warn, "line": words.join(" · ")}), sample)
}

/// Bytes as gibibytes, "1.9" under ten, "193" from there (as `free -g` and `df -h` count).
fn gb(bytes: u64) -> String {
    let gb = bytes as f64 / (1u64 << 30) as f64;
    if gb < 9.95 { format!("{gb:.1}") } else { format!("{gb:.0}") }
}

fn per_second(bytes: f64) -> String {
    match bytes {
        b if b >= 1024.0 * 1024.0 => format!("{:.1} MB/s", b / 1024.0 / 1024.0),
        b if b >= 1024.0 => format!("{:.0} KB/s", b / 1024.0),
        b => format!("{b:.0} B/s"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIRST: &str = "load 0.15\ncores 2\nmem 3880000 1900000\ncpu  1000 0 500 8000 500 0 0 0 0 0\nup 600000.12\n\
disk 69793218560 207232172032\nnet 1000000 500000\n";
    const NEXT: &str = "load 0.30\ncores 2\nmem 3880000 1900000\ncpu  1500 0 600 8300 600 0 0 0 0 0\nup 600060.12\n\
disk 69793218560 207232172032\nnet 4072000 1114400\n";

    #[test]
    fn a_first_reading_shows_the_load_then_rates() {
        let at = Instant::now();
        let (first, sample) = reading("web-1", FIRST, None, at);
        assert_eq!(first["line"], "Load 0.15 · RAM 1.9 of 3.7 GB · Disk 65 of 193 GB · up 6 days");
        assert_eq!(first["warn"], false);
        let (next, _) = reading("web-1", NEXT, sample.as_ref(), at + Duration::from_secs(60));
        // 600 busy of 1000 more ticks; 3 MB in and 600 KB out in a minute.
        assert_eq!(next["line"], "CPU 60% · RAM 1.9 of 3.7 GB · Disk 65 of 193 GB · ↓ 50 KB/s ↑ 10 KB/s · up 6 days");
    }

    #[test]
    fn a_full_disk_or_memory_warns() {
        let full = FIRST.replace("disk 69793218560", "disk 200000000000");
        assert_eq!(reading("x", &full, None, Instant::now()).0["warn"], true);
        let tight = FIRST.replace("mem 3880000 1900000", "mem 3880000 100000");
        assert_eq!(reading("x", &tight, None, Instant::now()).0["warn"], true);
    }

    #[test]
    fn a_home_path_is_expanded() {
        assert_eq!(home("~/.ssh/k"), dirs::home_dir().unwrap().join(".ssh/k"));
        assert_eq!(home("/etc/k"), PathBuf::from("/etc/k"));
    }
}
