#!/bin/bash
# Builds the one package, out/niro-control_<VERSION>+git<commits>_amd64.deb, from every part of the repo.
# Run it through `make deb`. Parts: shell/{island,dock,search} (TypeScript extensions), crates/ (Rust programs behind
# the island), control/ (the control panel), data/ (units, D-Bus services, fonts, defaults), packaging/debian/.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"; cd "$ROOT"
# NIRO_STAGE_ONLY=<dir>: only lay the files out under <dir> (packaging/build-rpm.sh), no .deb. Fedora keeps fonts in /usr/share/fonts.
OUT="$ROOT/out"; W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
VER="$(cat VERSION)+git$(git rev-list --count HEAD 2>/dev/null || echo 0)"; P="$W/niro-control"
STAGE_ONLY="${NIRO_STAGE_ONLY:-}"; FONTDIR=truetype/island
if [ -n "$STAGE_ONLY" ]; then P="$STAGE_ONLY"; FONTDIR=island; fi
EXTDIR="$P/usr/share/gnome-shell/extensions"
mkdir -p "$OUT" "$P"

# --- TypeScript: the extensions and the control panel
[ -d node_modules ] || npm ci >/dev/null
npm run --silent build

# --- Island (extension: sources' assets + compiled code)
EXT="$EXTDIR/island@niro.local"; mkdir -p "$EXT"
(cd shell/island && find . -type f ! -name '*.ts' ! -name tsconfig.json ! -name gschemas.compiled ! -path './build/*' -print0 | cpio -0pdm "$EXT" 2>/dev/null)
cp -r shell/island/build/. "$EXT"/; glib-compile-schemas "$EXT/schemas"

# --- Dock
EXT="$EXTDIR/dock@niro.local"; mkdir -p "$EXT"
cp -r shell/dock/dist/. "$EXT"/; cp shell/dock/metadata.json shell/dock/stylesheet.css "$EXT"/
install -D -m 644 shell/shared/motionEngine.js "$EXT/shared/motionEngine.js"
cp -r shell/dock/schemas "$EXT"/; rm -f "$EXT"/schemas/gschemas.compiled; glib-compile-schemas "$EXT/schemas"

