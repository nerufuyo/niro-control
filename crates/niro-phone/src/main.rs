// SPDX-License-Identifier: AGPL-3.0-or-later
// See NOTICE.

//! `niro-phone pair` pairs with the Niro phone app, as many phones as there are; `niro-phone run` keeps
//! the link to one of them open as a JSON-lines bridge: each message from the phone is a line on stdout,
//! each line on stdin goes to it (`{"t":"clip","text":"hi"}`). `niro-phone forget` drops a pairing on this
//! computer. Where several phones are paired, the commands take the one meant: its id, from `list`.

use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use niro_phone::discovery::{self, SERVICE};
use niro_phone::frame::{self, Frame};
use niro_phone::link::{self, Identity, Paired};
use niro_phone::pair;
use serde_json::{Value, json};
use tokio::io::{AsyncBufRead, AsyncBufReadExt, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader};

/// The phone waits this long after its Pair tap.
const PAIR_WINDOW: Duration = Duration::from_secs(600);
/// A phone that went without a word (rebooted, out of reach) leaves the link looking open: after this long
/// with nothing from it, it is asked whether it is there (rarely: each time wakes it)…
const ASK_AFTER: Duration = Duration::from_secs(60);
/// …and after this long it is gone.
const GONE_AFTER: Duration = Duration::from_secs(150);

const USAGE: &str = "usage: niro-phone pair [--json] | list | run [PHONE] | forget [PHONE]
       niro-phone host list [PHONE] | host add IP[:PORT] [PHONE] | host remove IP[:PORT] [PHONE]";

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<()> {
    let dir = link::dir();
    let args: Vec<String> = std::env::args().skip(1).collect();
    let args: Vec<&str> = args.iter().map(String::as_str).collect();
    match args[..] {
        ["pair"] => pair_phone(&dir, false).await,
        ["pair", "--json"] => pair_phone(&dir, true).await,
        ["list"] => {
            for p in Paired::all(&dir) {
                println!("{}  {}", p.id(), if p.name.is_empty() { &p.model } else { &p.name });
            }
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
        ["forget", ref phone @ ..] => {
            pick(&dir, phone)?.forget(&dir)?;
            eprintln!("Forgotten. Remove this computer in the Niro phone app too.");
            Ok(())
        }
        _ => bail!(USAGE),
    }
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
/// `{"url", "rows"}`, its rows of 0s and 1s.
async fn pair_phone(dir: &std::path::Path, json: bool) -> Result<()> {
    let id = Identity::load_or_create(dir)?;
    let mut secret = [0u8; 16];
    getrandom(&mut secret)?;
    let name = computer_name();
    let url = pair::link(&secret, &id.fingerprint, &name);
    if json {
        line(&mut tokio::io::stdout(), &json!({"url": url, "rows": qr_rows(&url)?})).await?;
    } else {
        print_qr(&url)?;
        eprintln!("Install the Niro phone app (android/ in niro-control; Niro-phone.apk) on the phone,");
        eprintln!("then scan this code with its camera and tap Pair in Niro:\n{url}\n\nWaiting for the phone…");
    }
    let deadline = Instant::now() + PAIR_WINDOW;
    while Instant::now() < deadline {
        for service in discovery::browse(SERVICE, Duration::from_secs(2)).await? {
            if let Ok(Ok(paired)) = tokio::time::timeout(Duration::from_secs(10), try_pair(&service, &id, &secret, &name)).await {
                // Paired again, it keeps the addresses it was given.
                let hosts = Paired::find(dir, paired.id()).map(|p| p.hosts).unwrap_or_default();
                let paired = Paired { hosts, ..paired };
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
            return Ok(Paired { key: pair::hex(&phone), model, name: phone_name, hosts: vec![], last: None });
        }
    }
}

async fn run(dir: &std::path::Path, phone: &str) -> Result<()> {
    let id = Identity::load_or_create(dir)?;
    let want = format!("niro-{phone}");
    let mut stdin = BufReader::new(tokio::io::stdin()).lines();
    let mut stdout = tokio::io::stdout();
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
        for (addr, port) in tries {
            match link::connect(&addr, port, &id, Some(key)).await {
                Ok((tls, _)) => {
                    let _ = Paired::update(dir, phone, |p| p.last = Some(format!("{addr}:{port}")));
                    let hello = |name: &str| {
                        let _ = Paired::update(dir, phone, |p| p.name = name.into());
                    };
                    let why = session(tls, &mut stdin, &mut stdout, hello).await;
                    line(&mut stdout, &json!({"t": "niro-disconnected", "why": format!("{why:#}")})).await?;
                    if why.to_string() == "stdin closed" {
                        return Ok(());
                    }
                    break;
                }
                Err(e) => eprintln!("niro-phone: {addr}:{port}: {e:#}"),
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
) -> anyhow::Error {
    let (mut rd, mut wr) = tokio::io::split(tls);
    let mut reader = frame::Reader::default();
    let mut buf = vec![0u8; 64 * 1024];
    let mut heard = tokio::time::Instant::now();
    let mut asked = false;
    loop {
        let wake = heard + if asked { GONE_AFTER } else { ASK_AFTER };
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
            let why = session(link, &mut stdin, &mut out, |n| name = n.into()).await;
            (why.to_string(), String::from_utf8(out).unwrap(), name)
        });
        let mut reader = frame::Reader::default();
        phone.write_all(&frame::message(&json!({"t": "hello", "name": "Redmi 12"})).unwrap()).await.unwrap();
        // It answers the first time: the link stays, and its answer is not passed on.
        assert_eq!(next(&mut phone, &mut reader).await["t"], "ping");
        assert_eq!(start.elapsed().as_secs(), ASK_AFTER.as_secs());
        phone.write_all(&frame::message(&json!({"t": "pong", "id": 0})).unwrap()).await.unwrap();
        // Then it is gone, its side of the link still open.
        assert_eq!(next(&mut phone, &mut reader).await["t"], "ping");
        let (why, out, name) = computer.await.unwrap();
        assert_eq!(why, "the phone stopped answering");
        assert_eq!(start.elapsed().as_secs(), (ASK_AFTER + GONE_AFTER).as_secs());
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
