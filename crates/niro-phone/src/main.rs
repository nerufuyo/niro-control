// SPDX-License-Identifier: AGPL-3.0-or-later
// See NOTICE.

//! `niro-phone pair` pairs with the Niro phone app; `niro-phone run` keeps the link to it open as a
//! JSON-lines bridge: each message from the phone is a line on stdout, each line on stdin goes to it
//! (`{"t":"clip","text":"hi"}`). `niro-phone forget` drops the pairing on this computer.

use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use niro_phone::discovery::{self, SERVICE};
use niro_phone::frame::{self, Frame};
use niro_phone::link::{self, Identity, Paired};
use niro_phone::pair;
use serde_json::{Value, json};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};

/// The phone waits this long after its Pair tap.
const PAIR_WINDOW: Duration = Duration::from_secs(600);

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<()> {
    let dir = link::dir();
    match std::env::args().nth(1).as_deref() {
        Some("pair") => pair_phone(&dir).await,
        Some("run") => run(&dir).await,
        Some("host") => {
            let mut paired = Paired::load(&dir).context("not paired yet: run niro-phone pair")?;
            match (std::env::args().nth(2).as_deref(), std::env::args().nth(3)) {
                (Some("add"), Some(h)) if link::parse_host(&h).is_some() => {
                    if !paired.hosts.contains(&h) {
                        paired.hosts.push(h);
                    }
                }
                (Some("remove"), Some(h)) => paired.hosts.retain(|x| *x != h),
                (Some("list") | None, _) => {}
                _ => bail!("usage: niro-phone host [list | add IP[:PORT] | remove IP[:PORT]]"),
            }
            paired.save(&dir)?;
            for h in &paired.hosts {
                println!("{h}");
            }
            Ok(())
        }
        Some("forget") => {
            let _ = std::fs::remove_file(dir.join("phone.json"));
            eprintln!("Forgotten. Remove this computer in the Niro phone app too.");
            Ok(())
        }
        _ => bail!("usage: niro-phone pair | run | host | forget"),
    }
}

fn computer_name() -> String {
    std::fs::read_to_string("/proc/sys/kernel/hostname").map(|s| s.trim().to_string()).unwrap_or_default()
}

async fn pair_phone(dir: &std::path::Path) -> Result<()> {
    let id = Identity::load_or_create(dir)?;
    let mut secret = [0u8; 16];
    getrandom(&mut secret)?;
    let name = computer_name();
    let url = pair::link(&secret, &id.fingerprint, &name);
    print_qr(&url)?;
    eprintln!("Install the Niro phone app (android/ in niro-control; Niro-phone.apk) on the phone,");
    eprintln!("then scan this code with its camera and tap Pair in Niro:\n{url}\n\nWaiting for the phone…");
    let deadline = Instant::now() + PAIR_WINDOW;
    while Instant::now() < deadline {
        for service in discovery::browse(SERVICE, Duration::from_secs(2)).await? {
            if let Ok(Ok(paired)) = tokio::time::timeout(Duration::from_secs(10), try_pair(&service, &id, &secret, &name)).await {
                paired.save(dir)?;
                eprintln!("Paired with {}. Start the link with: niro-phone run", paired.model);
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
            return Ok(Paired { key: pair::hex(&phone), model, hosts: vec![], last: None });
        }
    }
}

async fn run(dir: &std::path::Path) -> Result<()> {
    let mut paired = Paired::load(dir).context("not paired yet: run niro-phone pair")?;
    let key: [u8; 32] = pair::unhex(&paired.key).and_then(|k| k.try_into().ok()).context("phone.json is damaged")?;
    let id = Identity::load_or_create(dir)?;
    let want = format!("niro-{}", &paired.key[..16]);
    let mut stdin = BufReader::new(tokio::io::stdin()).lines();
    let mut stdout = tokio::io::stdout();
    loop {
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
                    let here = format!("{addr}:{port}");
                    if paired.last.as_ref() != Some(&here) {
                        paired.last = Some(here);
                        let _ = paired.save(dir);
                    }
                    let why = session(tls, &mut stdin, &mut stdout).await;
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
}

/// One connection: phone → stdout, stdin → phone, until either ends. Always returns why it ended.
async fn session<S: tokio::io::AsyncRead + tokio::io::AsyncWrite>(
    tls: S,
    stdin: &mut tokio::io::Lines<BufReader<tokio::io::Stdin>>,
    stdout: &mut tokio::io::Stdout,
) -> anyhow::Error {
    let (mut rd, mut wr) = tokio::io::split(tls);
    let mut reader = frame::Reader::default();
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        tokio::select! {
            n = rd.read(&mut buf) => {
                let n = match n { Ok(0) => return anyhow::anyhow!("the phone closed the link"), Ok(n) => n, Err(e) => return e.into() };
                let frames = match reader.push(&buf[..n]) { Ok(f) => f, Err(e) => return e };
                for f in frames {
                    // shortcut: file pieces (kind 1) are dropped; transfers come with the daemon integration.
                    if let Frame::Message(m) = f && let Err(e) = line(stdout, &m).await { return e }
                }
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

async fn line(out: &mut tokio::io::Stdout, v: &Value) -> Result<()> {
    let mut s = serde_json::to_vec(v)?;
    s.push(b'\n');
    out.write_all(&s).await?;
    out.flush().await?;
    Ok(())
}

fn getrandom(buf: &mut [u8]) -> Result<()> {
    rustls::crypto::ring::default_provider().secure_random.fill(buf).map_err(|_| anyhow::anyhow!("no randomness"))
}

/// The code in the terminal, two modules a character, with a quiet zone.
fn print_qr(url: &str) -> Result<()> {
    let code = qrcode::QrCode::new(url.as_bytes())?;
    let w = code.width() as i32;
    let dark = |x: i32, y: i32| x >= 0 && y >= 0 && x < w && y < w && code[(x as usize, y as usize)] == qrcode::Color::Dark;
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
