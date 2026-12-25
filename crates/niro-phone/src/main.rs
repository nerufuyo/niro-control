// SPDX-License-Identifier: AGPL-3.0-or-later
// See NOTICE.

//! `niro-phone pair` pairs with the Niro phone app, as many phones as there are; `niro-phone run` keeps
//! the link to one of them open as a JSON-lines bridge: each message from the phone is a line on stdout,
//! each line on stdin goes to it (`{"t":"clip","text":"hi"}`). `niro-phone forget` drops a pairing on this
//! computer. Where several phones are paired, the commands take the one meant: its id, from `list`.
//! `niro-phone relay set HOST:PORT TOKEN` names a relay (crates/niro-relay) for phones on other networks;
//! `niro-phone screen on` offers this computer's remote desktop through it, to the phones and to other computers.

use std::collections::HashSet;
use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use niro_phone::discovery::{self, SERVICE};
use niro_phone::frame::{self, Frame};
use niro_phone::link::{self, Identity, Paired};
use niro_phone::pair;
use niro_phone::relay::{self, Relay, Screen};
use rustls::pki_types::ServerName;
use serde_json::{Value, json};
use tokio::io::{AsyncBufRead, AsyncBufReadExt, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader};

/// The phone waits this long after its Pair tap.
const PAIR_WINDOW: Duration = Duration::from_secs(600);
/// A phone that went without a word (rebooted, out of reach) leaves the link looking open: after `ask`
/// with nothing from it, it is asked whether it is there (rarely: each time wakes it), and after `gone`
/// more it is gone.
struct Beat {
    ask: Duration,
    gone: Duration,
}
const NEARBY: Beat = Beat { ask: Duration::from_secs(60), gone: Duration::from_secs(150) };
/// Through the relay, on mobile data: rarer, for the phone's battery, yet under the five minutes after
/// which mobile networks drop a quiet connection (niro-relay parts a pair quiet for 15).
const RELAYED: Beat = Beat { ask: Duration::from_secs(240), gone: Duration::from_secs(600) };

