// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Files between the Shelf and the owner's phones, without a code to scan. `niro-phone` (its files.rs) moves the bytes;
//! here it is decided what may come and go: the owner's phones only, as much as the Shelf and the disk have room for.
//! What a phone says of a file (its name, its size) is not trusted: it lands as an upload by QR code does (share/), as a
//! hidden part until it is whole, then under a safe name, never over another file.

use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use island_core::shelf::CAPACITY;
use log::{info, warn};
use serde_json::{Value, json};
use zbus::object_server::InterfaceRef;

use crate::phone::{self, tell};
use crate::share::{Limits, free_space, hex, publish, random, sanitize};
use crate::shelf::{ShelfService, owned_dir};
use crate::uri;

/// A file must say what it is within this (one on a network mount that went away hangs).
const FILE_WITHIN: Duration = Duration::from_secs(2);

static SHELF: OnceLock<InterfaceRef<ShelfService>> = OnceLock::new();
static COMING: Mutex<Vec<Coming>> = Mutex::new(Vec::new());
static GOING: Mutex<Vec<Going>> = Mutex::new(Vec::new());

/// A file a phone is sending.
struct Coming {
    phone: String,
    /// The phone's name for it, only ever said back.
    id: String,
    name: String,
    part: PathBuf,
    most: u64,
}

/// A file on its way to a phone.
struct Going {
    phone: String,
    id: String,
    name: String,
}

/// Where the files land; until it is set none do.
pub fn start(shelf: InterfaceRef<ShelfService>) {
    let _ = SHELF.set(shelf);
}

/// How many bytes a file offered may have at most, or why it may not come: `size` as the phone says, if it does;
/// `shelved` and `coming` files hold a place already, those coming `held` bytes more; `free` on the disk.
fn admit(size: Option<u64>, shelved: usize, coming: usize, held: u64, free: Option<u64>) -> Result<u64, &'static str> {
    let Limits { max_file, keep_free, .. } = Limits::default();
    if size.is_some_and(|size| size > max_file) {
        return Err("too-big");
    }
    if shelved + coming >= CAPACITY {
        return Err("shelf-full");
    }
    let room = free.map_or(max_file, |free| free.saturating_sub(keep_free.saturating_add(held))).min(max_file);
    if room == 0 || size.is_some_and(|size| size > room) {
        return Err("disk");
    }
    Ok(size.unwrap_or(room))
}

/// A phone offers a file (`file-ready`): taken, or refused with why.
pub async fn offered(phone: &str, msg: &Value) {
    let Some(id) = msg["id"].as_str().filter(|id| !id.is_empty() && id.len() <= 64) else { return };
    let size = msg["size"].as_u64();
    let taken = async {
        if !phone::is_owner(phone) {
            return Err("guest");
        }
        let shelf = SHELF.get().ok_or("failed")?;
        let dir = owned_dir();
        crate::store::create_private_dir(&dir).map_err(|_| "disk")?;
        let shelved = shelf.get().await.answering().len();
        let mut coming = COMING.lock().unwrap();
        if coming.iter().any(|c| c.phone == phone && c.id == id) {
            return Err("failed");
        }
        let most = admit(size, shelved, coming.len(), coming.iter().map(|c| c.most).sum(), free_space(&dir))?;
        // Named as an upload's: what a crash leaves is deleted at the next start (shelf.rs).
        let part = dir.join(format!(".phone-{}.part", hex(&random::<8>())));
        coming.push(Coming {
            phone: phone.into(),
            id: id.into(),
            name: sanitize(msg["name"].as_str().unwrap_or_default()),
            part: part.clone(),
            most,
        });
        Ok((part, most))
    };
    let answer = match taken.await {
        Ok((part, most)) => json!({"t": "niro-file-take", "id": id, "part": part, "size": size, "most": most}),
        Err(why) => json!({"t": "file-refused", "id": id, "why": why}),
    };
    tell(phone, answer);
}

/// A file came whole, or didn't (`niro-file-got`): onto the Shelf with it, and the phone hears which.
pub async fn got(phone: &str, msg: &Value) {
    let coming = {
        let mut all = COMING.lock().unwrap();
        let Some(at) = all.iter().position(|c| c.phone == phone && Some(c.id.as_str()) == msg["id"].as_str()) else { return };
        all.swap_remove(at)
    };
    let landed = match msg["error"].as_str() {
        Some(why) => Err(why.to_owned()),
        None => land(phone, &coming.part, coming.name).await.map_err(str::to_owned),
    };
    match landed {
        Ok(name) => {
            tell(phone, json!({"t": "file-pulled", "id": coming.id}));
            phone::received(&name).await;
        }
        Err(why) => {
            info!("phone: a file didn't come: {why}");
            let _ = tokio::fs::remove_file(&coming.part).await;
            tell(phone, json!({"t": "file-refused", "id": coming.id, "why": why}));
        }
    }
}

/// Names a whole file and puts it on the Shelf.
async fn land(phone: &str, part: &Path, name: String) -> Result<String, &'static str> {
    // Made a guest's meanwhile.
    if !phone::is_owner(phone) {
        return Err("guest");
    }
    let shelf = SHELF.get().ok_or("failed")?;
    let from = part.to_owned();
    let path = tokio::task::spawn_blocking(move || publish(&from, &owned_dir(), &name)).await.ok().and_then(Result::ok).ok_or("disk")?;
    if !shelf.get_mut().await.add_received(&path, shelf.signal_emitter()).await {
        let _ = tokio::fs::remove_file(&path).await;
        return Err("shelf-full");
    }
    Ok(path.file_name().unwrap_or_default().to_string_lossy().into_owned())
}

