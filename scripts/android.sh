# What the scripts that build the apps share. Source it from the project's folder.

# The key the installed apps are signed with. Android refuses an update signed with another one, and
# the phone and the watch only talk if both have it. This is public: it's in every copy of the apps.
signer=a12024576063bea911e23da7efa4c7226387f0911dffd19fdc9f1916eaaa8fcb

case "$(uname)" in
    Darwin)
        export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
        export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}" ;;
    MINGW* | MSYS*)
        export JAVA_HOME="${JAVA_HOME:-C:/Program Files/Android/Android Studio/jbr}"
        export ANDROID_HOME="${ANDROID_HOME:-$(cygpath -m "$LOCALAPPDATA")/Android/Sdk}" ;;
esac

# Whether the APK $1 is signed with that key.
signed() {
    local apksigner
    apksigner="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)/lib/apksigner.jar"
    "$JAVA_HOME/bin/java" -jar "$apksigner" verify --print-certs "$1" 2>/dev/null | grep -q "SHA-256 digest: $signer"
}
