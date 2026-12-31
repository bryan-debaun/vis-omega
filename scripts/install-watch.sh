#!/bin/bash
# Builds the watch app and installs it over Wi-Fi. See docs/runbooks/watch.md. On Windows, use Git Bash.
#
#   scripts/install-watch.sh pair 192.168.1.50:37001 123456    # once
#   scripts/install-watch.sh 192.168.1.50:41234                # the other port, which changes
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/android.sh
adb="$ANDROID_HOME/platform-tools/adb"

if [[ "${1:-}" == pair && $# -eq 3 ]]; then
    exec "$adb" pair "$2" "$3"
fi
[[ $# -eq 1 && "$1" == *:* ]] || { echo "Usage: scripts/install-watch.sh [pair] IP:PORT [CODE]" >&2; exit 1; }

# First, so a wrong port shows before the build.
"$adb" connect "$1"
[[ "$("$adb" -s "$1" get-state 2>/dev/null)" == device ]] || {
    echo "The watch isn't there. Check the port on its Wireless debugging screen." >&2
    exit 1
}
[[ "$("$adb" -s "$1" shell getprop ro.build.characteristics)" == *watch* ]] || {
    echo "$1 isn't a watch, so nothing was installed." >&2
    exit 1
}
./gradlew --console=plain -q :watch:assembleDebug
apk=watch/build/outputs/apk/debug/watch-debug.apk
signed "$apk" || {
    echo "This isn't signed with the key the phone app has, so the two couldn't talk. Nothing was installed." >&2
    echo "See \"Update the apps\" in the README." >&2
    exit 1
}
"$adb" -s "$1" install -r "$apk"
