#!/bin/sh
# Runs the GJS tests against a throw-away settings backend (nothing touches the real settings).
set -e
cd "$(dirname "$0")/../.."
trap '' XFSZ   # a test stands in for a full disk with a file size limit: the write must fail, not end gjs
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
for d in control shell/island/schemas shell/dock/schemas shell/blur/schemas shell/corners/schemas shell/tile/schemas shell/emoji/schemas; do
  for f in $d/*.gschema.xml; do cp "$f" "$T/"; done
done
glib-compile-schemas "$T"
# every suite runs, so a failure does not hide the ones after it
rc=0
GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" gjs -m tests/gjs/blurPipeline.test.js || rc=1
gjs -m tests/gjs/slimeDraw.test.js || rc=1
# these two make their own scratch HOME; they need the island's build
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus gjs -m tests/island/downloads.gjs.js || rc=1
gjs -m tests/island/format.gjs.js || rc=1
GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/controlUi.test.js || rc=1
GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/profiles.test.js || rc=1
GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/appearance.test.js || rc=1
# no shell on the bus: the real session's extension (if it runs) must not answer
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/tileBackend.test.js || rc=1
# no shell on the bus: the real session's extension (if it runs) must not answer
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/tilingPage.test.js || rc=1
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/appearanceStudio.test.js || rc=1
# Flow: the backend against a stand-in daemon on a private bus the test starts itself; the page against a fake backend (no real session bus)
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus gjs -m tests/gjs/flowBackend.test.js || rc=1
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/flowPage.test.js || rc=1
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/hubPage.test.js || rc=1
DEEPSEEK_API_KEY= GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/aiConnections.test.js || rc=1
# Backup & Restore (fake backend and pickers; the real Gio backend on the throw-away schemas)
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/backupPage.test.js || rc=1
# Permissions and Connectivity (stand-in Search on a private bus the test starts itself; the pages against fake backends)
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" NIRO_SCHEMA_DIR="$T" gjs -m tests/gjs/permissionsPage.test.js || rc=1
# Niro Snip: Copy, Save and Copy & close in a real editor window (no session bus: the clipboard is the display's)
DBUS_SESSION_BUS_ADDRESS=unix:path=/nonexistent-niro-test-bus GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR="$T" gjs -m tests/gjs/snipCopy.test.js || rc=1
exit $rc
