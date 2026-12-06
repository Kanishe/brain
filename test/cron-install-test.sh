#!/usr/bin/env bash
# Tests sync/install-cron.sh and uninstall-cron.sh with a fake crontab command (no cron needed).
set -uo pipefail
cd "$(dirname "$0")/.."
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
STORE="$T/crontab.txt"
cat > "$T/crontab" <<EOF
#!/bin/sh
case "\${1:-}" in
  -l) [ -f "$STORE" ] || { echo "no crontab for test" >&2; exit 1; }; cat "$STORE" ;;
  -)  cat > "$STORE" ;;
  *)  exit 2 ;;
esac
EOF
chmod +x "$T/crontab"
export CRONTAB="$T/crontab"
INSTALL="$PWD/sync/install-cron.sh"; UNINSTALL="$PWD/sync/uninstall-cron.sh"
pass=0; fail=0
check() { if eval "$2"; then pass=$((pass+1)); echo "ok   $1"; else fail=$((fail+1)); echo "FAIL $1"; fi; }
blocks() { grep -c '^# >>> brain-sync' "$STORE" 2>/dev/null || true; }

rm -f "$STORE"
check "print writes nothing" '[ "$(BRAIN_REMOTE=hub:x "$INSTALL" --print | grep -c "brain-sync.sh")" = 1 ] && [ ! -f "$STORE" ]'
check "empty crontab: install works" 'BRAIN_REMOTE=hub:x "$INSTALL" >/dev/null && [ "$(blocks)" = 1 ]'
check "schedule and flock" 'grep -q "^7,22,37,52 \* \* \* \* flock -n " "$STORE"'
check "remote and script path" 'grep -q "BRAIN_REMOTE=.hub:x." "$STORE" && grep -q "$PWD/sync/brain-sync.sh" "$STORE"'
check "replace, not duplicate" 'BRAIN_REMOTE=hub:y BRAIN_SYNC_MINUTES=1,31 "$INSTALL" >/dev/null && [ "$(blocks)" = 1 ] && grep -q "^1,31 " "$STORE" && ! grep -q "hub:x" "$STORE"'
printf '0 3 * * * /usr/bin/backup\n' > "$T/foreign"; cat "$STORE" >> "$T/foreign"; cp "$T/foreign" "$STORE"
check "keeps foreign lines on reinstall" 'BRAIN_REMOTE=hub:z "$INSTALL" >/dev/null && grep -q "^0 3 \* \* \* /usr/bin/backup" "$STORE" && [ "$(blocks)" = 1 ]'
check "quoting" 'BRAIN_REMOTE=hub:z BRAIN_ROOT="/srv/my brain'"'"'s" "$INSTALL" >/dev/null && grep -q "BRAIN_ROOT=./srv/my brain.\\\\..s." "$STORE"'
check "chown owner is passed through" 'BRAIN_REMOTE=hub:z BRAIN_SYNC_CHOWN=10000:10000 "$INSTALL" >/dev/null && grep -q "BRAIN_SYNC_CHOWN=.10000:10000." "$STORE"'
check "percent is refused" '! BRAIN_REMOTE=hub:z BRAIN_ROOT="/srv/50%" "$INSTALL" >/dev/null 2>&1'
check "missing remote is refused" '! env -u BRAIN_REMOTE "$INSTALL" >/dev/null 2>&1'
mkdir "$T/nobin"; for c in sh cat grep awk sed printf dirname env mkdir; do p="$(command -v $c)"; [ -n "$p" ] && ln -sf "$p" "$T/nobin/$c"; done
check "no flock" '! PATH="$T/nobin" BRAIN_REMOTE=hub:z "$INSTALL" >/dev/null 2>&1'
check "uninstall keeps foreign, removes block" '"$UNINSTALL" >/dev/null && [ "$(blocks)" = 0 ] && grep -q "/usr/bin/backup" "$STORE"'
check "uninstall without crontab is fine" 'rm -f "$STORE"; "$UNINSTALL" >/dev/null'

echo "$pass passed, $fail failed"
[ "$fail" = 0 ]
