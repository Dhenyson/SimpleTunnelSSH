#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

GRADLE_VERSION="8.10.2"
DEFAULT_SDK_ROOT="$PROJECT_DIR/artifacts/tooling/android-sdk"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$DEFAULT_SDK_ROOT}}"
GRADLE_BIN="$PROJECT_DIR/artifacts/tooling/gradle/gradle-$GRADLE_VERSION/bin/gradle"
SDKMANAGER_BIN="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
LOCAL_JAVA_HOME="$PROJECT_DIR/artifacts/tooling/jdk/current"

missing=0

if ! command -v java >/dev/null 2>&1 && [[ ! -x "$LOCAL_JAVA_HOME/bin/java" ]]; then
    echo "Missing dependency: java runtime"
    missing=1
fi

if ! command -v javac >/dev/null 2>&1 && [[ ! -x "$LOCAL_JAVA_HOME/bin/javac" ]]; then
    echo "Missing dependency: java compiler"
    missing=1
fi

if ! command -v curl >/dev/null 2>&1; then
    echo "Missing dependency: curl"
    missing=1
fi

if ! command -v unzip >/dev/null 2>&1; then
    echo "Missing dependency: unzip"
    missing=1
fi

if ! command -v tar >/dev/null 2>&1; then
    echo "Missing dependency: tar"
    missing=1
fi

if [[ ! -x "$GRADLE_BIN" ]]; then
    echo "Missing local Gradle bootstrap at: $GRADLE_BIN"
    missing=1
fi

if [[ ! -x "$SDKMANAGER_BIN" ]]; then
    echo "Missing Android command-line tools at: $SDKMANAGER_BIN"
    missing=1
fi

if [[ $missing -ne 0 ]]; then
    exit 1
fi

echo "Build dependencies are available."
