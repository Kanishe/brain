#!/bin/sh
# Install (or replace) the crontab block that runs brain-sync.sh every 15 minutes (Linux server).
# usage: BRAIN_REMOTE=brainhub:brain [BRAIN_ROOT=~/brain] [BRAIN_SYNC_MINUTES=7,22,37,52] [BRAIN_SYNC_CHOWN=uid:gid] install-cron.sh [--print]
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
: "${BRAIN_REMOTE:?set BRAIN_REMOTE, for example brainhub:brain}"
ROOT="${BRAIN_ROOT:-$HOME/brain}"
STATE="${BRAIN_SYNC_STATE:-$HOME/.cache/brain-sync}"
COMPARE="${BRAIN_SYNC_COMPARE:-size,modtime}"
EXTRA="${BRAIN_SYNC_EXTRA:-}"
MINUTES="${BRAIN_SYNC_MINUTES:-7,22,37,52}"
CRONTAB="${CRONTAB:-crontab}"
BEGIN='# >>> brain-sync (managed by sync/install-cron.sh) >>>'
END='# <<< brain-sync <<<'

for v in "$BRAIN_REMOTE" "$ROOT" "$STATE" "$COMPARE" "$EXTRA" "$MINUTES" "${RCLONE_PASSWORD_COMMAND:-}" "${BRAIN_SYNC_CHOWN:-}"; do
  case "$v" in *%*) echo "a value contains '%', which cron treats as a newline: $v" >&2; exit 1 ;; esac
done

# single-quote a value for the shell that cron starts
q() { printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"; }

pwenv=""
if [ -n "${RCLONE_PASSWORD_COMMAND:-}" ]; then pwenv=" RCLONE_PASSWORD_COMMAND=$(q "$RCLONE_PASSWORD_COMMAND")"; fi
if [ -n "${BRAIN_SYNC_CHOWN:-}" ]; then pwenv="$pwenv BRAIN_SYNC_CHOWN=$(q "$BRAIN_SYNC_CHOWN")"; fi
mkdir -p "$STATE"
block="$BEGIN
$MINUTES * * * * flock -n $(q "$STATE/lock") env PATH=/usr/local/bin:/usr/bin:/bin BRAIN_ROOT=$(q "$ROOT") BRAIN_REMOTE=$(q "$BRAIN_REMOTE") BRAIN_SYNC_COMPARE=$(q "$COMPARE") BRAIN_SYNC_EXTRA=$(q "$EXTRA") BRAIN_SYNC_STATE=$(q "$STATE")$pwenv $(q "$HERE/brain-sync.sh") >> $(q "$STATE/cron.log") 2>&1
$END"

if [ "${1:-}" = "--print" ]; then printf '%s\n' "$block"; exit 0; fi

command -v flock >/dev/null 2>&1 || { echo "flock not found (apt install util-linux)" >&2; exit 1; }
command -v "$CRONTAB" >/dev/null 2>&1 || { echo "crontab not found (apt install cron)" >&2; exit 1; }
current="$("$CRONTAB" -l 2>/dev/null || true)"
kept="$(printf '%s\n' "$current" | awk -v b="$BEGIN" -v e="$END" '$0==b{skip=1} !skip{print} $0==e{skip=0}')"
{ [ -z "$kept" ] || printf '%s\n' "$kept"; printf '%s\n' "$block"; } | "$CRONTAB" -
echo "installed: every 15 minutes at minutes $MINUTES, log: $STATE/cron.log"
