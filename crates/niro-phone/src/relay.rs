// SPDX-License-Identifier: AGPL-3.0-or-later
// See NOTICE.

//! The way to a phone on another network: a relay (crates/niro-relay) on a server both can reach. While
//! no computer is linked, the phone app waits there in its room; this computer asks for that room when
//! it doesn't find the phone nearby. The TLS link still runs end to end with both keys pinned, so the
//! relay only sees when and how much passes. Its address and token are kept in `relay.json` and given
//! to each phone at every link.

use std::path::Path;
use std::time::Duration;

use anyhow::{Context, Result, bail};
use hmac::{Hmac, Mac};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

use crate::pair::hex;

#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
pub struct Relay {
    /// "host:port", 203.0.113.7:47822 say.
    pub address: String,
    pub token: String,
}

impl Relay {
    /// An address the phone app can dial too (a name or IPv4, and a port), and a token niro-relay takes.
    pub fn new(address: &str, token: &str) -> Option<Relay> {
        let (host, port) = address.rsplit_once(':')?;
        let host_ok = !host.is_empty() && host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-');
        let token_ok = (16..=64).contains(&token.len()) && token.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
        (host_ok && port.parse::<u16>().is_ok_and(|p| p > 0) && token_ok).then(|| Relay { address: address.into(), token: token.into() })
    }

    pub fn load(dir: &Path) -> Option<Relay> {
        let relay: Relay = serde_json::from_slice(&std::fs::read(dir.join("relay.json")).ok()?).ok()?;
        Relay::new(&relay.address, &relay.token)
    }

    pub fn save(&self, dir: &Path) -> Result<()> {
        crate::link::write_private(&dir.join("relay.json"), &serde_json::to_vec_pretty(self)?)
    }

    pub fn remove(dir: &Path) -> Result<()> {
        remove(&dir.join("relay.json"))
    }
}

/// This computer's screen through the relay: the port of its remote desktop (GNOME's RDP, 3389). While
/// `screen.json` is there, niro-screen.service (`niro-phone screen serve`) keeps it waiting at the relay,
/// and phones are told its room at each link.
#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
pub struct Screen {
    pub port: u16,
}

impl Screen {
    pub fn load(dir: &Path) -> Option<Screen> {
        serde_json::from_slice(&std::fs::read(dir.join("screen.json")).ok()?).ok()
    }

    pub fn save(&self, dir: &Path) -> Result<()> {
        crate::link::write_private(&dir.join("screen.json"), &serde_json::to_vec(self)?)
    }

    pub fn remove(dir: &Path) -> Result<()> {
        remove(&dir.join("screen.json"))
    }

    /// Its room, from this computer's key: not the phones' rooms, which come from theirs.
    pub fn room(fingerprint: &[u8; 32]) -> String {
        room(&format!("screen:{}", hex(fingerprint)))
    }
}

fn remove(file: &Path) -> Result<()> {
    match std::fs::remove_file(file) {
        Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.into()),
        _ => Ok(()),
    }
}

/// The phone's room: from its key, which both sides know (the phone app makes it the same way).
pub fn room(phone_key_hex: &str) -> String {
    hex(&Sha256::digest(format!("niro-relay-room:{phone_key_hex}").as_bytes()))[..32].to_owned()
}

/// What shows the relay that this side has the token, without sending it: its first line and the relay's random characters,
/// keyed with the token (niro-relay checks the same).
fn proof(token: &str, line: &str, nonce: &str) -> String {
    let mut mac = Hmac::<Sha256>::new_from_slice(token.as_bytes()).expect("any key length");
    mac.update(format!("{line} {nonce}").as_bytes());
    hex(&mac.finalize().into_bytes())
}

