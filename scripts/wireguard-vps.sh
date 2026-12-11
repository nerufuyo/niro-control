#!/usr/bin/env bash
# Run as root ON THE VPS: a WireGuard hub so the computer and the phones reach each other from any network
# (Niro mirrors a phone over adb at its 10.77.x address). Usage:
#   sudo ./wireguard-vps.sh VPS_PUBLIC_HOST computer redmi12 poco
# Writes /root/niro-wg/<peer>.conf for each peer (import it in the WireGuard app or `wg-quick up`) and
# prints a QR code for each, to scan from the phone. Run again with the same peers to print them again.
set -euo pipefail

host=${1:?usage: $0 VPS_PUBLIC_HOST peer...}; shift
[ $# -gt 0 ] || { echo "name at least one peer"; exit 1; }
[ "$(id -u)" = 0 ] || { echo "run as root"; exit 1; }
port=51820 net=10.77.0 dir=/root/niro-wg
install -d -m 700 "$dir" /etc/wireguard

if ! command -v wg >/dev/null; then
  if command -v apt-get >/dev/null; then apt-get install -y wireguard qrencode
  else dnf install -y wireguard-tools qrencode; fi
fi

umask 077
[ -f /etc/wireguard/wg0.key ] || wg genkey > /etc/wireguard/wg0.key
server_pub=$(wg pubkey < /etc/wireguard/wg0.key)
conf=$(mktemp)
cat > "$conf" <<EOF
[Interface]
Address = $net.1/24
ListenPort = $port
PrivateKey = $(cat /etc/wireguard/wg0.key)
EOF

n=1
for peer in "$@"; do
  n=$((n + 1))
  [ -f "$dir/$peer.key" ] || wg genkey > "$dir/$peer.key"
  cat >> "$conf" <<EOF

[Peer]
# $peer
PublicKey = $(wg pubkey < "$dir/$peer.key")
AllowedIPs = $net.$n/32
EOF
  # Only the 10.77 network goes through the VPN: the rest of the phone's traffic stays as it is.
  cat > "$dir/$peer.conf" <<EOF
[Interface]
PrivateKey = $(cat "$dir/$peer.key")
Address = $net.$n/32

[Peer]
PublicKey = $server_pub
Endpoint = $host:$port
AllowedIPs = $net.0/24
PersistentKeepalive = 25
EOF
  echo "== $peer: $net.$n ($dir/$peer.conf)"
  command -v qrencode >/dev/null && qrencode -t ansiutf8 < "$dir/$peer.conf"
done

install -m 600 "$conf" /etc/wireguard/wg0.conf; rm -f "$conf"
echo 'net.ipv4.ip_forward=1' > /etc/sysctl.d/99-niro-wg.conf; sysctl -q --system
systemctl enable wg-quick@wg0 >/dev/null
systemctl restart wg-quick@wg0
echo "Done. Open UDP $port in the VPS firewall and in the provider's panel, if they block it."
