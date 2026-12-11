// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Phones' screens in windows on this computer, one each, by scrcpy (a program of its own, not part of Niro)
//! over adb: a phone on a cable with USB debugging on, or one connected by Wireless debugging.

use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::time::Duration;

use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::{Child, Command};
use tokio::time::timeout;

/// scrcpy that still runs after this long has its window; before, its first error says why not.
const START: Duration = Duration::from_secs(4);
const ADB_TIMEOUT: Duration = Duration::from_secs(8);
/// The port adbd listens on after `adb tcpip`: fixed, unlike Wireless debugging's, so it works over a VPN.
const TCPIP_PORT: u16 = 5555;

/// A phone adb can reach.
#[derive(Debug, PartialEq)]
struct Attached {
    serial: String,
    /// As adb writes it: every character but letters and digits is a "_".
    model: String,
    /// Its own network addresses, as `ip` lists them.
    addresses: String,
}

/// adb or scrcpy: on the PATH, else in the Android SDK or where scripts/install-scrcpy.sh puts it.
fn tool(name: &str) -> Option<PathBuf> {
    let path = std::env::var_os("PATH").unwrap_or_default();
    std::env::split_paths(&path)
        .chain([
            dirs::home_dir().unwrap_or_default().join("Android/Sdk/platform-tools"),
            dirs::data_dir().unwrap_or_default().join("niro-control/scrcpy"),
        ])
        .map(|dir| dir.join(name))
        .find(|file| file.is_file())
}

async fn adb(program: &Path, args: &[&str]) -> Option<String> {
    let run = Command::new(program).args(args).stdin(Stdio::null()).kill_on_drop(true).output();
    let out = timeout(ADB_TIMEOUT, run).await.ok()?.ok()?;
    out.status.success().then(|| String::from_utf8_lossy(&out.stdout).into_owned())
}

/// Serial and model of each phone ready to use in `adb devices -l`.
fn parse_devices(list: &str) -> Vec<(String, String)> {
    list.lines()
        .filter_map(|line| {
            let mut words = line.split_whitespace();
            let serial = words.next()?;
            (words.next()? == "device").then(|| {
                let model = words.find_map(|w| w.strip_prefix("model:")).unwrap_or_default();
                (serial.to_owned(), model.to_owned())
            })
        })
        .collect()
}

async fn attached(program: &Path) -> Vec<Attached> {
    let mut all = Vec::new();
    for (serial, model) in parse_devices(&adb(program, &["devices", "-l"]).await.unwrap_or_default()) {
        let addresses = adb(program, &["-s", &serial, "shell", "ip -4 -o addr"]).await.unwrap_or_default();
        all.push(Attached { serial, model, addresses });
    }
    all
}

/// Which of them is the phone last linked at `address`; else the only one of its model.
fn pick<'a>(all: &'a [Attached], address: &str, model: &str) -> Option<&'a Attached> {
    let at = |a: &&Attached| !address.is_empty() && a.addresses.contains(&format!("inet {address}/"));
    let model: String = model.chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '_' }).collect();
    let mut same = all.iter().filter(|a| a.model == model);
    all.iter().find(at).or_else(|| same.next().filter(|_| same.next().is_none()))
}

/// `adb connect` to the phone at `address` (its link address, a VPN's too); its serial when it answers.
async fn connect(program: &Path, address: &str) -> Option<String> {
    let target = format!("{address}:{TCPIP_PORT}");
    let said = adb(program, &["connect", &target]).await?;
    said.contains("connected to").then_some(target)
}

/// Opens the window of the phone called `name`. An error is in words for the user.
pub async fn start(name: &str, model: &str, address: &str) -> Result<Child, String> {
    let scrcpy = tool("scrcpy").ok_or("Mirroring needs scrcpy: run niro-install-scrcpy in a terminal")?;
    let program = tool("adb").ok_or("Mirroring needs adb (android-tools)")?;
    let phones = attached(&program).await;
    let mut serial = pick(&phones, address, model).map(|p| p.serial.clone());
    // On a cable once: adbd listens on the network from then on (until the phone restarts), so no cable next time.
    if let Some(usb) = serial.clone().filter(|s| !s.contains(':')) && !address.is_empty()
        && adb(&program, &["-s", &usb, "tcpip", &TCPIP_PORT.to_string()]).await.is_some()
    {
        tokio::time::sleep(Duration::from_secs(1)).await;
        serial = connect(&program, address).await.or(serial);
    }
    if serial.is_none() && !address.is_empty() {
        serial = connect(&program, address).await;
    }
    let serial = serial.ok_or_else(|| {
        format!("Plug {name} in once with USB debugging on; after that it opens without a cable, on any network that reaches it")
    })?;
    let mut child = Command::new(scrcpy)
        .args(["--serial", &serial, "--window-title", name])
        // The same adb for both: one of another version would restart its server under every window open.
        .env("ADB", &program)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .kill_on_drop(true)
        .spawn()
        .map_err(|e| format!("scrcpy did not start: {e}"))?;
    let mut lines = BufReader::new(child.stderr.take().expect("piped")).lines();
    let mut why = String::new();
    let ended = timeout(START, async {
        while let Ok(Some(line)) = lines.next_line().await {
            // The first is the cause; what follows ("Demuxer error") comes of it.
            if why.is_empty() && let Some(error) = line.strip_prefix("ERROR: ") {
                why = error.to_owned();
            }
        }
    })
    .await
    .is_ok();
    if ended {
        let closed = child.wait().await.is_ok_and(|status| status.success());
        return if closed { Ok(child) } else { Err(format!("scrcpy: {}", if why.is_empty() { "it ended" } else { &why })) };
    }
    // Read to the end, so it never waits on a full pipe.
    tokio::spawn(async move { while let Ok(Some(_)) = lines.next_line().await {} });
    Ok(child)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_phones_that_are_ready() {
        let list = "List of devices attached\n\
            9b19           device usb:1-5 product:fire_id model:23053RN02A device:fire transport_id:1\n\
            PFWG           unauthorized usb:1-4 transport_id:2\n\
            192.168.0.9:5555 device product:p model:Pixel_7 device:d transport_id:3\n\n";
        assert_eq!(parse_devices(list), [("9b19".into(), "23053RN02A".into()), ("192.168.0.9:5555".into(), "Pixel_7".into())]);
    }

    #[test]
    fn the_right_phone_among_several() {
        let phone = |serial: &str, model: &str, ip: &str| Attached {
            serial: serial.into(),
            model: model.into(),
            addresses: format!("1: lo    inet 127.0.0.1/8 scope host lo\n30: wlan0    inet {ip}/24 brd 192.168.0.255"),
        };
        let all = [phone("a", "Pixel_7", "192.168.1.15"), phone("b", "Pixel_7", "192.168.1.152"), phone("c", "Redmi", "10.0.0.1")];
        let serial = |address, model| pick(&all, address, model).map(|a| a.serial.as_str());
        assert_eq!(serial("192.168.1.152", "Pixel 7"), Some("b"), "two of a model: by address, whole");
        assert_eq!(serial("192.168.0.99", "Redmi"), Some("c"), "its address changed: the only one of its model");
        assert_eq!(serial("192.168.0.99", "Pixel 7"), None, "either could be it");
        assert_eq!(serial("", "Nokia"), None);
    }
}
