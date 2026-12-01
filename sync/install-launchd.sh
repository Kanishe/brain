#!/bin/sh
# Install (or replace) the LaunchAgent that runs brain-sync.sh periodically.
# usage: BRAIN_REMOTE=brainhub:brain [BRAIN_ROOT=~/brain] [BRAIN_SYNC_COMPARE=...] [BRAIN_SYNC_EXTRA=...] install-launchd.sh
set -eu
LABEL=com.brain.sync
PLIST="$HOME/Library/LaunchAgents/$LABEL.plist"
HERE="$(cd "$(dirname "$0")" && pwd)"
: "${BRAIN_REMOTE:?set BRAIN_REMOTE, for example brainhub:brain}"
ROOT="${BRAIN_ROOT:-$HOME/brain}"
INTERVAL="${BRAIN_SYNC_INTERVAL:-900}"
COMPARE="${BRAIN_SYNC_COMPARE:-size,modtime}"
EXTRA="${BRAIN_SYNC_EXTRA:-}"
STATE="${BRAIN_SYNC_STATE:-$HOME/.cache/brain-sync}"
mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs"

# Optional: command that prints the rclone config password (for an encrypted rclone.conf),
# for example: security find-generic-password -s rclone-config -w (rclone runs it without a shell)
PWCMD_XML=""
if [ -n "${RCLONE_PASSWORD_COMMAND:-}" ]; then
  PWCMD_XML="<key>RCLONE_PASSWORD_COMMAND</key><string>$RCLONE_PASSWORD_COMMAND</string>"
fi

cat > "$PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>$HERE/brain-sync.sh</string></array>
  <key>EnvironmentVariables</key>
  <dict>
    <key>PATH</key><string>/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin</string>
    <key>BRAIN_ROOT</key><string>$ROOT</string>
    <key>BRAIN_REMOTE</key><string>$BRAIN_REMOTE</string>
    <key>BRAIN_SYNC_COMPARE</key><string>$COMPARE</string>
    <key>BRAIN_SYNC_EXTRA</key><string>$EXTRA</string>
    <key>BRAIN_SYNC_STATE</key><string>$STATE</string>
    $PWCMD_XML
  </dict>
  <key>StartInterval</key><integer>$INTERVAL</integer>
  <key>RunAtLoad</key><true/>
  <key>StandardOutPath</key><string>$HOME/Library/Logs/brain-sync.log</string>
  <key>StandardErrorPath</key><string>$HOME/Library/Logs/brain-sync.log</string>
</dict>
</plist>
EOF

plutil -lint "$PLIST"
launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$PLIST"
echo "installed $LABEL, every ${INTERVAL}s, log: $HOME/Library/Logs/brain-sync.log"
