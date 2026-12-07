# Architecture Overview

Orbit is structured as a decoupled client-server architecture designed to provide seamless terminal access across desktop, terminal, and mobile form factors while keeping heavy build tools, toolchains, and AI agent execution inside a containerized backend.

---

## System Topology

```
+-----------------------------------------------------------------------------------+
|                                   CLIENT TIER                                     |
|                                                                                   |
|   +--------------------------+  +--------------------------+  +----------------+  |
|   |      Orbit Web UI        |  |    Orbit Android App     |  | Orbit TUI App  |  |
|   |  - Vite + TypeScript     |  |  - Jetpack Compose (MVVM)|  | - KMP Terminal |  |
|   |  - @xterm/addon-webgl    |  |  - Ktor WebSocket Client |  | - Differential |  |
|   |  - Workspace Tabs        |  |  - :terminal-core / ui   |  |   ANSI Render  |  |
|   |  - Heartbeat Keepalive   |  |  - Restart Session UI    |  | - Restart Sess |  |
|   +------------+-------------+  +------------+-------------+  +-------+--------+  |
+----------------|-----------------------------|------------------------|-----------+
                 |                             |                        |
                 | WSS (Protocol: tty) / HTTPS |                        |
                 v                             v                        v
+-----------------------------------------------------------------------------------+
|                             ORBIT BACKEND CONTAINER                               |
|                                                                                   |
|   +---------------------------------------------------------------------------+   |
|   |              orbit-server (Kotlin/Native Daemon, Port 7681/7682)          |   |
|   |  - Single native executable replacing ttyd, tmux, kitty-tmux-shim,        |   |
|   |    session_entrypoint.sh, and workspace_api.js                            |   |
|   |  - Exposes WebSocket PTY endpoint (/ws, Sec-WebSocket-Protocol: tty)      |   |
|   |  - Exposes REST API (/api/workspaces with detached AgentState,            |   |
|   |    /api/agent-status, and session restart endpoints)                      |   |
|   |  - Resolves /workspace/<directory> and scopes GitHub PATs (Personal/Org)  |   |
|   |  - Headless :terminal-core instance per PTY for reconnect hydration       |   |
|   +-------------------------------------+-------------------------------------+   |
|                                         |                                         |
|                 +-----------------------+-----------------------+                 |
|                 v                                               v                 |
|   +-----------------------------------+   +-----------------------------------+   |
|   | Workspace PTY: repo1 (1 PTY/ws)   |   | Workspace PTY: repo2 (1 PTY/ws)   |   |
|   | - Runs: agy CLI (CLI_GRAPHICS=    |   | - Runs: agy CLI / shell           |   |
|   |   kitty streamed directly)        |   | - Isolated Podman storage & GH    |   |
|   | - Mise / Node / JDK / SDKs        |   |   config per workspace            |   |
|   +-----------------------------------+   +-----------------------------------+   |
+-----------------------------------------------------------------------------------+
```

---

## Key Protocols & Communication

### 1. WebSocket PTY Protocol & Reconnect Hydration
Orbit clients communicate with `orbit-server` using the `tty` WebSocket subprotocol:
- **Binary framing**: Command codes prefixed to data streams (`0` for terminal input/output, `1` for resize events, `2`/`3` for flow-control pause/resume).
- **JSON resize payload**: Terminal dimensions `{"columns": 120, "rows": 40}` encoded and debounced.
- **Heartbeat mechanism**: Periodic client keepalive pings prevent intermediate proxies and mobile socket timeouts from dropping active sessions.
- **`:terminal-core` Reconnect Hydration**: `orbit-server` feeds each workspace PTY's live byte stream through an in-process `:terminal-core` terminal emulator instance. When a Web, Android, or TUI client connects or switches back to an active workspace, the server emits a synthesized hydration snapshot so the terminal screen restores immediately without `tmux` screen scraping or lost state.

### 2. Workspace Multiplexing (1 PTY per Workspace) & Detached State
- **Direct PTY Ownership**: `orbit-server` manages **1 persistent PTY per workspace** directly inside `/workspace/<workspace_id>`, eliminating `tmux` indirection and `kitty-tmux-shim` DCS passthrough wrapping.
- **Detached `AgentState` in `/api/workspaces`**: `GET /api/workspaces` reports workspace directory availability alongside detached `AgentState` metadata so Android and TUI clients can monitor background agent activity across workspaces without maintaining active WebSocket streams to every tab.
- **Session Lifecycle & Restart Session**: Closing a tab or disconnecting a client leaves the underlying workspace PTY running. Both Orbit Android and Orbit TUI expose a **Restart Session** action to recycle a workspace's PTY process cleanly when needed.
