# niro-relay

Lets a paired phone reach its computer from another network (mobile data, someone else's Wi-Fi)
without a VPN app. It runs on a server both can reach. While no computer is connected, the Niro phone
app waits there in its room on one quiet connection. When `niro-phone` doesn't find the phone nearby,
it asks the relay for that room, and the relay joins the two connections.

What passes is the phone and computer's own TLS 1.3, both keys pinned, exactly as on the local network.
The relay cannot read or change it. It sees only the addresses, when each side is online and how much
passes. Its token keeps other people from using the relay. The token is never sent: the relay asks with random
characters, and each side answers with an HMAC-SHA256 made with the token, so what someone captures on the way is
of no use later. Programs older than this sent the token itself. The relay still takes that, so that phones and
computers can be updated one at a time: update the relay first, then the computers and phones, then change the token.

**Change the token when a phone is lost, or is no longer yours.** The owner's phones know the token and the room of
this computer's screen, and forgetting a phone (or `niro-phone owner off`) does not take them back. With them,
someone can reach this computer's remote desktop, where only its own user name and password stop them. Change it in
`/etc/niro-relay.env`, restart niro-relay, then on the computer:

```sh
niro-phone relay set SERVER_IP:47822 NEW_TOKEN
```

The other phones hear the new token the next time they link nearby.

On the phone it is kept light. There is no relay connection while a computer is connected (at home,
over Wi-Fi). Otherwise there is one connection, on which the phone only reads; the relay pings it every
4 minutes so mobile networks keep it. Failures back off up to 10 minutes.

Pairing stays on the local network (the QR code, or a USB cable). Mirroring a phone's screen still needs
adb, so it does not go through the relay. A computer's screen does, below.

## Install on a server

The relay builds as one static program, which runs on any x86-64 Linux:

```sh
rustup target add x86_64-unknown-linux-musl
cargo build --release -p niro-relay --target x86_64-unknown-linux-musl
scp target/x86_64-unknown-linux-musl/release/niro-relay root@SERVER:/usr/local/bin/
scp crates/niro-relay/niro-relay.service root@SERVER:/etc/systemd/system/
ssh root@SERVER
  umask 077; echo "NIRO_RELAY_TOKEN=$(head -c 24 /dev/urandom | base64 | tr '+/' '-_')" > /etc/niro-relay.env
  systemctl daemon-reload && systemctl enable --now niro-relay
  ufw allow 47822/tcp comment niro-relay   # and the provider's firewall, if it has one
```

Then, on the computer:

```sh
niro-phone relay set SERVER_IP:47822 TOKEN   # the token from /etc/niro-relay.env
```

Each phone gets the relay the next time it links nearby, and waits there from then on whenever no
computer is connected. `niro-phone relay off` takes it back: the next link tells the phone to stop waiting.
Use the server's own address, not a name behind a web proxy (Cloudflare's passes only web traffic).

## A computer's screen, on a phone or another computer

The relay also passes a computer's remote desktop: GNOME's (Settings → System → Remote Desktop →
Desktop Sharing, RDP on port 3389), Windows' RDP, or macOS's screen sharing (VNC, port 5900).

On a Niro computer, once a relay is set:

```sh
niro-phone screen on     # [PORT], 3389 by default; `niro-phone screen off` stops it
```

`niro-screen.service` then keeps the remote desktop waiting at the relay, in a room made from this
computer's key. Each phone hears of it the next time it links, and the Niro Control app shows **Screen** beside
the computer: it opens Windows App (Microsoft's remote desktop app) at 127.0.0.1:13389 on the phone.
The app passes that port straight to the computer while the two are on the same network, and through
the relay otherwise. Sign in with the remote desktop's own user name and password.

From another computer, on any system, `niro-relay open` does the same. `niro-phone screen on` prints
the line to run there:

```sh
NIRO_RELAY=SERVER_IP:47822 NIRO_RELAY_TOKEN=TOKEN niro-relay open ROOM 127.0.0.1:13389
```

Then point the remote desktop client (Remmina, Windows' Remote Desktop Connection, Windows App) at
127.0.0.1:13389. To share a computer without Niro, `niro-relay share ROOM 127.0.0.1:3389` with the same
two variables, and any 32 hex characters as the room.

A remote desktop is only as private as its own protocol: RDP has TLS and a password, plain VNC has
neither. The relay's token keeps strangers out of the relay, not out of the desktop. Every frame passes
through the server, so watch its monthly traffic allowance. A pair silent for 15 minutes is parted: the
client reconnects.
