# Orbit Web UI Architecture

The Orbit Web UI (`frontend/`) is a lightweight, responsive web application engineered for maximum terminal rendering throughput and low latency.

---

## Technology Stack

- **Framework**: TypeScript + Vite
- **Terminal Core**: `@xterm/xterm` (v5.5+)
- **GPU Acceleration**: `@xterm/addon-webgl`
- **Addons**: `@xterm/addon-fit`, `@xterm/addon-web-links`, `@xterm/addon-canvas` (fallback)
- **Formatting & Linting**: ESLint v9 Flat Config + Prettier

---

## Architectural Highlights

### 1. Dual-Tier Rendering Pipeline
Orbit initializes `@xterm/addon-webgl` to offload glyph rendering and texture caching directly to the GPU. If WebGL context is lost or unsupported (e.g. legacy browsers or restricted virtual machines), it falls back gracefully to `@xterm/addon-canvas`.

### 2. Workspace Tab Manager
The Web UI maintains an active registry of open workspace tabs in browser `localStorage`. Each tab encapsulates:
- Unique workspace directory path
- Preferred agent CLI runner (`agy`, `shell`)
- Terminal buffer history and cursor state
- Dedicated WebSocket connection instance

### 3. Responsive Header Bar & Modal Settings
A compact single-row header provides quick tab switching, quick-add autocompletion, connection status indicators, and a settings modal for font sizes, cursor styles, and color themes.

### 4. WebSocket Heartbeat Engine
To mitigate drops on flaky Wi-Fi or mobile hotspots, the frontend sends periodic ping frames (`0x00`) every 15 seconds. If missed, it initiates an automatic exponential backoff reconnection routine.
