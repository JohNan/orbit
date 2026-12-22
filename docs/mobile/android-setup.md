# Android Companion App

The Orbit Android Companion App enables seamless remote management of your active coding agents and terminal workspaces right from your phone or tablet.

---

## Features

- **Direct WebSocket Terminal**: Low-latency terminal connection to `orbit-server` via Ktor WebSockets.
- **Reconnect Hydration**: Seamlessly restores live terminal screen state when reattaching to a running workspace PTY via server-side `:terminal-core` hydration.
- **Detached `AgentState` Awareness**: Reads detached `AgentState` metadata from `/api/workspaces` to surface background agent status across workspace tabs.
- **Restart Session Action**: Built-in **Restart Session** action lets you recycle a workspace's PTY process cleanly directly from the app.
- **Hardware & Touch Optimized**: Custom gesture recognizer (`touchScrollSendsWheelOnly = true`) tuned for mobile terminal interaction without triggering TUI selection traps.
- **Workspace Navigation**: Instant workspace switching and tab management.
- **Paste Protection**: Multi-line paste confirmation dialog prevents running untrusted terminal commands accidentally.
- **Theme Matching**: Matches your system dark/light theme or custom terminal palette.

---

## Building & Installing the APK

### Download Pre-Built APK

Download the signed, R8-minified `orbit-android-v<version>.apk` from [GitHub Releases](https://github.com/JohNan/orbit/releases) and verify its checksum against `SHA256SUMS.txt` before installing on Android 10+ (`minSdk 29`).

```bash
sha256sum -c SHA256SUMS.txt --ignore-missing
```

### Prerequisites
- JDK 21 (configured via `mise`)
- Android SDK Platform 36 and Build-Tools 35

### Build Commands

```bash
cd android-app

# Format Kotlin source code
mise exec -- ./gradlew ktlintFormat

# Run Unit Tests
mise exec -- ./gradlew testDebugUnitTest

# Assemble Debug APK
mise exec -- ./gradlew assembleDebug
```

The compiled APK will be located at:
```
android-app/app/build/outputs/apk/debug/app-debug.apk
```

---

## Connecting the App

1. Launch the Orbit Android app on your device.
2. In the connection settings, enter your backend WebSocket URL:
   - **Local Wi-Fi / LAN**: `ws://192.168.1.50:7681/ws`
   - **Tailscale Mesh**: `ws://100.x.y.z:7681/ws`
   - **Reverse Proxy / SSL**: `wss://orbit.internal.example.com/ws`
3. Enter your default workspace folder name (e.g. `backend-api`).
4. Tap **Connect**. The app will attach to the workspace's persistent PTY in `orbit-server` (hydrating the terminal buffer via `:terminal-core`) or spawn a fresh instance.