/// A connection the phone waits at the other end of, ready for TLS; an error when it isn't waiting.
pub async fn dial(relay: &Relay, room: &str) -> Result<TcpStream> {
    let wait = Duration::from_secs(5);
    let mut tcp = tokio::time::timeout(wait, TcpStream::connect(&relay.address)).await.context("the relay doesn't answer")??;
    tcp.set_nodelay(true)?;
    let line = format!("niro-relay 2 dial {room}");
    tcp.write_all(format!("{line}\n").as_bytes()).await?;
    let nonce = tokio::time::timeout(wait, read_line(&mut tcp)).await.context("the relay said nothing")??;
    if nonce.is_empty() {
        bail!("the relay closed the connection: it needs the niro-relay of this version");
    }
    tcp.write_all(format!("{}\n", proof(&relay.token, &line, &nonce)).as_bytes()).await?;
    match tokio::time::timeout(wait, read_line(&mut tcp)).await.context("the relay said nothing")??.as_str() {
        "ok" => Ok(tcp),
        "none" => bail!("the phone isn't waiting at the relay"),
        _ => bail!("the relay refused (its token?)"),
    }
}

/// One line, a byte at a time: the phone's TLS follows it. Empty when the relay closed instead.
async fn read_line(tcp: &mut TcpStream) -> Result<String> {
    let mut line = Vec::new();
    let mut byte = [0u8; 1];
    while line.len() < 64 && tcp.read(&mut byte).await? == 1 && byte[0] != b'\n' {
        line.push(byte[0]);
    }
    Ok(String::from_utf8_lossy(&line).into_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn addresses_and_tokens() {
        assert!(Relay::new("203.0.113.7:47822", "abcdefghij-_0123").is_some());
        assert!(Relay::new("relay.example.org:443", "abcdefghij-_0123").is_some());
        assert!(Relay::new("203.0.113.7", "abcdefghij-_0123").is_none(), "no port");
        assert!(Relay::new("a b:1", "abcdefghij-_0123").is_none());
        assert!(Relay::new("host:1", "short").is_none());
    }

    /// The phone app makes the same (DirectRelay.room): SHA-256 of "niro-relay-room:" and its key.
    #[test]
    fn a_room_is_the_phone_keys() {
        let key = "ab".repeat(32);
        assert_eq!(room(&key), room(&key));
        assert_eq!(room(&key).len(), 32);
        assert_ne!(room(&key), room(&"cd".repeat(32)));
        assert_eq!(room(&"00".repeat(32)), hex(&Sha256::digest(format!("niro-relay-room:{}", "00".repeat(32))))[..32]);
        // A computer's screen has a room of its own, never the one its key would make for a phone.
        assert_ne!(Screen::room(&[0xab; 32]), room(&key));
        assert_eq!(Screen::room(&[0xab; 32]).len(), 32);
    }

    /// niro-relay and the phone app make the same.
    #[test]
    fn a_proof_is_the_relays() {
        assert_eq!(
            proof("test-token-0123456789", "niro-relay 2 dial 0123456789abcdef0123456789abcdef", "00112233445566778899aabbccddeeff"),
            "20fc1746fa401cb83c25e280f77896c28eef6fb0b6d0469ab3b2c134d788f4a2"
        );
    }

    /// A stand-in relay: its question, then "ok" and bytes, "none", or closed.
    #[tokio::test]
    async fn dials_through_the_answer() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap().to_string();
        tokio::spawn(async move {
            for answer in [&b"ok\nTLS"[..], b"none\n", b""] {
                let (mut tcp, _) = listener.accept().await.unwrap();
                let line = read_line(&mut tcp).await.unwrap();
                assert!(!line.contains("abcdefghij-_0123"), "the token is not sent");
                tcp.write_all(b"00112233445566778899aabbccddeeff\n").await.unwrap();
                assert_eq!(read_line(&mut tcp).await.unwrap(), proof("abcdefghij-_0123", &line, "00112233445566778899aabbccddeeff"));
                tcp.write_all(answer).await.unwrap();
            }
        });
        let relay = Relay::new(&address, "abcdefghij-_0123").unwrap();
        let mut tcp = dial(&relay, &room("ab")).await.unwrap();
        let mut rest = [0u8; 3];
        tcp.read_exact(&mut rest).await.unwrap();
        assert_eq!(&rest, b"TLS", "nothing after the answer is taken");
        assert!(dial(&relay, &room("ab")).await.unwrap_err().to_string().contains("isn't waiting"));
        assert!(dial(&relay, &room("ab")).await.is_err());
    }
}
