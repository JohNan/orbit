# Architecture Overview

Orbit is structured as a decoupled client-server architecture designed to provide seamless terminal access across desktop, terminal, and mobile form factors while keeping heavy build tools, toolchains, and AI agent execution inside a containerized backend.

---

## System Topology

![Orbit System Topology](/diagrams/system-topology.svg)

---

## Key Protocols & Communication

### 1. WebSocket PTY Protocol & Reconnect Hydration
Orbit clients communicate with `orbit-server` using the `tty` WebSocket subprotocol:
- **Binary framing**: Command codes prefixed to data streams (`0` for terminal input/output, `1` for resize events, `2`/`3` for flow-control pause/resume).
- **JSON resize payload**: Terminal dimensions `{"columns": 120, "rows": 40}` encoded and debounced.
- **Heartbeat mechanism**: Periodic client keepalive pings prevent intermediate proxies and mobile socket timeouts from dropping active sessions.
- **`:terminal-core` Reconnect Hydration**: `orbit-server` feeds each workspace PTY's live byte stream through an in-process `:terminal-core` terminal emulator instance. When a Web, Android, or TUI client connects or switches back to an active workspace, the server emits a synthesized hydration snapshot so the terminal screen restores immediately without external screen scraping or lost state.

### 2. Workspace Multiplexing (1 PTY per Workspace) & Detached State
- **Direct PTY Ownership**: `orbit-server` manages **1 persistent PTY per workspace** directly inside `/workspace/<workspace_id>`, streaming ANSI output and Kitty Graphics Protocol (`CLI_GRAPHICS=kitty`) sequences with zero multiplexer indirection or DCS passthrough wrapping.
- **Detached `AgentState` in `/api/workspaces`**: `GET /api/workspaces` reports workspace directory availability alongside detached `AgentState` metadata so Android and TUI clients can monitor background agent activity across workspaces without maintaining active WebSocket streams to every tab.
- **Session Lifecycle & Restart Session**: Closing a tab or disconnecting a client leaves the underlying workspace PTY running. Both Orbit Android and Orbit TUI expose a **Restart Session** action to recycle a workspace's PTY process cleanly when needed.
