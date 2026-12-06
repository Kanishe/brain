#!/bin/sh
# Remove the crontab block installed by install-cron.sh; other lines stay.
set -eu
CRONTAB="${CRONTAB:-crontab}"
BEGIN='# >>> brain-sync (managed by sync/install-cron.sh) >>>'
END='# <<< brain-sync <<<'
current="$("$CRONTAB" -l 2>/dev/null || true)"
kept="$(printf '%s\n' "$current" | awk -v b="$BEGIN" -v e="$END" '$0==b{skip=1} !skip{print} $0==e{skip=0}')"
if [ -n "$kept" ]; then printf '%s\n' "$kept" | "$CRONTAB" -; else printf '' | "$CRONTAB" -; fi
echo "removed brain-sync from crontab"
