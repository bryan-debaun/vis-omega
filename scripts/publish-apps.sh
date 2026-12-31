#!/bin/bash
# Builds the apps and puts them where the hub offers them to the phone and the TV. The TV installs
# it by itself and the phone shows an Update button, so this is the moment a new version goes out.
# Runs on a Mac, or on Windows in Git Bash.
#
#   scripts/publish-apps.sh                     # both
#   scripts/publish-apps.sh phone               # or tv
#   HUB_SSH=pi scripts/publish-apps.sh          # to a hub on another machine, over ssh
#
# HUB_DIR is the project's folder there, if it isn't services/vis-omega in the home folder.
# Update the hub first: a new app may need calls an old hub doesn't have.
set -euo pipefail
cd "$(dirname "$0")/.."

# The key the installed apps are signed with. Android refuses an update signed with another one.
# This is public: it's in every copy of the apps.
signer=a12024576063bea911e23da7efa4c7226387f0911dffd19fdc9f1916eaaa8fcb

apps=("$@")
[[ $# -gt 0 ]] || apps=(phone tv)
for app in "${apps[@]}"; do
    [[ "$app" == phone || "$app" == tv ]] || { echo "Choose phone or tv, not \"$app\"" >&2; exit 1; }
done

# The version is the number of commits, so only merged work gets one that later versions beat.
git fetch --quiet origin main
if [[ -n "$(git status --porcelain -- . ':!.vscode')" || "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]]; then
    echo "Publish from an up-to-date main with nothing uncommitted." >&2
    exit 1
fi

case "$(uname)" in
    Darwin)
        export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
        export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}" ;;
    MINGW* | MSYS*)
        export JAVA_HOME="${JAVA_HOME:-C:/Program Files/Android/Android Studio/jbr}"
        export ANDROID_HOME="${ANDROID_HOME:-$(cygpath -m "$LOCALAPPDATA")/Android/Sdk}" ;;
esac

# Where the hub's apps folder is: here, or on another machine. A call that sends nothing needs </dev/null:
# otherwise ssh on Windows can wait on the keyboard after its command is done.
if [[ -n "${HUB_SSH:-}" ]]; then
    folder="${HUB_DIR:-services/vis-omega}/apps"
    on_hub() { ssh -o BatchMode=yes "$HUB_SSH" "cd '$folder' && $1"; }
else
    on_hub() { (cd apps && bash -c "$1"); }
fi
on_hub true </dev/null # Fails now, not after the build, if it can't be reached.

./gradlew --console=plain -q $(printf ':%s:assembleDebug ' "${apps[@]}")

apksigner="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)/lib/apksigner.jar"
for app in "${apps[@]}"; do
    apk="$app/build/outputs/apk/debug/$app-debug.apk"
    "$JAVA_HOME/bin/java" -jar "$apksigner" verify --print-certs "$apk" 2>/dev/null | grep -q "SHA-256 digest: $signer" || {
        echo "The $app app isn't signed with the key the installed one has, so nothing was published." >&2
        echo "See \"Update the apps\" in the README." >&2
        exit 1
    }
done

for app in "${apps[@]}"; do
    out="$app/build/outputs/apk/debug"
    code="$(sed -n 's/.*"versionCode": *\([0-9]*\).*/\1/p' "$out/output-metadata.json")"
    name="$(sed -n 's/.*"versionName": *"\([^"]*\)".*/\1/p' "$out/output-metadata.json")"
    [[ -n "$code" && -n "$name" ]] || { echo "No version in $out/output-metadata.json" >&2; exit 1; }
    sum="$(shasum -a 256 "$out/$app-debug.apk" | cut -d' ' -f1)"

    # The APK goes in first and each file under another name, so the hub never offers half of one.
    on_hub "cat > $app.partial && chmod 644 $app.partial && mv $app.partial $app-$code.apk" <"$out/$app-debug.apk"
    printf '{"versionCode":%s,"versionName":"%s","sha256":"%s"}\n' "$code" "$name" "$sum" |
        on_hub "cat > $app.json.partial && chmod 644 $app.json.partial && mv $app.json.partial $app.json"
    # Only the newest is ever offered.
    on_hub "for old in $app-*.apk; do [ \"\$old\" = $app-$code.apk ] || rm -- \"\$old\"; done" </dev/null
    echo "$app $name is on the hub"
done