# --- Search
EXT="$EXTDIR/search@niro.local"
for f in shell/search/build/*.js; do install -D -m 644 "$f" "$EXT/$(basename "$f")"; done
for f in shell/shared/*.js; do install -D -m 644 "$f" "$EXT/shared/$(basename "$f")"; done
install -D -m 644 shell/search/metadata.json "$EXT/metadata.json"
install -D -m 644 shell/search/stylesheet.css "$EXT/stylesheet.css"

# --- Blur, Corners, Emoji (kept as they were, renamed), Tile (plain JS) and Emulator (TypeScript)
for pair in blur:blur corners:corners emoji:emoji tile:tile; do
  src="${pair%%:*}"; EXT="$EXTDIR/${pair##*:}@niro.local"; mkdir -p "$EXT"
  cp -r "shell/$src"/. "$EXT"/; rm -f "$EXT"/schemas/gschemas.compiled; glib-compile-schemas "$EXT/schemas"
done
# Tile imports the workspace cores from ./shared next to its extension.js
for f in windowGroups snapshot monitorManager motionEngine; do install -D -m 644 "shell/shared/$f.js" "$EXTDIR/tile@niro.local/shared/$f.js"; done
EXT="$EXTDIR/emulator@niro.local"
install -D -m 644 shell/emulator/build/extension.js "$EXT/extension.js"
install -D -m 644 shell/emulator/metadata.json "$EXT/metadata.json"

# --- The island's programs (Rust): daemon, shelf window, speech recognition
FEATURES=(); { command -v glslc >/dev/null && pkg-config --exists vulkan; } || FEATURES=(--no-default-features)
cargo build --release -p island-daemon -p island-shelf -p niro-phone -p niro-relay >&2
cargo build --release -p island-whisper "${FEATURES[@]}" >&2
for b in island-daemon island-shelf island-whisper niro-phone niro-relay; do install -D -m 755 "target/release/$b" "$P/usr/bin/$b"; done
install -D -m 755 scripts/island-charge-limit "$P/usr/bin/island-charge-limit"
install -D -m 755 scripts/island-setup-voice.sh "$P/usr/bin/island-setup-voice"
install -D -m 755 scripts/install-scrcpy.sh "$P/usr/bin/niro-install-scrcpy"
install -D -m 755 scripts/niro-doctor "$P/usr/bin/niro-doctor"
install -D -m 755 scripts/niro-record "$P/usr/bin/niro-record"
for u in org.niro.island.Daemon.service org.niro.island.ShelfWindow.service; do
  sed 's|@BINDIR@|/usr/bin|' "data/$u" | install -D -m 644 /dev/stdin "$P/usr/share/dbus-1/services/$u"
done
sed -e 's|@BINDIR@|/usr/bin|' -e 's|file://%h/.local/share/doc/island|file:///usr/share/doc/niro-control|' data/island-daemon.service \
  | install -D -m 644 /dev/stdin "$P/usr/lib/systemd/user/island-daemon.service"
sed 's|@BINDIR@|/usr/bin|' data/niro-screen.service | install -D -m 644 /dev/stdin "$P/usr/lib/systemd/user/niro-screen.service"
install -D -m 644 data/fonts/InterVariable.ttf "$P/usr/share/fonts/$FONTDIR/InterVariable.ttf"
install -D -m 644 data/fonts/Inter-LICENSE.txt "$P/usr/share/fonts/$FONTDIR/Inter-LICENSE.txt"
install -D -m 644 README.md "$P/usr/share/doc/niro-control/README.md"
# niro-phone is a port of Nearside (AGPL-3.0-or-later): its licence and notice ship with it.
install -D -m 644 crates/niro-phone/NOTICE "$P/usr/share/doc/niro-control/niro-phone/NOTICE"
install -D -m 644 android/LICENSE "$P/usr/share/doc/niro-control/niro-phone/LICENSE"

# --- The control panel, the shared schema, the defaults
for f in control/build/*.js; do install -D -m 644 "$f" "$P/usr/share/niro-control/$(basename "$f")"; done
for f in control/build/shared/*.js; do install -D -m 644 "$f" "$P/usr/share/niro-control/shared/$(basename "$f")"; done
for f in control/build/tile/*.js; do install -D -m 644 "$f" "$P/usr/share/niro-control/tile/$(basename "$f")"; done
echo "$VER" | install -D -m 644 /dev/stdin "$P/usr/share/niro-control/VERSION"
for f in control/profiles/*.json; do install -D -m 644 "$f" "$P/usr/share/niro-control/profiles/$(basename "$f")"; done
install -D -m 644 control/gtk3-probe.js "$P/usr/share/niro-control/gtk3-probe.js"
install -D -m 755 control/niro-control "$P/usr/bin/niro-control"
install -D -m 755 control/niro-tile "$P/usr/bin/niro-tile"
install -D -m 755 control/niro-plugin "$P/usr/bin/niro-plugin"
install -D -m 755 control/niro-snip "$P/usr/bin/niro-snip"
install -D -m 644 control/org.niro.Snip.desktop "$P/usr/share/applications/org.niro.Snip.desktop"
install -D -m 644 control/org.niro.Control.desktop "$P/usr/share/applications/org.niro.Control.desktop"
install -D -m 644 data/icons/hicolor/scalable/apps/org.niro.Control.svg "$P/usr/share/icons/hicolor/scalable/apps/org.niro.Control.svg"
install -D -m 644 data/icons/hicolor/symbolic/apps/org.niro.Control-symbolic.svg "$P/usr/share/icons/hicolor/symbolic/apps/org.niro.Control-symbolic.svg"
install -D -m 644 control/org.niro.control.gschema.xml "$P/usr/share/glib-2.0/schemas/org.niro.control.gschema.xml"
install -D -m 644 data/dconf/00-niro "$P/etc/dconf/db/local.d/00-niro"
# Fedora's dconf package already owns /etc/dconf/profile/user (with system-db:local), so the rpm leaves it alone.
[ -n "$STAGE_ONLY" ] || install -D -m 644 data/dconf/profile-user "$P/etc/dconf/profile/user"

# --- Package
chmod -R u=rwX,go=rX "$P/usr" "$P/etc" # copied files keep their source's modes: make them readable
find "$P/usr/bin" -type f -exec chmod 755 {} +
[ -n "$STAGE_ONLY" ] && exit 0
mkdir -p "$P/DEBIAN"
sed "s/@VERSION@/$VER/" packaging/debian/control.in > "$P/DEBIAN/control"
# what is shipped under /etc is the user's to edit: an upgrade must ask, not overwrite
(cd "$P" && find etc -type f -printf '/%p\n') > "$P/DEBIAN/conffiles"
for s in preinst prerm postrm postinst; do install -m 755 "packaging/debian/$s" "$P/DEBIAN/$s"; done
dpkg-deb --root-owner-group -Zxz -b "$P" "$OUT/niro-control_${VER}_amd64.deb" >/dev/null
echo "built $OUT/niro-control_${VER}_amd64.deb"
