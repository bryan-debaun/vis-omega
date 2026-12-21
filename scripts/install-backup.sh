#!/bin/bash
# Runs backup-db.sh every night at 4:15 on this Mac, or on waking if it was asleep then.
# Run it again after changing backup-db.sh. Log: ~/Library/Logs/vis-omega-backup.log
set -euo pipefail

label=dev.bryandebaun.visomega.backup
# A copy, because macOS stops background jobs from reading ~/Documents.
home="$HOME/Library/Application Support/vis-omega"
plist="$HOME/Library/LaunchAgents/$label.plist"
log="$HOME/Library/Logs/vis-omega-backup.log"

mkdir -p "$home" "$(dirname "$plist")"
install -m 755 "$(dirname "$0")/backup-db.sh" "$home/backup-db.sh"
cat >"$plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>Label</key><string>$label</string>
	<key>ProgramArguments</key>
	<array><string>/bin/bash</string><string>$home/backup-db.sh</string></array>
	<key>StandardOutPath</key><string>$log</string>
	<key>StandardErrorPath</key><string>$log</string>
	<key>StartCalendarInterval</key>
	<dict><key>Hour</key><integer>4</integer><key>Minute</key><integer>15</integer></dict>
</dict>
</plist>
PLIST
plutil -lint "$plist" >/dev/null
launchctl bootout "gui/$(id -u)/$label" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$plist"
echo "Every night at 4:15. To run it now: launchctl kickstart gui/$(id -u)/$label"
