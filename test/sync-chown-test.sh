#!/usr/bin/env bash
# brain-sync.sh with BRAIN_SYNC_CHOWN: the vault is chowned after a successful real run only.
# Uses a stub rclone and a recording chown, so it needs neither rclone nor root.
set -uo pipefail
cd "$(dirname "$0")/.."
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
mkdir -p "$T/bin" "$T/vault"
printf '#!/bin/sh\nexit "${STUB_RC:-0}"\n' > "$T/bin/rclone"
printf '#!/bin/sh\necho "$@" >> "%s/chown.log"\nexit "${FAKE_CHOWN_RC:-0}"\n' "$T" > "$T/bin/chown"
chmod +x "$T/bin/rclone" "$T/bin/chown"
SYNC="$PWD/sync/brain-sync.sh"
pass=0; fail=0
check() { if eval "$2"; then pass=$((pass+1)); echo "ok   $1"; else fail=$((fail+1)); echo "FAIL $1"; fi; }
run() { : > "$T/chown.log"; PATH="$T/bin:$PATH" BRAIN_ROOT="$T/vault" BRAIN_REMOTE=hub:x BRAIN_SYNC_STATE="$T/state" "$@"; }

check "no BRAIN_SYNC_CHOWN: no chown" 'run "$SYNC" >/dev/null 2>&1 && [ ! -s "$T/chown.log" ]'
check "chown after a successful run" 'run env BRAIN_SYNC_CHOWN=10000:10000 "$SYNC" >/dev/null 2>&1 && grep -qx -- "-R 10000:10000 $T/vault" "$T/chown.log"'
check "chown after a real --resync" 'run env BRAIN_SYNC_CHOWN=10000:10000 "$SYNC" --resync >/dev/null 2>&1 && [ -s "$T/chown.log" ]'
check "no chown on --dry-run" 'run env BRAIN_SYNC_CHOWN=10000:10000 "$SYNC" --dry-run >/dev/null 2>&1 && [ ! -s "$T/chown.log" ]'
check "no chown when rclone fails, exit code kept" '! run env STUB_RC=3 BRAIN_SYNC_CHOWN=10000:10000 "$SYNC" >/dev/null 2>&1 && [ ! -s "$T/chown.log" ]'
check "a failing chown does not fail the sync" 'run env FAKE_CHOWN_RC=1 BRAIN_SYNC_CHOWN=10000:10000 "$SYNC" >/dev/null 2>"$T/err" && grep -q "chown failed" "$T/err"'

echo "$pass passed, $fail failed"
[ "$fail" = 0 ]
