#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

GRADLE_VERSION="8.10.2"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$PROJECT_DIR/artifacts/tooling/android-sdk}}"
export ANDROID_HOME="$ANDROID_SDK_ROOT"
GRADLE_BIN="$PROJECT_DIR/artifacts/tooling/gradle/gradle-$GRADLE_VERSION/bin/gradle"
LOCAL_JAVA_HOME="$PROJECT_DIR/artifacts/tooling/jdk/current"
APK_OUTPUT_DIR="$PROJECT_DIR/artifacts/apk"
DEBUG_APK_DIR="$PROJECT_DIR/src/SimpleTunnelSSH.App/build/outputs/apk/debug"
TARGET_APK="$APK_OUTPUT_DIR/SimpleTunnelSSH-Android-Debug.apk"

if ! "$SCRIPT_DIR/Ensure-Build-Dependencies.sh" >/dev/null 2>&1; then
    "$SCRIPT_DIR/Install-Build-Dependencies.sh"
fi

if [[ -x "$LOCAL_JAVA_HOME/bin/java" ]]; then
    export JAVA_HOME="$LOCAL_JAVA_HOME"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

cat > "$PROJECT_DIR/local.properties" <<EOF
sdk.dir=$ANDROID_SDK_ROOT
EOF

mkdir -p "$APK_OUTPUT_DIR"

cd "$PROJECT_DIR"
"$GRADLE_BIN" \
    --no-daemon \
    -Dorg.gradle.java.installations.auto-detect=false \
    -Dorg.gradle.java.installations.paths="$LOCAL_JAVA_HOME" \
    :src:SimpleTunnelSSH.App:assembleDebug

shopt -s nullglob
generated_apks=("$DEBUG_APK_DIR"/*.apk)
shopt -u nullglob

if [[ ${#generated_apks[@]} -eq 0 ]]; then
    echo "Debug APK not found after build."
    exit 1
fi

cp "${generated_apks[0]}" "$TARGET_APK"

echo "APK available at: $TARGET_APK"