const USAGE: &str = "usage: niro-phone pair [--json] [--owner] | list | run [PHONE] | forget [PHONE] | owner [PHONE] on|off
       niro-phone host list [PHONE] | host add IP[:PORT] [PHONE] | host remove IP[:PORT] [PHONE]
       niro-phone relay | relay set HOST:PORT TOKEN | relay off
       niro-phone screen | screen on [PORT] | screen off";

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<()> {
    let dir = link::dir();
    let args: Vec<String> = std::env::args().skip(1).collect();
    let args: Vec<&str> = args.iter().map(String::as_str).collect();
    match args[..] {
        ["pair", ref flags @ ..] if flags.iter().all(|f| ["--json", "--owner"].contains(f)) => {
            pair_phone(&dir, flags.contains(&"--json"), flags.contains(&"--owner")).await
        }
        ["list"] => {
            for p in Paired::all(&dir) {
                println!("{}  {}{}", p.id(), if p.name.is_empty() { &p.model } else { &p.name }, if p.owner { "  (owner)" } else { "" });
            }
            Ok(())
        }
        // The owner's phones get this computer's own data: its relay, screen, servers and clipboard.
        ["owner", ref rest @ ..] if matches!(rest.last(), Some(&"on" | &"off")) => {
            let (on, phone) = rest.split_last().expect("matched");
            Paired::update(&dir, pick(&dir, phone)?.id(), |p| p.owner = *on == "on")?;
            eprintln!("The phone hears it the next time it links here.");
            Ok(())
        }
        ["run", ref phone @ ..] => run(&dir, pick(&dir, phone)?.id()).await,
        ["host", "list", ref phone @ ..] => {
            pick(&dir, phone)?.hosts.iter().for_each(|h| println!("{h}"));
            Ok(())
        }
        ["host", "add", host, ref phone @ ..] if link::parse_host(host).is_some() => {
            Paired::update(&dir, pick(&dir, phone)?.id(), |p| {
                if !p.hosts.iter().any(|h| h == host) {
                    p.hosts.push(host.into());
                }
            })
        }
        ["host", "remove", host, ref phone @ ..] => Paired::update(&dir, pick(&dir, phone)?.id(), |p| p.hosts.retain(|h| h != host)),
        ["relay"] => {
            println!("{}", Relay::load(&dir).map_or("no relay".into(), |r| r.address));
            Ok(())
        }
        ["relay", "set", address, token] => {
            Relay::new(address, token).context("relay set HOST:PORT TOKEN, the token 16 to 64 of A-Z a-z 0-9 - _")?.save(&dir)?;
            if Screen::load(&dir).is_some() {
                systemctl(&["try-restart", SCREEN_UNIT])?;
            }
            eprintln!("Phones get it the next time they link here.");
            Ok(())
        }
        ["relay", "off"] => {
            if Screen::load(&dir).is_some() {
                screen_off(&dir)?;
                eprintln!("Sharing this screen is off too: it went through the relay.");
            }
            Relay::remove(&dir)
        }
        ["screen"] => {
            match (Screen::load(&dir), Relay::load(&dir)) {
                (Some(s), Some(r)) => {
                    let room = Screen::room(&Identity::load_or_create(&dir)?.fingerprint);
                    println!("on: port {} through {}, room {room}", s.port, r.address);
                }
                _ => println!("off"),
            }
            Ok(())
        }
        ["screen", "on", ref port @ ..] => {
            let port = match port {
                [] => 3389,
                [p] => p.parse().ok().filter(|&p| p > 0).context("screen on [PORT]: the remote desktop's port")?,
                _ => bail!(USAGE),
            };
            let relay = Relay::load(&dir).context("name a relay first: niro-phone relay set HOST:PORT TOKEN")?;
            Screen { port }.save(&dir)?;
            systemctl(&["enable", SCREEN_UNIT])?;
            systemctl(&["restart", SCREEN_UNIT])?;
            let room = Screen::room(&Identity::load_or_create(&dir)?.fingerprint);
            println!("This screen's remote desktop (port {port}) waits at {}.", relay.address);
            println!("Phones show it the next time they link here: Screen, beside this computer in the Niro Control app.");
            println!("From another computer, with niro-relay there (any system):");
            println!("  NIRO_RELAY={} NIRO_RELAY_TOKEN={} niro-relay open {room} 127.0.0.1:13389", relay.address, relay.token);
            println!("then point its remote desktop client at 127.0.0.1:13389.");
            Ok(())
        }
        ["screen", "off"] => screen_off(&dir),
        // niro-screen.service: niro-relay beside this program, sharing the port with the room.
        ["screen", "serve"] => {
            use std::os::unix::process::CommandExt;
            let screen = Screen::load(&dir).context("sharing this screen is off: niro-phone screen on")?;
            let relay = Relay::load(&dir).context("no relay: niro-phone relay set HOST:PORT TOKEN")?;
            let room = Screen::room(&Identity::load_or_create(&dir)?.fingerprint);
            let error = std::process::Command::new(std::env::current_exe()?.with_file_name("niro-relay"))
                .args(["share", &room, &format!("127.0.0.1:{}", screen.port)])
                .env("NIRO_RELAY", &relay.address)
                .env("NIRO_RELAY_TOKEN", &relay.token)
                .exec();
            Err(error).context("niro-relay")
        }
        ["forget", ref phone @ ..] => {
            pick(&dir, phone)?.forget(&dir)?;
            eprintln!("Forgotten. Remove this computer in the Niro Control app too.");
            Ok(())
        }
        _ => bail!(USAGE),
    }
}

const SCREEN_UNIT: &str = "niro-screen.service";
const UNPAIRED: &str = "the phone unpaired this computer";

fn screen_off(dir: &std::path::Path) -> Result<()> {
    systemctl(&["disable", "--now", SCREEN_UNIT])?;
    Screen::remove(dir)
}

fn systemctl(args: &[&str]) -> Result<()> {
    let ok = std::process::Command::new("systemctl").arg("--user").args(args).status().context("systemctl")?.success();
    if !ok {
        bail!("systemctl --user {} failed", args.join(" "));
    }
    Ok(())
}

/// The phone a command is about: the one named by its id, or the only one.
fn pick(dir: &std::path::Path, phone: &[&str]) -> Result<Paired> {
    match phone {
        [] => {
            let mut all = Paired::all(dir);
            match all.len() {
                0 => bail!("not paired yet: run niro-phone pair"),
                1 => Ok(all.remove(0)),
                _ => bail!("several phones are paired: say which, by its id from niro-phone list"),
            }
        }
        [id] => Paired::find(dir, id).with_context(|| format!("no phone {id}: see niro-phone list")),
        _ => bail!(USAGE),
    }
}

fn computer_name() -> String {
    std::fs::read_to_string("/proc/sys/kernel/hostname").map(|s| s.trim().to_string()).unwrap_or_default()
}

