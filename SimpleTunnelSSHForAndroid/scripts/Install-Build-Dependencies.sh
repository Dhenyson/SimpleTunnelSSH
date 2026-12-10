#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
DOWNLOADS_DIR="$PROJECT_DIR/artifacts/tooling/downloads"
GRADLE_DIR="$PROJECT_DIR/artifacts/tooling/gradle"
JDK_DIR="$PROJECT_DIR/artifacts/tooling/jdk"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$PROJECT_DIR/artifacts/tooling/android-sdk}}"

GRADLE_VERSION="8.10.2"
GRADLE_ZIP_URL="https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
JDK_DOWNLOAD_URL="https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse?project=jdk"
ANDROID_CMDLINE_TOOLS_VERSION="14742923"
ANDROID_CMDLINE_TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-${ANDROID_CMDLINE_TOOLS_VERSION}_latest.zip"
LOCAL_JAVA_HOME="$JDK_DIR/current"

mkdir -p "$DOWNLOADS_DIR" "$GRADLE_DIR" "$JDK_DIR" "$ANDROID_SDK_ROOT"

if [[ ! -x "$LOCAL_JAVA_HOME/bin/javac" ]]; then
    if command -v java >/dev/null 2>&1; then
        system_java_bin="$(readlink -f "$(command -v java)")"
        system_java_home="$(cd "$(dirname "$system_java_bin")/.." && pwd)"
        system_java_modules="$system_java_home/bin/java --list-modules"

        if $system_java_modules | grep -q '^jdk.compiler@'; then
            rm -rf "$LOCAL_JAVA_HOME"
            mkdir -p "$LOCAL_JAVA_HOME/bin"

            for entry in "$system_java_home"/*; do
                entry_name="$(basename "$entry")"

                if [[ "$entry_name" == "bin" ]]; then
                    continue
                fi

                if [[ "$entry_name" == "release" ]]; then
                    cp "$entry" "$LOCAL_JAVA_HOME/$entry_name"
                    continue
                fi

                ln -s "$entry" "$LOCAL_JAVA_HOME/$entry_name"
            done

            for entry in "$system_java_home"/bin/*; do
                entry_name="$(basename "$entry")"

                if [[ "$entry_name" == "java" || "$entry_name" == "javac" ]]; then
                    continue
                fi

                ln -s "$entry" "$LOCAL_JAVA_HOME/bin/$entry_name"
            done

            cat > "$LOCAL_JAVA_HOME/bin/java" <<EOF
#!/usr/bin/env bash
set -euo pipefail

exec "$system_java_home/bin/java" "\$@"
EOF
            chmod +x "$LOCAL_JAVA_HOME/bin/java"

            cat > "$LOCAL_JAVA_HOME/bin/javac" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA_HOME="$(cd "$SCRIPT_DIR/.." && pwd)"

exec "$JAVA_HOME/bin/java" --module jdk.compiler/com.sun.tools.javac.Main "$@"
EOF
            chmod +x "$LOCAL_JAVA_HOME/bin/javac"
        fi
    fi
fi

if [[ ! -x "$LOCAL_JAVA_HOME/bin/javac" ]]; then
    temp_extract_dir="$JDK_DIR/.extract"

    curl -L "$JDK_DOWNLOAD_URL" -o "$DOWNLOADS_DIR/temurin-17-linux-x64.tar.gz"
    rm -rf "$LOCAL_JAVA_HOME" "$temp_extract_dir"
    mkdir -p "$temp_extract_dir"
    tar -xzf "$DOWNLOADS_DIR/temurin-17-linux-x64.tar.gz" -C "$temp_extract_dir"

    shopt -s nullglob
    extracted_entries=("$temp_extract_dir"/*)
    shopt -u nullglob

    if [[ ${#extracted_entries[@]} -ne 1 || ! -d "${extracted_entries[0]}" ]]; then
        echo "Unexpected JDK archive layout."
        exit 1
    fi

    mv "${extracted_entries[0]}" "$LOCAL_JAVA_HOME"
    rmdir "$temp_extract_dir"
fi

export JAVA_HOME="$LOCAL_JAVA_HOME"
export PATH="$JAVA_HOME/bin:$PATH"

if [[ ! -d "$GRADLE_DIR/gradle-$GRADLE_VERSION" ]]; then
    curl -L "$GRADLE_ZIP_URL" -o "$DOWNLOADS_DIR/gradle-$GRADLE_VERSION-bin.zip"
    unzip -q -o "$DOWNLOADS_DIR/gradle-$GRADLE_VERSION-bin.zip" -d "$GRADLE_DIR"
fi

if [[ ! -x "$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]]; then
    mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
    curl -L "$ANDROID_CMDLINE_TOOLS_URL" -o "$DOWNLOADS_DIR/commandlinetools-linux-${ANDROID_CMDLINE_TOOLS_VERSION}.zip"
    rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/latest"
    mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools/latest"
    unzip -q -o "$DOWNLOADS_DIR/commandlinetools-linux-${ANDROID_CMDLINE_TOOLS_VERSION}.zip" -d "$ANDROID_SDK_ROOT/cmdline-tools/latest"

    if [[ -d "$ANDROID_SDK_ROOT/cmdline-tools/latest/cmdline-tools" ]]; then
        tmp_dir="$ANDROID_SDK_ROOT/cmdline-tools/latest/cmdline-tools"
        mv "$tmp_dir"/* "$ANDROID_SDK_ROOT/cmdline-tools/latest/"
        rmdir "$tmp_dir"
    fi
fi

SDKMANAGER_BIN="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"

export ANDROID_SDK_ROOT
export ANDROID_HOME="$ANDROID_SDK_ROOT"

set +e
yes | "$SDKMANAGER_BIN" --sdk_root="$ANDROID_SDK_ROOT" --licenses >/dev/null
sdkmanager_status=${PIPESTATUS[1]}
set -e

if [[ $sdkmanager_status -ne 0 ]]; then
    exit "$sdkmanager_status"
fi

"$SDKMANAGER_BIN" --sdk_root="$ANDROID_SDK_ROOT" \
    "platform-tools" \
    "platforms;android-34" \
    "build-tools;34.0.0"

echo "Installed local build dependencies under $PROJECT_DIR/artifacts/tooling/."
