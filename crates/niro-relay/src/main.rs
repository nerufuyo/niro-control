//! niro-relay: for a phone and a computer that can't reach each other (the phone on mobile data, the
//! computer at home). Both dial this relay on a server; it joins the phone waiting in its room with the
//! computer that asks for that room, and passes bytes both ways. What passes is their own TLS 1.3 with
//! both keys pinned: the relay can neither read nor change it, only see when and how much.
//!
//! Each connection starts with one line:
//!   `niro-relay 2 listen <room>`: the phone, waiting. It hears "p" now and then (so the mobile network
//!   keeps the connection), then "go" when a computer came, and the computer's bytes follow.
//!   `niro-relay 2 dial <room>`: the computer. It hears "ok" and the phone's bytes follow, or "none".
//! Before any of that the relay answers with 32 random hex characters, and the caller shows that it has the
//! token without sending it: the HMAC-SHA256 of its line, a space and those characters, keyed with the token.
//! A room is 32 hex characters (niro-phone's `relay::room`), the token the one this relay was given.
//!
//! Usage: `NIRO_RELAY_TOKEN=<16 to 64 of A-Z a-z 0-9 - _> niro-relay [ADDRESS:PORT]` (0.0.0.0:47822).
//!
//! The same program passes any TCP port through a relay, on Linux, Windows or macOS: a remote desktop
//! (RDP, VNC) from one computer to another, say. With NIRO_RELAY=HOST:PORT and NIRO_RELAY_TOKEN set:
//!   `niro-relay share <room> <target>` waits in the room and joins whoever opens it with a new
//!   connection to `target` (127.0.0.1:3389, this computer's remote desktop);
//!   `niro-relay open <room> <local>` takes connections on `local` (127.0.0.1:13389) and joins each with
//!   the one sharing the room: point the remote desktop client at `local`.
//! What passes is then only as private as that protocol (RDP has its own TLS and password; plain VNC
//! has neither): the token only keeps strangers out of the relay.

use std::collections::HashMap;
use std::io;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use hmac::{Hmac, Mac};
use sha2::Sha256;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{OwnedSemaphorePermit, Semaphore, mpsc};
use tokio::time::Instant;

/// Under the five minutes after which many mobile networks forget an idle connection.
const PING: Duration = Duration::from_secs(240);
/// A joined pair silent this long is gone: niro-phone asks the phone after 4 minutes of quiet.
const IDLE: Duration = Duration::from_secs(900);
const FIRST_LINE_WAIT: Duration = Duration::from_secs(10);
/// Connections at a time, waiting or joined; more are closed at once.
const MOST: usize = 512;

type Computer = (TcpStream, OwnedSemaphorePermit);
/// Room → the phone waiting there (an id, so the one leaving removes only its own entry).
type Rooms = Arc<Mutex<HashMap<String, (u64, mpsc::Sender<Computer>)>>>;

const USAGE: &str = "usage: niro-relay [ADDRESS:PORT] | share ROOM TARGET | open ROOM LOCAL (with NIRO_RELAY_TOKEN; share and open with NIRO_RELAY too)";

#[tokio::main(flavor = "current_thread")]
async fn main() -> io::Result<()> {
    let token = std::env::var("NIRO_RELAY_TOKEN").ok().filter(|t| valid_token(t));
    let token: Arc<str> = token.ok_or_else(|| io::Error::other("NIRO_RELAY_TOKEN: 16 to 64 letters, digits, - or _"))?.into();
    let relay = || std::env::var("NIRO_RELAY").map_err(|_| io::Error::other("NIRO_RELAY: the relay's HOST:PORT"));
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["share", room, target] if valid_room(room) => share(relay()?, room.into(), target.into(), token).await,
        ["open", room, local] if valid_room(room) => {
            let listener = TcpListener::bind(local).await?;
            eprintln!("niro-relay: {local} opens room {room}");
            open(listener, relay()?, room.into(), token).await
        }
        [] => serve_on("0.0.0.0:47822", token).await,
        [address] if address.contains(':') => serve_on(address, token).await,
        _ => Err(io::Error::other(USAGE)),
    }
}

async fn serve_on(address: &str, token: Arc<str>) -> io::Result<()> {
    let listener = TcpListener::bind(address).await?;
    eprintln!("niro-relay: on {address}");
    serve(listener, token, PING).await;
    Ok(())
}