/// Shows the code and waits for a phone. With `json`, for island-daemon: the code is a line on stdout,
/// `{"url", "rows", "code"}`: its rows of 0s and 1s, and the digits the phone shows too.
/// `owner`: the phone is the owner's (the code shows "OW" before the digits, here and on the phone), and gets
/// this computer's own data; any other is a guest, whose own things alone show here.
async fn pair_phone(dir: &std::path::Path, json: bool, owner: bool) -> Result<()> {
    let id = Identity::load_or_create(dir)?;
    let mut secret = [0u8; 16];
    getrandom(&mut secret)?;
    let name = computer_name();
    let url = pair::link(&secret, &id.fingerprint, &name) + if owner { "&o=1" } else { "" };
    let code = format!("{}{}", if owner { "OW " } else { "" }, pair::code(&id.fingerprint));
    if json {
        line(&mut tokio::io::stdout(), &json!({"url": url, "rows": qr_rows(&url)?, "code": code})).await?;
    } else {
        print_qr(&url)?;
        eprintln!("Install the Niro Control app on the phone (Niro-Control.apk, where the release has it, or built from android/),");
        eprintln!("then scan this code with its camera. Tap Pair only if the phone shows {code}:\n{url}\n\nWaiting for the phone…");
    }
    let deadline = Instant::now() + PAIR_WINDOW;
    while Instant::now() < deadline {
        for service in discovery::browse(SERVICE, Duration::from_secs(2)).await? {
            if let Ok(Ok(paired)) = tokio::time::timeout(Duration::from_secs(10), try_pair(&service, &id, &secret, &name)).await {
                // Paired again, it keeps the addresses it was given.
                let hosts = Paired::find(dir, paired.id()).map(|p| p.hosts).unwrap_or_default();
                let paired = Paired { hosts, owner, ..paired };
                paired.save(dir)?;
                eprintln!("Paired with {}. Start the link with: niro-phone run {}", paired.model, paired.id());
                return Ok(());
            }
        }
    }
    bail!("no phone paired within ten minutes")
}

async fn try_pair(service: &discovery::Service, id: &Identity, secret: &[u8], name: &str) -> Result<Paired> {
    let (mut tls, phone) = link::connect(&service.addr, service.port, id, None).await?;
    let ask = json!({"t": "pair", "proof": pair::proof(secret, "computer", &phone, &id.fingerprint), "name": name});
    tls.write_all(&frame::message(&ask).context("frame")?).await?;
    let mut reader = frame::Reader::default();
    let mut buf = vec![0u8; 16 * 1024];
    loop {
        let n = tls.read(&mut buf).await?;
        if n == 0 {
            bail!("closed: this phone isn't waiting for us");
        }
        if let Some(Frame::Message(answer)) = reader.push(&buf[..n])?.into_iter().next() {
            let expected = pair::proof(secret, "phone", &phone, &id.fingerprint);
            if answer["t"] != "paired" || !pair::same(answer["proof"].as_str().unwrap_or(""), &expected) {
                bail!("the phone's proof is wrong");
            }
            let model = answer["model"].as_str().unwrap_or("your phone").to_string();
            let phone_name = answer["name"].as_str().unwrap_or_default().to_string();
            return Ok(Paired { key: pair::hex(&phone), model, name: phone_name, hosts: vec![], last: None, owner: false });
        }
    }
}

/// Says what went wrong, once until the next link: a phone that is away is tried again every few seconds.
fn complain(said: &mut HashSet<String>, why: String) {
    if said.insert(why.clone()) {
        eprintln!("niro-phone: {why}");
    }
}

