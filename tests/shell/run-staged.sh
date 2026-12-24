#!/bin/bash
# The shell tests against this checkout, no installed package needed: stages it, then runs each tests/shell/*.sh with the
# stage first in XDG_DATA_DIRS. Needs a built daemon (cargo build --release -p island-daemon).
set -u
cd "$(dirname "$0")/../.."
P=$(tests/shell/stage.sh) || exit 1
# The headless shells must not touch the real session's state: the session restore of the island would read the real snapshot, start those apps in the
# test shell and write its own snapshot over it.
STATE=$(mktemp -d); trap 'rm -rf "$P" "$STATE"' EXIT
export XDG_STATE_HOME="$STATE" NIRO_RESTORE_MARKER="$STATE/restored"
# Nor may they write the real user data (Search's audit log in ~/.local/share/niro-control, snips, the island's clipboard history), or load the extensions
# installed in ~/.local/share/gnome-shell instead of the staged ones: XDG_DATA_HOME is a scratch folder (the staged tree is found through XDG_DATA_DIRS).
mkdir -p "$STATE/data"; export XDG_DATA_HOME="$STATE/data" NIRO_TEST_ISOLATED=1
# The headless shell writes gnome-shell-disable-extensions into its runtime dir, and in the real one a later crash of the real shell would switch off every extension.
mkdir -m 700 "$STATE/run"; export XDG_RUNTIME_DIR="$STATE/run"
# Nor may their daemon link the phones paired for real (~/.config/niro-control/phone) and show their notifications.
mkdir -p "$STATE/config"; export XDG_CONFIG_HOME="$STATE/config"
# Nor read the real AI accounts: these point past an empty HOME, and a picture would show their real usage.
unset CODEX_HOME CLAUDE_CONFIG_DIR DEEPSEEK_API_KEY
export PATH="$P/bin:$PATH"
export NIRO_BUILTIN_DIR="$P/share/niro-control/profiles"
export NIRO_EXT_ROOT="$P/share/gnome-shell/extensions" XDG_DATA_DIRS="$P/share:${XDG_DATA_DIRS:-/usr/local/share:/usr/share}"
export LC_ALL=C.UTF-8 LANGUAGE=C   # the tests grep English output
export GSETTINGS_BACKEND=memory   # the extensions are enabled by the test; the real dconf is never written
export DAEMON="${DAEMON:-$PWD/target/release/island-daemon}"
rc=0; for t in "${@:-gtk3Probe niroSync appearance headless tile tile-glide controls}"; do for n in $t; do echo "=== $n"; tests/shell/$n.sh || rc=1; done; done
exit $rc
