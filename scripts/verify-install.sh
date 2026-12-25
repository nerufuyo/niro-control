#!/bin/sh
# Package integrity: every file the installed niro-control package owns exists and matches its recorded md5; the installed
# extension code is identical to the freshly built code. Exit 1 on any mismatch.
set -u
fail=0
if command -v rpm >/dev/null 2>&1 && rpm -q niro-control >/dev/null 2>&1; then rpm -V niro-control || fail=1; else dpkg -V niro-control || fail=1; fi
root=$(cd "$(dirname "$0")/.." && pwd)
# Every built file, in the folders below too; a part that is not built is a failure, not a pass.
for part in search/build island/build dock/dist; do
  b="$root/shell/$part"; d="/usr/share/gnome-shell/extensions/${part%/*}@niro.local"
  [ -d "$b" ] || { echo "not built: $b"; fail=1; continue; }
  for f in $(cd "$b" && find . -name '*.js'); do cmp -s "$b/$f" "$d/$f" || { echo "differs from build: $d/${f#./}"; fail=1; }; done
done
for p in "$root"/control/profiles/*.json; do cmp -s "$p" "/usr/share/niro-control/profiles/$(basename "$p")" || { echo "profile differs: $p"; fail=1; }; done
cmp -s "$root/target/release/island-daemon" /usr/bin/island-daemon || { echo "island-daemon differs from target/release"; fail=1; }
[ $fail = 0 ] && echo "install matches build: ok"
exit $fail