async fn run(dir: &std::path::Path, phone: &str) -> Result<()> {
    let id = Identity::load_or_create(dir)?;
    let want = format!("niro-{phone}");
    let mut stdin = BufReader::new(tokio::io::stdin()).lines();
    let mut stdout = tokio::io::stdout();
    let mut said = HashSet::new();
    // Read again each time: its addresses may have changed, or it was forgotten.
    while let Some(paired) = Paired::find(dir, phone) {
        let key: [u8; 32] = pair::unhex(&paired.key).and_then(|k| k.try_into().ok()).context("the phone's file is damaged")?;
        // mDNS on this network first, then where the phone was last, then the addresses given
        // (Tailscale): the pinned key decides, whichever address answers.
        let services = discovery::browse(SERVICE, Duration::from_secs(3)).await.unwrap_or_default();
        let mut tries: Vec<(String, u16)> = services.iter().filter(|s| s.name == want).map(|s| (s.addr.clone(), s.port)).collect();
        for h in paired.last.iter().chain(&paired.hosts) {
            if let Some(t) = link::parse_host(h)
                && !tries.contains(&t)
            {
                tries.push(t);
            }
        }
        let mut joined = None;
        for (addr, port) in tries {
            match link::connect(&addr, port, &id, Some(key)).await {
                Ok((tls, _)) => {
                    let _ = Paired::update(dir, phone, |p| p.last = Some(format!("{addr}:{port}")));
                    joined = Some((tls, NEARBY));
                    break;
                }
                Err(e) => complain(&mut said, format!("{addr}:{port}: {e:#}")),
            }
        }
        // Not nearby: through the relay, where the phone waits while no computer is linked.
        // A guest's phone gets no relay (it is the owner's server): it links on the same network only.
        let relay = Relay::load(dir).filter(|_| paired.owner);
        if joined.is_none()
            && let Some(relay) = &relay
        {
            match relay::dial(relay, &relay::room(&paired.key)).await {
                Ok(tcp) => match link::over(tcp, ServerName::try_from("niro-relay").expect("a name"), &id, Some(key)).await {
                    Ok((tls, _)) => joined = Some((tls, RELAYED)),
                    Err(e) => complain(&mut said, format!("through the relay: {e:#}")),
                },
                // The usual answer while the phone is off, nearby or linked elsewhere: no line each time.
                Err(e) if e.to_string().contains("isn't waiting") => {}
                Err(e) => complain(&mut said, format!("relay: {e:#}")),
            }
        }
        if let Some((mut tls, beat)) = joined {
            said.clear();
            // Where to wait while no computer is linked; none named, and the phone waits nowhere.
            let mut given = match &relay {
                Some(r) => json!({"t": "relay", "owner": paired.owner, "address": r.address, "token": r.token}),
                None => json!({"t": "relay", "owner": paired.owner}),
            };
            // This computer's screen, if it's shared: the phone opens it through the same relay.
            if relay.is_some()
                && let Some(screen) = Screen::load(dir)
            {
                given["screen"] = json!({"room": Screen::room(&id.fingerprint), "port": screen.port});
            }
            tls.write_all(&frame::message(&given).expect("small")).await?;
            let hello = |name: &str| {
                let _ = Paired::update(dir, phone, |p| p.name = name.into());
            };
            let why = session(tls, &mut stdin, &mut stdout, hello, &beat).await;
            line(&mut stdout, &json!({"t": "niro-disconnected", "why": format!("{why:#}")})).await?;
            if why.to_string() == "stdin closed" {
                return Ok(());
            }
            // Unpaired on the phone (a phone has one computer): forgotten here too, and the daemon told.
            if why.to_string() == UNPAIRED {
                paired.forget(dir)?;
                line(&mut stdout, &json!({"t": "unpaired"})).await?;
                return Ok(());
            }
        }
        tokio::time::sleep(Duration::from_secs(5)).await;
    }
    Ok(())
}

/// One connection: phone → stdout, stdin → phone, until either ends or the phone is gone. `named` hears
/// what the phone calls itself. Always returns why it ended.
async fn session<S: tokio::io::AsyncRead + AsyncWrite>(
    tls: S,
    stdin: &mut tokio::io::Lines<impl AsyncBufRead + Unpin>,
    stdout: &mut (impl AsyncWrite + Unpin),
    mut named: impl FnMut(&str),
    beat: &Beat,
) -> anyhow::Error {
    let (mut rd, mut wr) = tokio::io::split(tls);
    let mut reader = frame::Reader::default();
    let mut buf = vec![0u8; 64 * 1024];
    let mut heard = tokio::time::Instant::now();
    let mut asked = false;
    loop {
        let wake = heard + if asked { beat.gone } else { beat.ask };
        tokio::select! {
            n = rd.read(&mut buf) => {
                let n = match n { Ok(0) => return anyhow::anyhow!("the phone closed the link"), Ok(n) => n, Err(e) => return e.into() };
                heard = tokio::time::Instant::now();
                asked = false;
                let frames = match reader.push(&buf[..n]) { Ok(f) => f, Err(e) => return e };
                for f in frames {
                    // shortcut: file pieces (kind 1) are dropped; transfers come with the daemon integration.
                    let Frame::Message(m) = f else { continue };
                    if m["t"] == "pong" { continue }
                    if m["t"] == "unpaired" { return anyhow::anyhow!(UNPAIRED) }
                    if m["t"] == "hello" && let Some(name) = m["name"].as_str().filter(|n| !n.is_empty()) { named(name) }
                    if let Err(e) = line(stdout, &m).await { return e }
                }
            }
            () = tokio::time::sleep_until(wake) => {
                if asked { return anyhow::anyhow!("the phone stopped answering") }
                asked = true;
                let ping = frame::message(&json!({"t": "ping", "id": 0})).expect("small");
                if let Err(e) = wr.write_all(&ping).await { return e.into() }
            }
            l = stdin.next_line() => {
                let Ok(Some(l)) = l else { return anyhow::anyhow!("stdin closed") };
                match serde_json::from_str::<Value>(&l) {
                    Ok(m @ Value::Object(_)) => match frame::message(&m) {
                        Some(f) => if let Err(e) = wr.write_all(&f).await { return e.into() },
                        None => eprintln!("niro-phone: message too big"),
                    },
                    _ => eprintln!("niro-phone: not a JSON object: {l}"),
                }
            }
        }
    }
}

