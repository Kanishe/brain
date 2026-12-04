#!/usr/bin/env bash
# Scenario tests for sync/brain-sync.sh using two local directories as "Macs".
# The hub is a local directory by default; set BRAIN_TEST_HUB=remote:folder to run the same
# scenarios against a real rclone remote (the folder is purged at the end).
# Needs rclone on PATH; run on the host Mac.
set -uo pipefail
cd "$(dirname "$0")/.."
command -v rclone >/dev/null || { echo "rclone not found; run this on the Mac host" >&2; exit 2; }
SYNC="$PWD/sync/brain-sync.sh"
T="$(mktemp -d)"
HUB="${BRAIN_TEST_HUB:-$T/hub}"; A="$T/a"; B="$T/b"; mkdir -p "$A" "$B"
case "$HUB" in "$T"/*) mkdir -p "$HUB" ;; *) rclone purge "$HUB" >/dev/null 2>&1 || true; rclone mkdir "$HUB" ;; esac
trap 'rm -rf "$T"; case "$HUB" in "$T"/*) ;; *) rclone purge "$HUB" >/dev/null 2>&1 || true; rclone purge "${HUB%/}-trash" >/dev/null 2>&1 || true ;; esac' EXIT
hub_has() { rclone lsf "$HUB/$1" >/dev/null 2>&1; }
pass=0; fail=0
check() { if eval "$2"; then pass=$((pass+1)); echo "ok   $1"; else fail=$((fail+1)); echo "FAIL $1"; fi; }
run_a() { BRAIN_ROOT="$A" BRAIN_REMOTE="$HUB" BRAIN_SYNC_STATE="$T/state-a" "$SYNC" "$@" >"$T/out-a" 2>&1; }
run_b() { BRAIN_ROOT="$B" BRAIN_REMOTE="$HUB" BRAIN_SYNC_STATE="$T/state-b" "$SYNC" "$@" >"$T/out-b" 2>&1; }

# --- seed: Mac A has notes plus files that must never sync
mkdir -p "$A/work" "$A/.obsidian/plugins/remotely-save" "$A/.claude"
printf 'area: work\n' > "$A/work/.brain.yml"
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do printf 'note %s\n' "$i" > "$A/work/n$i.md"; done
: > "$A/.DS_Store"; printf '{}' > "$A/.obsidian/workspace.json"
printf 'secret-ish' > "$A/.obsidian/plugins/remotely-save/data.json"
printf '{}' > "$A/_remotely-save-metadata-on-remote.json"; printf 'x' > "$A/.claude/x"

run_a --resync --dry-run; rc=$?
check "resync-dry-run-copies-nothing" '[ $rc -eq 0 ] && ! hub_has work/n1.md && [ ! -e "$A/.sync-status" ]'
run_a --resync; check "resync-a" '[ $? -eq 0 ]'
run_b --resync; check "resync-b" '[ $? -eq 0 ]'
check "manifest-synced" 'hub_has work/.brain.yml && [ -f "$B/work/.brain.yml" ]'
check "notes-reach-b" '[ -f "$B/work/n20.md" ]'
check "excluded" '! hub_has .DS_Store && ! hub_has .obsidian/workspace.json && ! hub_has .obsidian/plugins/remotely-save && ! hub_has _remotely-save-metadata-on-remote.json && ! hub_has .claude'
check "status-local-only" '[ -s "$A/.sync-status" ] && ! hub_has .sync-status'

# --- new file propagates
printf 'fresh\n' > "$A/work/new.md"; run_a; run_b
check "propagate" '[ "$(cat "$B/work/new.md" 2>/dev/null)" = fresh ]'

# --- same-size edit is noticed (needs a later modtime)
printf 'aaaa' > "$A/work/same.md"; run_a; run_b; sleep 2
printf 'bbbb' > "$A/work/same.md"; run_a; run_b
check "same-size-edit" '[ "$(cat "$B/work/same.md")" = bbbb ]'

# --- conflict keeps both versions
sleep 2; printf 'from-a\n' > "$A/work/n1.md"; printf 'from-b\n' > "$B/work/n1.md"
run_a; run_b
check "conflict-keeps-both" 'cat "$B"/work/n1.md* | grep -q from-a && cat "$B"/work/n1.md* | grep -q from-b'

# --- offline hub: non-zero exit and status file untouched
before="$(cat "$A/.sync-status")"; sleep 1
BRAIN_ROOT="$A" BRAIN_REMOTE="$T/no-such-hub-dir" BRAIN_SYNC_STATE="$T/state-a" "$SYNC" >"$T/out-off" 2>&1; rc=$?
check "offline" '[ $rc -ne 0 ] && [ "$(cat "$A/.sync-status")" = "$before" ]'

# --- filters edited between runs: refuse, do not resync by itself
cp sync/filters.txt "$T/filters-changed.txt"; echo '- *.bak' >> "$T/filters-changed.txt"
BRAIN_ROOT="$A" BRAIN_REMOTE="$HUB" BRAIN_SYNC_STATE="$T/state-a" BRAIN_SYNC_FILTERS="$T/filters-changed.txt" "$SYNC" >"$T/out-f" 2>&1; rc=$?
check "filters-changed" '[ $rc -ne 0 ]'

# --- mass deletion on A is refused, hub keeps the files
rm -f "$A"/work/n*.md
run_a; rc=$?
check "max-delete" '[ $rc -ne 0 ] && hub_has work/n20.md'
run_a --resync >/dev/null 2>&1   # restore from the hub

# --- Cyrillic name in NFD form: exactly one file after round trips
nfd="$(printf '\xd0\xb8\xcc\x86').md"
printf 'cyr\n' > "$A/work/$nfd"; run_a; run_b; run_a
count="$(rclone lsf "$HUB/work" | python3 -I -c 'import sys,unicodedata as u; print(sum(1 for l in sys.stdin if u.normalize("NFC", l.strip())=="й.md"))')"
check "unicode" '[ "$count" -eq 1 ]'

echo "passed=$pass failed=$fail"; [ "$fail" -eq 0 ]
