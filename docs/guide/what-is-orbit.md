# What is Orbit?

**Orbit** is an open-source, full-stack headless workspace orchestrator and terminal companion designed specifically for autonomous AI coding agents and remote developer workflows.

Originally born as a browser-based agent terminal wrapper, Orbit has evolved into a modular, multiplatform ecosystem providing high-performance Web, Android, and TUI frontends on top of a resilient Kotlin/Native PTY orchestrator (`orbit-server`).

---

## Core Vision

When running coding agents (like Google's AGY), developers often face challenges:
- Terminals disconnect when laptops close or Wi-Fi changes.
- Managing multiple active agent workspaces concurrently leads to port sprawl and container clutter.
- Web-based terminals often suffer from sluggish rendering and poor mobile touch interactions.
- GitHub credentials and token scoping across personal and corporate repositories require constant switching.

Orbit solves these issues by decoupling the **PTY execution engine** from the **presentation clients**, wrapping it in a robust multi-workspace orchestrator.

---

## High-Level Architecture

![Orbit High-Level Architecture](/diagrams/high-level-architecture.svg)

---

## Key Capabilities

### 1. Native Persistent PTY Orchestrator (`orbit-server`)
Every workspace tab opened in the Web UI, Android app, or TUI maps directly to an isolated, persistent PTY owned by `orbit-server`—with zero external multiplexer indirection. `orbit-server` mirrors each PTY stream through an in-process `:terminal-core` state machine for instant reconnect hydration and detached `AgentState` reporting, so agent runs continue uninterrupted even if clients disconnect.

### 2. Low-Latency WebGL & Compose Terminal Engines
- **Web**: Leverages `@xterm/addon-webgl` for 60fps rendering, hardware-accelerated text shaping, and 2D canvas fallback.
- **Android**: Consumes the external `kmp-terminal-emulator` library (`io.github.johnan:terminal-core` and `terminal-ui`), bypassing heavy WebView layers with pure Jetpack Compose canvas drawing and low-allocation frame loops.

### 3. Smart GitHub Authentication Switching
Inspects the repository remotes in real-time. Repositories under designated organization names automatically receive scoped organization PATs, while other repositories fall back to personal tokens.

### 4. Agent Agnostic
Supports any CLI agent or standard shell:
- `agy` (Antigravity CLI)
- `claude` / Claude Code
- Bash / Zsh / Fish shells
