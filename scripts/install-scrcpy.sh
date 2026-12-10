#!/bin/bash
# Installs scrcpy (github.com/Genymobile/scrcpy, Apache-2.0) for this user: the Niro Devices page shows phones' screens with it, and Fedora has no
# package of it. The official build, checked against the checksum here, in ~/.local/share/niro-control/scrcpy. To remove it, delete that folder.
set -euo pipefail
VERSION=5.0.1
SHA256=9f969d30cc574816077edecda65719c1c70b0aee1df1ba5fa00779ac07b8fd6e   # of the x86_64 build, from the release's SHA256SUMS.txt
DEST="${XDG_DATA_HOME:-$HOME/.local/share}/niro-control/scrcpy"
if command -v scrcpy >/dev/null; then echo "scrcpy is installed already: $(command -v scrcpy)"; exit 0; fi
[ "$(uname -m)" = x86_64 ] || { echo "no official build for $(uname -m): see https://github.com/Genymobile/scrcpy/blob/master/doc/linux.md"; exit 1; }
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
curl -fL --proto '=https' --proto-redir '=https' -o "$TMP/scrcpy.tar.gz" \
  "https://github.com/Genymobile/scrcpy/releases/download/v$VERSION/scrcpy-linux-x86_64-v$VERSION.tar.gz"
echo "$SHA256  $TMP/scrcpy.tar.gz" | sha256sum -c --quiet
mkdir "$TMP/scrcpy"; tar -xzf "$TMP/scrcpy.tar.gz" --strip-components=1 --no-same-owner -C "$TMP/scrcpy"
mkdir -p "$(dirname "$DEST")"; rm -rf "$DEST"; mv "$TMP/scrcpy" "$DEST"
echo "scrcpy $VERSION is in $DEST"
