---
name: android-debug
description: Guidelines for on-demand remote Android device debugging via `android device remote` (Firebase Android Device Streaming) inside Orbit. Triggers ONLY when static code inspection and automated unit tests are insufficient (e.g., live `logcat` diagnostics, runtime crashes/ANRs, or unexplained device UI/rendering behavior).
---

# Remote Android Debugging (`android-debug`)

Orbit supports on-demand remote physical Android devices via `android device remote` (Firebase Android Device Streaming over ADB-over-SSL), with persistent credentials and ADB keys stored in `$HOME/.android`.

---

## 1. Strict-Necessity Gate (Mandatory)

Reserving a remote Android device consumes shared Firebase Device Streaming minutes/quotas and introduces setup/network latency.

- **NEVER** reserve or boot a remote device when the problem can be diagnosed and verified via:
  - Static code inspection
  - Automated JVM/unit tests (`mise exec -- ./gradlew testDebugUnitTest`)
  - Compose unit/layout tests or lint/build checks (`ktlintCheck`, `assembleDebug`)
- **Valid triggers ONLY:**
  - Live `logcat` stack traces, native crashes, or ANRs not reproducible in unit tests
  - Device-specific OS, WebView, IME/keyboard, or window-inset behavior
  - Unexplained runtime UI or rendering glitches requiring live visual or hierarchy inspection

---

## 2. Headless Auth & Reservation Lifecycle

### One-Time Headless Authentication
In headless Linux containers without GNOME Keyring, authenticate with `--no-use-keyring` (persisted via `$HOME/.android`):
```bash
mise exec -- android auth login --no-use-keyring
```

### Reserve, Connect, and Verify
```bash
# 1. Discover available Google Cloud projects and remote device models
mise exec -- android device remote projects
mise exec -- android device remote models --project <gcp-project-id>

# 2. Reserve and connect a device (e.g., tokay/34)
mise exec -- android device remote create --connect <codename>/<api> --project <gcp-project-id>

# 3. Verify ADB serial is online
mise exec -- adb devices
```

### Mandatory Teardown
Always release the reservation immediately after reproducing and verifying the fix so billing/free-tier minutes are never leaked:
```bash
mise exec -- android device remote list --project <gcp-project-id>
mise exec -- android device remote remove <reservation-id> --project <gcp-project-id>
```

---

## 3. Debugging & Visual Progress (Orbit Android & Orbit TUI)

1. **Capture runtime logs (`logcat`):**
   ```bash
   mise exec -- adb -s <serial> logcat -d -v time
   # Or filter by package/tag:
   mise exec -- adb -s <serial> logcat -d -v time '*:E'
   ```
2. **Inspect UI hierarchy first (fast, structured JSON):**
   ```bash
   mise exec -- android layout --device <serial> --pretty
   ```
3. **Capture an annotated screenshot for visual debugging & progress updates:**
   ```bash
   mise exec -- android screen capture --device <serial> --annotate --output /tmp/android-screen.png
   ```
   - **Orbit Android (`CLI_GRAPHICS=kitty`):** Copy the PNG into the conversation artifact directory (`<appDataDir>/brain/<conversation-id>/`) before embedding `![caption](/abs/path.png)` in a Markdown artifact so Orbit Android renders crisp inline graphics.
   - **Orbit TUI:** Optionally render a quick TrueColor preview directly in the terminal:
     ```bash
     chafa -f symbols --size 60x30 /tmp/android-screen.png
     ```
   - **Optional live desktop viewing (Orbit TUI users):** Forward the ADB server port over SSH and run local `scrcpy`:
     ```bash
     ssh -L 5037:127.0.0.1:5037 <orbit-host>
     scrcpy -s <serial>
     ```
4. **Interact with annotated UI elements (`#N`):**
   ```bash
   mise exec -- adb -s <serial> shell $(mise exec -- android screen resolve --screenshot /tmp/android-screen.png --string "input tap #N")
   ```
