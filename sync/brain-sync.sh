#!/bin/sh
# Two-way sync of the vault with a rclone remote (the hub). Runs on the host Mac.
# usage: brain-sync.sh [--resync|--dry-run]
set -eu

BRAIN_ROOT="${BRAIN_ROOT:-$HOME/brain}"
: "${BRAIN_REMOTE:?set BRAIN_REMOTE, for example brainhub:brain}"
COMPARE="${BRAIN_SYNC_COMPARE:-size,modtime}"
EXTRA="${BRAIN_SYNC_EXTRA:-}"
MAX_DELETE="${BRAIN_SYNC_MAX_DELETE:-25}"
STATE="${BRAIN_SYNC_STATE:-$HOME/.cache/brain-sync}"
HERE="$(cd "$(dirname "$0")" && pwd)"
FILTERS="${BRAIN_SYNC_FILTERS:-$HERE/filters.txt}"
RCLONE="${RCLONE:-rclone}"
# Optional owner (for example 10000:10000) for the vault after a real run: needed when rclone runs as
# root but the agent that reads and writes the vault runs as another uid (Hermes in Docker).
CHOWN="${BRAIN_SYNC_CHOWN:-}"

resync=0
dry=0
for a in "$@"; do
  case "$a" in
    --resync) resync=1 ;;
    --dry-run) dry=1 ;;
    *) echo "usage: $0 [--resync|--dry-run]" >&2; exit 64 ;;
  esac
done

mkdir -p "$STATE/work" "$STATE/backup"
stamp="$(date +%Y%m%dT%H%M%S)"
remote="${BRAIN_REMOTE%/}"

# --check-access needs the RCLONE_TEST marker on both sides, even for --resync. Seed it on both
# sides, but only in the explicit --resync mode (a human action): a normal run must fail when the
# marker is missing, because that means the wrong or an empty folder is mounted.
if [ "$resync" = 1 ]; then
  [ -f "$BRAIN_ROOT/RCLONE_TEST" ] || : > "$BRAIN_ROOT/RCLONE_TEST"
  # touch only when absent: some servers (Mail.ru WebDAV) cannot set the modtime of an existing file.
  "$RCLONE" lsf "$remote/RCLONE_TEST" >/dev/null 2>&1 || "$RCLONE" touch "$remote/RCLONE_TEST"
fi

# EXTRA is intentionally unquoted: it holds zero or more flags.
# shellcheck disable=SC2086
set -- bisync "$BRAIN_ROOT" "$remote" \
  --workdir "$STATE/work" \
  --filters-file "$FILTERS" \
  --compare "$COMPARE" \
  --conflict-resolve newer --conflict-loser num \
  --max-delete "$MAX_DELETE" \
  --check-access --resilient --recover \
  --backup-dir1 "$STATE/backup/$stamp" \
  --backup-dir2 "$remote-trash/$stamp" \
  --create-empty-src-dirs \
  --local-unicode-normalization \
  --checkers 2 --transfers 2 --tpslimit 2 $EXTRA
if [ "$resync" = 1 ]; then set -- "$@" --resync; fi
if [ "$dry" = 1 ]; then set -- "$@" --dry-run; fi

log="$STATE/sync.log"
if "$RCLONE" "$@" >>"$log" 2>&1; then
  if [ "$dry" != 1 ]; then
    printf '%s ok\n' "$(date +%Y-%m-%dT%H:%M:%S%z)" > "$BRAIN_ROOT/.sync-status"
    if [ -n "$CHOWN" ]; then
      chown -R "$CHOWN" "$BRAIN_ROOT" || echo "warning: chown failed for $BRAIN_ROOT" >&2
    fi
  fi
else
  rc=$?
  tail -n 20 "$log" >&2
  exit "$rc"
fi
