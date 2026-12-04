#!/bin/sh
# Remove the LaunchAgent installed by install-launchd.sh.
set -eu
LABEL=com.brain.sync
launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
rm -f "$HOME/Library/LaunchAgents/$LABEL.plist"
echo "removed $LABEL"