pub fn valid_token(t: &str) -> bool {
    (16..=64).contains(&t.len()) && t.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

fn valid_room(room: &str) -> bool {
    room.len() == 32 && room.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

async fn serve(listener: TcpListener, token: Arc<str>, ping: Duration) {
    let rooms: Rooms = Arc::default();
    let slots = Arc::new(Semaphore::new(MOST));
    let ids = Arc::new(AtomicU64::new(0));
    loop {
        let tcp = match listener.accept().await {
            Ok((tcp, _)) => tcp,
            Err(e) => {
                // Out of file descriptors, say: wait, don't stop.
                eprintln!("niro-relay: {e}");
                tokio::time::sleep(Duration::from_millis(200)).await;
                continue;
            }
        };
        let Ok(slot) = slots.clone().try_acquire_owned() else { continue };
        let (rooms, token, id) = (rooms.clone(), token.clone(), ids.fetch_add(1, Ordering::Relaxed));
        tokio::spawn(async move {
            let _ = handle(tcp, slot, &rooms, &token, ping, id).await;
        });
    }
}

enum Role {
    Listen,
    Dial,
}

async fn handle(mut tcp: TcpStream, slot: OwnedSemaphorePermit, rooms: &Rooms, token: &str, ping: Duration, id: u64) -> io::Result<()> {
    tcp.set_nodelay(true)?;
    // Anything else, a wrong token included, is closed without a word.
    let Some((role, room)) = tokio::time::timeout(FIRST_LINE_WAIT, greet(&mut tcp, token)).await.map_err(|_| io::ErrorKind::TimedOut)?? else {
        return Ok(());
    };
    match role {
        Role::Listen => listen(tcp, slot, room, rooms, ping, id).await,
        Role::Dial => {
            let phone = rooms.lock().unwrap().get(&room).map(|(_, tx)| tx.clone());
            let refused = match phone {
                Some(tx) => tx.try_send((tcp, slot)).err().map(|e| e.into_inner().0),
                None => Some(tcp),
            };
            if let Some(mut tcp) = refused {
                tcp.write_all(b"none\n").await?;
            }
            Ok(())
        }
    }
}

/// The caller's first line, once it has shown that it has the token; None is a stranger.
async fn greet(tcp: &mut TcpStream, token: &str) -> io::Result<Option<(Role, String)>> {
    let line = read_line(tcp).await?;
    let words: Vec<&str> = line.split(' ').collect();
    let (role, room, given) = match words[..] {
        ["niro-relay", "2", role, room] => (role, room, None),
        // shortcut: version 1, which sends the token in the clear, is still taken from phones and computers not updated yet;
        // delete it once they are (two releases after 1.17).
        ["niro-relay", "1", role, room, given] => (role, room, Some(given)),
        _ => return Ok(None),
    };
    let role = match role {
        "listen" => Role::Listen,
        "dial" => Role::Dial,
        _ => return Ok(None),
    };
    if !valid_room(room) {
        return Ok(None);
    }
    let known = match given {
        Some(given) => same(given, token),
        None => {
            let mut random = [0u8; 16];
            getrandom::getrandom(&mut random).map_err(|e| io::Error::other(e.to_string()))?;
            let nonce = hex(&random);
            tcp.write_all(format!("{nonce}\n").as_bytes()).await?;
            same(&read_line(tcp).await?, &proof(token, &line, &nonce))
        }
    };
    Ok(known.then(|| (role, room.to_owned())))
}

/// Compared in constant time.
fn same(a: &str, b: &str) -> bool {
    a.len() == b.len() && a.bytes().zip(b.bytes()).fold(0, |d, (a, b)| d | (a ^ b)) == 0
}

/// What shows that a caller has the token (niro-phone's `relay::proof` and the phone app's DirectRelay.proof make the same).
fn proof(token: &str, line: &str, nonce: &str) -> String {
    let mut mac = Hmac::<Sha256>::new_from_slice(token.as_bytes()).expect("any key length");
    mac.update(format!("{line} {nonce}").as_bytes());
    hex(&mac.finalize().into_bytes())
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// A connection to the relay that has said its `line` ("niro-relay 2 dial ROOM") and shown it has the token.
async fn call(relay: &str, line: &str, token: &str) -> io::Result<TcpStream> {
    let greeting = async {
        let mut tcp = TcpStream::connect(relay).await?;
        tcp.set_nodelay(true)?;
        tcp.write_all(format!("{line}\n").as_bytes()).await?;
        let nonce = read_line(&mut tcp).await?;
        tcp.write_all(format!("{}\n", proof(token, line, &nonce)).as_bytes()).await?;
        Ok(tcp)
    };
    tokio::time::timeout(FIRST_LINE_WAIT, greeting).await.map_err(|_| io::ErrorKind::TimedOut)?
}

/// A phone waits in its room until a computer asks for it, then the two are joined. A phone back after
/// its network changed takes its room over; the connection it left is closed.
async fn listen(mut phone: TcpStream, _slot: OwnedSemaphorePermit, room: String, rooms: &Rooms, ping: Duration, id: u64) -> io::Result<()> {
    let (tx, mut rx) = mpsc::channel(1);
    rooms.lock().unwrap().insert(room.clone(), (id, tx));
    let computer = wait(&mut phone, &mut rx, ping).await;
    {
        let mut rooms = rooms.lock().unwrap();
        if rooms.get(&room).is_some_and(|(owner, _)| *owner == id) {
            rooms.remove(&room);
        }
    }
    let Some((mut computer, _computer_slot)) = computer? else { return Ok(()) };
    phone.write_all(b"go\n").await?;
    computer.write_all(b"ok\n").await?;
    join(phone, computer, IDLE).await;
    Ok(())
}

/// Pings the waiting phone until a computer comes (Some), the room is taken over or the phone goes (None).
async fn wait(phone: &mut TcpStream, rx: &mut mpsc::Receiver<Computer>, ping: Duration) -> io::Result<Option<Computer>> {
    let mut tick = tokio::time::interval_at(Instant::now() + ping, ping);
    let mut byte = [0u8; 1];
    loop {
        tokio::select! {
            computer = rx.recv() => return Ok(computer),
            _ = tick.tick() => phone.write_all(b"p\n").await?,
            // A waiting phone says nothing: its end, or anything it sends, ends the wait.
            _ = phone.read(&mut byte) => return Ok(None),
        }
    }
}

/// Bytes both ways until either side closes, or neither says anything for `idle`.
async fn join(a: TcpStream, b: TcpStream, idle: Duration) {
    let last = Mutex::new(Instant::now());
    let (mut ar, mut aw) = a.into_split();
    let (mut br, mut bw) = b.into_split();
    tokio::select! {
        _ = copy(&mut ar, &mut bw, &last) => {}
        _ = copy(&mut br, &mut aw, &last) => {}
        _ = quiet(&last, idle) => {}
    }
}

async fn copy(from: &mut (impl AsyncReadExt + Unpin), to: &mut (impl AsyncWriteExt + Unpin), last: &Mutex<Instant>) -> io::Result<()> {
    let mut buf = vec![0u8; 16 * 1024];
    loop {
        let n = from.read(&mut buf).await?;
        if n == 0 {
            return Ok(());
        }
        to.write_all(&buf[..n]).await?;
        *last.lock().unwrap() = Instant::now();
    }
}

async fn quiet(last: &Mutex<Instant>, idle: Duration) {
    loop {
        let until = *last.lock().unwrap() + idle;
        if Instant::now() >= until {
            return;
        }
        tokio::time::sleep_until(until).await;
    }
}

/// `share`: waits in `room` for whoever opens it and joins each with a new connection to `target`; waits
/// again at once for the next. Backs off from 5 seconds to 10 minutes while the relay can't be had.
async fn share(relay: String, room: String, target: String, token: Arc<str>) -> io::Result<()> {
    let mut pause = Duration::from_secs(5);
    loop {
        match wait_at(&relay, &room, &token).await {
            Ok(viewer) => {
                pause = Duration::from_secs(5);
                let target = target.clone();
                tokio::spawn(async move {
                    match TcpStream::connect(&target).await {
                        Ok(local) => join(viewer, local, IDLE).await,
                        Err(e) => eprintln!("niro-relay: {target}: {e}"),
                    }
                });
            }
            Err(e) => {
                // A wrong token, or a relay older than this program, is an end of file at once: it closes without a word.
                eprintln!("niro-relay: {relay}: {e}; again in {}s", pause.as_secs());
                tokio::time::sleep(pause).await;
                pause = (pause * 2).min(Duration::from_secs(600));
            }
        }
    }
}

/// One wait at the relay: the connection once someone opened the room ("go").
async fn wait_at(relay: &str, room: &str, token: &str) -> io::Result<TcpStream> {
    let mut tcp = call(relay, &format!("niro-relay 2 listen {room}"), token).await?;
    loop {
        // A "p" every 4 minutes: twice that in silence, and the way to the relay is gone.
        match tokio::time::timeout(PING * 2, read_line(&mut tcp)).await.map_err(|_| io::ErrorKind::TimedOut)??.as_str() {
            "p" => {}
            "go" => return Ok(tcp),
            _ => return Err(io::ErrorKind::InvalidData.into()),
        }
    }
}

/// `open`: each connection to `listener` goes to whoever shares `room`.
async fn open(listener: TcpListener, relay: String, room: String, token: Arc<str>) -> io::Result<()> {
    loop {
        let viewer = match listener.accept().await {
            Ok((tcp, _)) => tcp,
            Err(e) => {
                eprintln!("niro-relay: {e}");
                tokio::time::sleep(Duration::from_millis(200)).await;
                continue;
            }
        };
        let (relay, room, token) = (relay.clone(), room.clone(), token.clone());
        tokio::spawn(async move {
            match dial(&relay, &room, &token).await {
                Ok(far) => join(viewer, far, IDLE).await,
                Err(e) => eprintln!("niro-relay: room {room}: {e}"),
            }
        });
    }
}

/// The relay's way to whoever shares `room`. A remote desktop client opens a second connection right
/// after its first, before `share` waits again: "none" is tried twice more, half a second apart.
async fn dial(relay: &str, room: &str, token: &str) -> io::Result<TcpStream> {
    for _ in 0..3 {
        let mut tcp = call(relay, &format!("niro-relay 2 dial {room}"), token).await?;
        match tokio::time::timeout(FIRST_LINE_WAIT, read_line(&mut tcp)).await.map_err(|_| io::ErrorKind::TimedOut)??.as_str() {
            "ok" => return Ok(tcp),
            "none" => tokio::time::sleep(Duration::from_millis(500)).await,
            _ => return Err(io::ErrorKind::InvalidData.into()),
        }
    }
    Err(io::Error::other("nobody shares it"))
}

/// One line, a byte at a time: whatever follows it belongs to the TLS behind it. At most 200 bytes.
async fn read_line(tcp: &mut TcpStream) -> io::Result<String> {
    let mut line = Vec::new();
    let mut byte = [0u8; 1];
    while line.len() < 200 {
        if tcp.read(&mut byte).await? == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        if byte[0] == b'\n' {
            return String::from_utf8(line).map_err(|_| io::ErrorKind::InvalidData.into());
        }
        line.push(byte[0]);
    }
    Err(io::ErrorKind::InvalidData.into())
}

#[cfg(test)]
mod tests {
    use super::*;

    const TOKEN: &str = "test-token-0123456789";
    const ROOM: &str = "0123456789abcdef0123456789abcdef";

    async fn relay(ping: Duration) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap().to_string();
        tokio::spawn(serve(listener, TOKEN.into(), ping));
        address
    }

    async fn says(address: &str, line: &str) -> TcpStream {
        let mut tcp = TcpStream::connect(address).await.unwrap();
        tcp.write_all(format!("{line}\n").as_bytes()).await.unwrap();
        tcp
    }

    #[tokio::test]
    async fn joins_a_waiting_phone_with_its_computer() {
        let address = relay(Duration::from_secs(60)).await;
        let mut phone = says(&address, &format!("niro-relay 1 listen {ROOM} {TOKEN}")).await;
        tokio::time::sleep(Duration::from_millis(50)).await;
        let mut computer = says(&address, &format!("niro-relay 1 dial {ROOM} {TOKEN}")).await;
        assert_eq!(read_line(&mut computer).await.unwrap(), "ok");
        assert_eq!(read_line(&mut phone).await.unwrap(), "go");
        computer.write_all(b"hello phone").await.unwrap();
        let mut got = [0u8; 11];
        phone.read_exact(&mut got).await.unwrap();
        assert_eq!(&got, b"hello phone");
        phone.write_all(b"hi").await.unwrap();
        let mut got = [0u8; 2];
        computer.read_exact(&mut got).await.unwrap();
        assert_eq!(&got, b"hi");
        // The room is free again: the next computer finds nobody until the phone waits anew.
        let mut late = says(&address, &format!("niro-relay 1 dial {ROOM} {TOKEN}")).await;
        assert_eq!(read_line(&mut late).await.unwrap(), "none");
    }

    #[tokio::test]
    async fn pings_a_waiting_phone() {
        let address = relay(Duration::from_millis(50)).await;
        let mut phone = says(&address, &format!("niro-relay 1 listen {ROOM} {TOKEN}")).await;
        assert_eq!(read_line(&mut phone).await.unwrap(), "p");
        assert_eq!(read_line(&mut phone).await.unwrap(), "p");
    }

    #[tokio::test]
    async fn refuses_the_wrong_token_and_an_empty_room() {
        let address = relay(Duration::from_secs(60)).await;
        let mut stranger = says(&address, &format!("niro-relay 1 listen {ROOM} wrong-token-0123456789")).await;
        assert_eq!(stranger.read(&mut [0u8; 8]).await.unwrap(), 0, "closed without a word");
        let mut computer = says(&address, &format!("niro-relay 1 dial {ROOM} {TOKEN}")).await;
        assert_eq!(read_line(&mut computer).await.unwrap(), "none");
        let mut odd = says(&address, &format!("niro-relay 1 dial NOT-HEX {TOKEN}")).await;
        assert_eq!(odd.read(&mut [0u8; 8]).await.unwrap(), 0);
    }

    #[tokio::test]
    async fn a_phone_back_takes_its_room_over() {
        let address = relay(Duration::from_secs(60)).await;
        let mut old = says(&address, &format!("niro-relay 1 listen {ROOM} {TOKEN}")).await;
        tokio::time::sleep(Duration::from_millis(50)).await;
        let mut new = says(&address, &format!("niro-relay 1 listen {ROOM} {TOKEN}")).await;
        assert_eq!(old.read(&mut [0u8; 8]).await.unwrap(), 0, "the connection it left is closed");
        let mut computer = says(&address, &format!("niro-relay 1 dial {ROOM} {TOKEN}")).await;
        assert_eq!(read_line(&mut computer).await.unwrap(), "ok");
        assert_eq!(read_line(&mut new).await.unwrap(), "go");
    }

    #[tokio::test]
    async fn a_silent_pair_is_parted() {
        let (a, mut a_far) = pair().await;
        let (b, mut b_far) = pair().await;
        let joined = tokio::spawn(join(a, b, Duration::from_millis(300)));
        a_far.write_all(b"x").await.unwrap();
        b_far.read_exact(&mut [0u8; 1]).await.unwrap();
        joined.await.unwrap();
        assert_eq!(b_far.read(&mut [0u8; 1]).await.unwrap(), 0);
    }

    async fn pair() -> (TcpStream, TcpStream) {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let far = TcpStream::connect(listener.local_addr().unwrap()).await.unwrap();
        (listener.accept().await.unwrap().0, far)
    }

    #[tokio::test]
    async fn shares_a_port_through_the_relay() {
        let address = relay(Duration::from_secs(60)).await;
        let desktop = TcpListener::bind("127.0.0.1:0").await.unwrap();
        tokio::spawn(share(address.clone(), ROOM.into(), desktop.local_addr().unwrap().to_string(), TOKEN.into()));
        let local = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let local_address = local.local_addr().unwrap();
        tokio::spawn(open(local, address, ROOM.into(), TOKEN.into()));
        tokio::time::sleep(Duration::from_millis(50)).await;
        // Twice: the share waits again after the first, and a quick second one is retried.
        for _ in 0..2 {
            let mut viewer = TcpStream::connect(local_address).await.unwrap();
            viewer.write_all(b"hi").await.unwrap();
            let (mut far, _) = desktop.accept().await.unwrap();
            let mut got = [0u8; 2];
            far.read_exact(&mut got).await.unwrap();
            assert_eq!(&got, b"hi");
            far.write_all(b"yo").await.unwrap();
            viewer.read_exact(&mut got).await.unwrap();
            assert_eq!(&got, b"yo");
        }
    }

    #[tokio::test]
    async fn the_token_is_shown_without_sending_it() {
        let address = relay(Duration::from_secs(60)).await;
        let line = format!("niro-relay 2 dial {ROOM}");
        // The right answer to this relay's own question gets in ("none": nobody waits there).
        let mut computer = call(&address, &line, TOKEN).await.unwrap();
        assert_eq!(read_line(&mut computer).await.unwrap(), "none");
        // Another token, or an answer heard on another connection, does not.
        let mut stranger = call(&address, &line, "wrong-token-0123456789").await.unwrap();
        assert_eq!(stranger.read(&mut [0u8; 8]).await.unwrap(), 0);
        let mut first = says(&address, &line).await;
        let heard = proof(TOKEN, &line, &read_line(&mut first).await.unwrap());
        let mut replay = says(&address, &line).await;
        read_line(&mut replay).await.unwrap();
        replay.write_all(format!("{heard}\n").as_bytes()).await.unwrap();
        assert_eq!(replay.read(&mut [0u8; 8]).await.unwrap(), 0);
        // The same in niro-phone and the phone app.
        assert_eq!(proof(TOKEN, &line, "00112233445566778899aabbccddeeff"), "20fc1746fa401cb83c25e280f77896c28eef6fb0b6d0469ab3b2c134d788f4a2");
    }

    #[test]
    fn tokens() {
        assert!(valid_token("abcdefghij-_0123"));
        assert!(!valid_token("short"));
        assert!(!valid_token("has space in it ok"));
    }
}
