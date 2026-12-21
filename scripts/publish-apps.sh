#!/bin/bash
# Builds the apps and puts them where the hub offers them to the phone and the TV. They install it
# by themselves, so this is the moment a new version goes out.
#
#   scripts/publish-apps.sh          # both
#   scripts/publish-apps.sh phone    # or tv
#
# Update the hub first: a new app may need calls an old hub doesn't have.
set -euo pipefail
cd "$(dirname "$0")/.."

apps=("$@")
[[ $# -gt 0 ]] || apps=(phone tv)
for app in "${apps[@]}"; do
    [[ "$app" == phone || "$app" == tv ]] || { echo "Choose phone or tv, not \"$app\"" >&2; exit 1; }
done

# The version is the number of commits, so only merged work gets one that later versions beat.
git fetch --quiet origin main
if [[ -n "$(git status --porcelain)" || "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]]; then
    echo "Publish from an up-to-date main with nothing uncommitted." >&2
    exit 1
fi

if [[ "$(uname)" == Darwin ]]; then
    export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
    export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
fi
./gradlew --console=plain -q $(printf ':%s:assembleDebug ' "${apps[@]}")

for app in "${apps[@]}"; do
    out="$app/build/outputs/apk/debug"
    code="$(sed -n 's/.*"versionCode": *\([0-9]*\).*/\1/p' "$out/output-metadata.json")"
    name="$(sed -n 's/.*"versionName": *"\([^"]*\)".*/\1/p' "$out/output-metadata.json")"
    [[ -n "$code" && -n "$name" ]] || { echo "No version in $out/output-metadata.json" >&2; exit 1; }

    # The APK goes in first and each file under another name, so the hub never offers half of one.
    cp "$out/$app-debug.apk" "apps/$app.partial"
    sum="$(shasum -a 256 "apps/$app.partial" | cut -d' ' -f1)"
    chmod 644 "apps/$app.partial"
    mv "apps/$app.partial" "apps/$app-$code.apk"
    printf '{"versionCode":%s,"versionName":"%s","sha256":"%s"}\n' "$code" "$name" "$sum" >"apps/$app.json.partial"
    chmod 644 "apps/$app.json.partial"
    mv "apps/$app.json.partial" "apps/$app.json"

    # Only the newest is ever offered.
    for old in "apps/$app"-*.apk; do
        [[ "$old" == "apps/$app-$code.apk" ]] || rm -- "$old"
    done
    echo "$app $name is on the hub"
done