/// Starts sending the file at `uri`, which must be on the Shelf, to a phone; else says why not, in words for the user.
pub async fn send(phone: &str, name: &str, uri: &str) -> Result<(), String> {
    let on_shelf = match SHELF.get() {
        Some(shelf) => shelf.get().await.answering().into_iter().find(|item| item.uri == uri),
        None => None,
    };
    let (item, path) = on_shelf.and_then(|item| Some((item, uri::to_path(uri)?))).ok_or("It is no longer on the Shelf")?;
    let asked = path.clone();
    let meta = tokio::time::timeout(FILE_WITHIN, tokio::fs::metadata(asked)).await.ok().and_then(Result::ok).ok_or("The file can’t be read")?;
    if !meta.is_file() {
        return Err("Only files can be sent, not folders".into());
    }
    if meta.len() > Limits::default().max_file {
        return Err("Files over 4 GB can’t be sent".into());
    }
    let id = hex(&random::<8>());
    // First in the list, then told: the answer may come at once.
    GOING.lock().unwrap().push(Going { phone: phone.into(), id: id.clone(), name: item.name.clone() });
    if !tell(phone, json!({"t": "niro-file-send", "id": id, "path": path, "name": item.name})) {
        GOING.lock().unwrap().retain(|g| g.id != id);
        return Err(format!("{name} isn’t connected"));
    }
    show(phone, None).await;
    Ok(())
}

/// How far a file on its way to a phone is (`niro-file-progress`).
pub async fn progress(phone: &str, msg: &Value) {
    let (done, size) = (msg["done"].as_u64().unwrap_or(0), msg["size"].as_u64().unwrap_or(0));
    let percent = done.saturating_mul(100).checked_div(size).unwrap_or(0).min(100);
    show(phone, msg["id"].as_str().map(|id| (id, percent))).await;
}

/// The phone saved a file, or didn't (`niro-file-sent`).
pub async fn sent(phone: &str, msg: &Value) {
    let going = {
        let mut all = GOING.lock().unwrap();
        let Some(at) = all.iter().position(|g| g.phone == phone && Some(g.id.as_str()) == msg["id"].as_str()) else { return };
        all.remove(at)
    };
    show(phone, None).await;
    let why = match msg["error"].as_str() {
        None => "",
        Some("not-saved") => "The phone couldn’t save it. Is its storage full?",
        Some("unreadable") => "The file can’t be read",
        Some("guest") => "Only your own phones get files",
        Some(_) => "It stopped part way",
    };
    phone::sent(phone, &going.name, why).await;
}

/// The file of `phone` under way, for `State`: the one `at` a percentage, else the next in line.
async fn show(phone: &str, at: Option<(&str, u64)>) {
    let sending = {
        let all = GOING.lock().unwrap();
        let found = match at {
            Some((id, _)) => all.iter().find(|g| g.phone == phone && g.id == id),
            None => all.iter().find(|g| g.phone == phone),
        };
        found.map_or(Value::Null, |g| json!({"name": g.name, "percent": at.map_or(0, |(_, percent)| percent)}))
    };
    phone::set_sending(phone, sending).await;
}

/// The link to a phone ended: what was on its way isn't any more.
pub async fn gone(phone: &str) {
    let coming: Vec<Coming> = COMING.lock().unwrap().extract_if(.., |c| c.phone == phone).collect();
    for c in coming {
        // niro-phone deletes it too, unless it was killed.
        if let Err(e) = tokio::fs::remove_file(&c.part).await
            && e.kind() != std::io::ErrorKind::NotFound
        {
            warn!("phone: could not delete an unfinished file: {e}");
        }
    }
    let going: Vec<Going> = GOING.lock().unwrap().extract_if(.., |g| g.phone == phone).collect();
    for g in going {
        phone::sent(phone, &g.name, "The phone went out of reach").await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_what_fits_may_come() {
        const GB: u64 = 1_000_000_000;
        assert_eq!(admit(Some(5), 0, 0, 0, Some(10 * GB)), Ok(5));
        assert_eq!(admit(Some(0), 5, 0, 0, None), Ok(0));
        assert_eq!(admit(Some(4 * GB + 1), 0, 0, 0, None), Err("too-big"));
        assert_eq!(admit(Some(u64::MAX), 0, 0, 0, None), Err("too-big"));
        // Files still coming hold their places, and their bytes.
        assert_eq!(admit(Some(5), 4, 2, 0, None), Err("shelf-full"));
        assert_eq!(admit(Some(2 * GB), 0, 1, 2 * GB, Some(5 * GB)), Ok(2 * GB));
        assert_eq!(admit(Some(2 * GB), 0, 1, 2 * GB + 1, Some(5 * GB)), Err("disk"));
        assert_eq!(admit(Some(1), 0, 0, u64::MAX, Some(5 * GB)), Err("disk"));
        // Of unknown size: as much as there is room for.
        assert_eq!(admit(None, 0, 0, 0, Some(3 * GB)), Ok(2 * GB));
        assert_eq!(admit(None, 0, 0, 0, Some(900 * GB)), Ok(4 * GB));
        assert_eq!(admit(None, 0, 0, 0, Some(GB)), Err("disk"));
    }
}
