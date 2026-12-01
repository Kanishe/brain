#!/bin/sh
# Probe a rclone remote for what `rclone bisync` needs: does it keep modtimes and expose hashes?
# Works in a throwaway folder on the remote and removes it afterwards.
# usage: sync/probe-remote.sh <remote:path>
set -eu
R="${1:?usage: probe-remote.sh remote:path}"
RC="${RCLONE:-rclone}"
D="$R/brain-probe-$(date +%s)"
T="$(mktemp -d)"
cleanup() { rm -rf "$T"; "$RC" purge "$D" >/dev/null 2>&1 || true; }
trap cleanup EXIT

printf 'aaaa' > "$T/f.txt"
touch -t 202001021200 "$T/f.txt"
"$RC" copy "$T" "$D"
# One line, so the greps below do not depend on how lsjson pretty-prints.
json="$("$RC" lsjson --hash "$D" | tr -d '\n')"

if printf '%s' "$json" | grep -q '"ModTime":"2020-01-0[123]'; then mt=yes; else mt=no; fi
hashes="$(printf '%s' "$json" | sed -n 's/.*"Hashes":{\([^}]*\)}.*/\1/p' | sed 's/"\([^"]*\)":"[^"]*"/\1/g; s/,/ /g')"
[ -n "$hashes" ] || hashes=none

echo "modtime: $mt"
echo "hashes: $hashes"
if [ "$mt" = yes ]; then
  echo "recommend: BRAIN_SYNC_COMPARE=size,modtime"
else
  echo "recommend: BRAIN_SYNC_COMPARE=size,checksum BRAIN_SYNC_EXTRA=--download-hash"
fi
