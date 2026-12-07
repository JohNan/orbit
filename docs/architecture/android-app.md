# Orbit Android App Architecture

The Orbit Android App (`android-app/`) is a native companion application designed to provide first-class mobile terminal interactions without relying on bloated WebView wrappers.

---

## Technology Stack

- **UI Framework**: Jetpack Compose + Material 3
- **Architecture**: MVVM (Model-View-ViewModel) + Clean Architecture
- **Dependency Injection**: Koin
- **Networking**: Ktor Client (WebSocket with `Sec-WebSocket-Protocol: tty`)
- **Terminal Engine**: Kotlin Multiplatform `kmp-terminal-emulator` (`io.github.johnan:terminal-core` and `terminal-ui`)
- **Async Concurrency**: Kotlin Coroutines & StateFlow

---

## Architectural Highlights

```
┌───────────────────────────────────────────────────────────┐
│                    TerminalScreen (Compose)               │
│                                                           │
│  ┌─────────────────────────────────────────────────────┐  │
│  │   TerminalCanvas (kmp-terminal-emulator:terminal-ui)│  │
│  │   - Canvas drawText / drawRect rendering loop       │  │
│  │   - Zero vertical offset anchoring (row 0 at top)   │  │
│  └──────────────────────────┬──────────────────────────┘  │
│                             │ StateFlow<TerminalScreenState>
│                             ▼                             │
│  ┌─────────────────────────────────────────────────────┐  │
│  │              TerminalViewModel (MVVM)               │  │
│  │   - Debounced resize dispatcher (250ms delay)       │  │
│  │   - Touch / Selection state machine                 │  │
│  │   - PasteConfirmDialog protection                   │  │
│  └──────────────────────────┬──────────────────────────┘  │
│                             │                             │
│                             ▼                             │
│  ┌─────────────────────────────────────────────────────┐  │
│  │             Ktor WebSocket Session                  │  │
│  │   - Channel send / receive byte frames              │  │
│  └─────────────────────────────────────────────────────┘  │
└───────────────────────────────────────────────────────────┘
```

### 1. Zero-Allocation Jetpack Compose Canvas
Instead of rendering hundreds of individual Android View or Text nodes per terminal cell, `TerminalCanvas` renders the ANSI grid directly onto an Android hardware `Canvas` using pre-allocated line and glyph buffers.

### 2. Debounced Keyboard & Window Resizing
Soft-keyboard popups cause rapid viewport height changes. Orbit Android applies a 250ms debounce before transmitting terminal resize packets to `ttyd`, preventing layout thrashing and ANSI buffer corruption.

### 3. Native Text Selection & Paste Protection
- Uses `SelectionState` to draw mobile text selection handles over terminal coordinates, utilizing `TerminalSelectionLogic` for two-tap selection workflow.
- **Macro Selection Helpers**: Support for selecting all and copying visible screen via the long-press context menu.
- Intercepts multi-line clipboard pastes with a `PasteConfirmDialog` modal to prevent accidental command execution when pasting snippets.

---

## External Dependency: `kmp-terminal-emulator` (`1.0.6`)

The Android app consumes the external Kotlin Multiplatform library [`io.github.johnan:terminal-core` and `terminal-ui`](https://github.com/johnan/kmp-terminal-emulator) (`1.0.6`):

- **Touch & Mouse Disambiguation**: Employs `touchScrollSendsWheelOnly = true` in `TerminalGestureConfig` so mobile drag gestures emit `WheelUp`/`WheelDown` packets without triggering `tmux`'s internal yellow selection mode.
- **Top-Anchored Grid**: Configured with `verticalOffset = 0f` to anchor row 0 at the top of the canvas, ensuring stable rendering during soft-keyboard animations.
- **Kitty Graphics Protocol & Unicode Placeholders (`U=1`)**:
  - Configures `kittyGraphicsEnabled = true` and a 32 MiB `maxImageMemoryBytes` LRU image cache budget in `TerminalConfig`.
  - Wires `TerminalRenderer`'s `onCellMeasured` callback through `TerminalViewport` -> `AgyViewModel` -> `TerminalViewModel.updateCellDimensions` to call `emulator.setCellDimensionsPx(widthPx, heightPx)` across all active workspace sessions, enabling accurate `CSI 14 t` / `CSI 16 t` pixel geometry responses and automatic pixel-to-cell image placement sizing.
  - Supports `tmux` passthrough (`set -g allow-passthrough on`) and `U+10EEEE` (`KITTY_PLACEHOLDER_CODEPOINT`) Unicode Placeholders (`U=1`), while sanitizing placeholder cells to spaces during clipboard text extraction (`extractSelectedText` and `extractVisibleScreenText`).


