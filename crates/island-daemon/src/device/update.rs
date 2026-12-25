// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! New firmware for a device, over the connection it already has. An image put beside the paired devices (whoever can
//! write there can read their keys too) is offered to the next device that says how it is, which is every 30 seconds.
//! The device keeps the firmware it runs until the new one is whole, and goes back to it if the new one cannot connect.
//! shortcut: one image for one device, the first that takes it uses it up; name the file after the device when there are more.

use std::path::Path;

use log::warn;

pub const FILE: &str = "device-firmware.bin";
/// The bytes in a frame: `LINK_PAYLOAD_MAX` in the firmware's `link.h`.
pub const PIECE: usize = 1024;

/// The image that waits. One that is not the Niro Device's is moved aside: it would run, and never connect again.
pub async fn waiting(path: &Path) -> Option<Vec<u8>> {
    let image = tokio::fs::read(path).await.ok()?;
    if is_firmware(&image) {
        return Some(image);
    }
    warn!("{} is not firmware for the Niro Device", path.display());
    set_aside(path).await;
    None
}

/// Keeps an image that was refused from being offered again.
pub async fn set_aside(path: &Path) {
    if let Err(err) = tokio::fs::rename(path, path.with_extension("failed")).await {
        warn!("could not move {} aside: {err}", path.display());
    }
}

/// An ESP-IDF app image (its first byte) whose description names this project.
fn is_firmware(image: &[u8]) -> bool {
    image.first() == Some(&0xE9) && image.get(0x50..).is_some_and(|rest| rest.starts_with(b"niro-device\0"))
}

#[cfg(test)]
pub fn sample(len: usize) -> Vec<u8> {
    let mut image: Vec<u8> = (0..len).map(|i| (i * 31 % 251) as u8).collect();
    image[0] = 0xE9;
    image[0x50..0x5c].copy_from_slice(b"niro-device\0");
    image
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn only_this_projects_firmware_is_offered() {
        let dir = std::env::temp_dir().join(format!("niro-firmware-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join(FILE);
        assert_eq!(waiting(&path).await, None);
        std::fs::write(&path, sample(5000)).unwrap();
        assert_eq!(waiting(&path).await, Some(sample(5000)));
        let mut other = sample(5000);
        other[0x50] = b'x';
        for wrong in [other, b"\xE9".to_vec(), Vec::new()] {
            std::fs::write(&path, wrong).unwrap();
            assert_eq!(waiting(&path).await, None);
            assert!(!path.exists() && path.with_extension("failed").exists());
        }
        let _ = std::fs::remove_dir_all(dir);
    }
}