async fn line(out: &mut (impl AsyncWrite + Unpin), v: &Value) -> Result<()> {
    let mut s = serde_json::to_vec(v)?;
    s.push(b'\n');
    out.write_all(&s).await?;
    out.flush().await?;
    Ok(())
}

fn getrandom(buf: &mut [u8]) -> Result<()> {
    rustls::crypto::ring::default_provider().secure_random.fill(buf).map_err(|_| anyhow::anyhow!("no randomness"))
}

/// The code, each row as 0s and 1s (dark). The least error correction: the address is long, and bigger
/// modules on a screen read better than spare ones.
fn qr_rows(url: &str) -> Result<Vec<String>> {
    let code = qrcode::QrCode::with_error_correction_level(url.as_bytes(), qrcode::EcLevel::L)?;
    let dark = |c: &qrcode::Color| if *c == qrcode::Color::Dark { '1' } else { '0' };
    Ok(code.to_colors().chunks(code.width()).map(|row| row.iter().map(dark).collect()).collect())
}

/// The code in the terminal, two modules a character, with a quiet zone.
fn print_qr(url: &str) -> Result<()> {
    let rows = qr_rows(url)?;
    let w = rows.len() as i32;
    let dark = |x: i32, y: i32| x >= 0 && y >= 0 && x < w && y < w && rows[y as usize].as_bytes()[x as usize] == b'1';
    let mut out = String::new();
    for y in (-2..w + 2).step_by(2) {
        for x in -2..w + 2 {
            out.push(match (dark(x, y), dark(x, y + 1)) {
                (false, false) => '█',
                (false, true) => '▀',
                (true, false) => '▄',
                (true, true) => ' ',
            });
        }
        out.push('\n');
    }
    eprintln!("{out}");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn next(phone: &mut tokio::io::DuplexStream, reader: &mut frame::Reader) -> Value {
        let mut buf = [0u8; 1024];
        let n = phone.read(&mut buf).await.unwrap();
        match reader.push(&buf[..n]).unwrap().remove(0) {
            Frame::Message(m) => m,
            _ => panic!("a message"),
        }
    }

    /// Time is tokio's, which jumps to the next timer while nothing else happens.
    #[tokio::test(start_paused = true)]
    async fn a_silent_phone_is_asked_then_given_up() {
        let (link, mut phone) = tokio::io::duplex(4096);
        let (_typed, stdin) = tokio::io::duplex(64);
        let start = tokio::time::Instant::now();
        let computer = tokio::spawn(async move {
            let (mut out, mut stdin) = (Vec::new(), BufReader::new(stdin).lines());
            let mut name = String::new();
            let why = session(link, &mut stdin, &mut out, |n| name = n.into(), &NEARBY).await;
            (why.to_string(), String::from_utf8(out).unwrap(), name)
        });
        let mut reader = frame::Reader::default();
        phone.write_all(&frame::message(&json!({"t": "hello", "name": "Redmi 12"})).unwrap()).await.unwrap();
        // It answers the first time: the link stays, and its answer is not passed on.
        assert_eq!(next(&mut phone, &mut reader).await["t"], "ping");
        assert_eq!(start.elapsed().as_secs(), NEARBY.ask.as_secs());
        phone.write_all(&frame::message(&json!({"t": "pong", "id": 0})).unwrap()).await.unwrap();
        // Then it is gone, its side of the link still open.
        assert_eq!(next(&mut phone, &mut reader).await["t"], "ping");
        let (why, out, name) = computer.await.unwrap();
        assert_eq!(why, "the phone stopped answering");
        assert_eq!(start.elapsed().as_secs(), (NEARBY.ask + NEARBY.gone).as_secs());
        assert_eq!(name, "Redmi 12");
        assert!(out.contains("hello") && !out.contains("pong"));
    }

    #[test]
    fn the_code_is_square() {
        let rows = qr_rows(&pair::link(&[1; 16], &[2; 32], "a computer")).unwrap();
        assert!(rows.iter().all(|r| r.len() == rows.len() && r.bytes().all(|b| b == b'0' || b == b'1')));
        assert!(rows[0].starts_with("11111110"), "the finder pattern");
    }
}
