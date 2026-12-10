# Simple Tunnel SSH for Android

Simple Tunnel SSH for Android mirrors the Windows and Linux editions as closely as practical while adapting the interaction model to a phone-sized vertical layout.

The Android port keeps the same core configuration schema and feature goals:

- One active SSH connection at a time
- Per-group and per-port activation
- Import and export of the same JSON structure used by Windows and Linux
- Automatic reconnection with bounded retries
- Runtime logs
- Password and passphrase prompts
- Start with the system through `BOOT_COMPLETED`
- Background foreground-service notification while a tunnel is active

## Stack

- Kotlin
- Android SDK 34
- Material Components
- JSch for SSH port forwarding

## Project layout

The Android tree mirrors the other platforms on purpose:

```text
SimpleTunnelSSHForAndroid/
  artifacts/
  scripts/
  src/
    SimpleTunnelSSH.App/
    SimpleTunnelSSH.Core/
  tests/
    SimpleTunnelSSH.Core.Tests/
```

## Configuration compatibility

The Android app reads and writes the same `schemaVersion = 2` JSON format used by Windows and Linux.

The main portability caveat is still the private key path. When importing a config from another platform, the identity file path may need adjustment because Android stores copied key files inside the app sandbox.

## Build prerequisites

The provided scripts can bootstrap the build toolchain locally under `artifacts/tooling/`.

Required host tools:

- `curl`
- `unzip`
- `tar`

The scripts download:

- Gradle `8.10.2`
- Android command-line tools `14742923`
- Android SDK packages for API 34 and Build Tools 34.0.0

When the host only has a Java runtime without `javac`, the scripts first try to build a lightweight local compiler shim from the installed runtime. They only fall back to downloading a full Temurin JDK 17 if that is not possible.

## Build a debug APK

```bash
./scripts/Build-Debug.sh
```

The resulting APK is copied to:

```text
artifacts/apk/SimpleTunnelSSH-Android-Debug.apk
```

## Publish helper

```bash
./scripts/Publish-Apk.sh
```

For this personal-use scenario, the publish helper currently produces the installable debug APK instead of a Play Store-ready signed release.

## Runtime notes

- Active tunnels run in a foreground service because modern Android requires a visible notification for long-running user-noticeable background work.
- `BOOT_COMPLETED` is used only to restore the tunnel when startup is enabled and the app previously had a restorable active session.
- Local forwards bind on the Android device loopback interface (`127.0.0.1`).
