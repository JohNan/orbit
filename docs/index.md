---
layout: home

hero:
  name: "Orbit"
  text: "Headless Workspace & Terminal Companion"
  tagline: "Multiplexed, persistent terminal sessions with GPU-accelerated Web UI, native Android app, and native TUI for AI coding agents."
  image:
    src: /logo.svg
    alt: Orbit Logo
  actions:
    - theme: brand
      text: Get Started
      link: /guide/getting-started
    - theme: alt
      text: Architecture Overview
      link: /architecture/overview
    - theme: alt
      text: Android Companion
      link: /mobile/android-setup

features:
  - icon:
      svg: '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="20" height="8" x="2" y="2" rx="2" ry="2"/><rect width="20" height="8" x="2" y="14" rx="2" ry="2"/><line x1="6" x2="6.01" y1="6" y2="6"/><line x1="6" x2="6.01" y1="18" y2="18"/></svg>'
    title: Headless PTY Session Orchestrator
    details: Native Kotlin/Native daemon (orbit-server) owning 1 persistent PTY per workspace with server-side :terminal-core reconnect hydration. Seamlessly reattach without losing execution state.
  - icon:
      svg: '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="4 17 10 11 4 5"/><line x1="12" x2="20" y1="19" y2="19"/></svg>'
    title: WebGL-Accelerated Web UI
    details: High-performance Vite + TypeScript web interface powered by xterm.js with WebGL rendering, 2D canvas fallback, dynamic tabs, and WebSocket heartbeats.
  - icon:
      svg: '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="14" height="20" x="5" y="2" rx="2" ry="2"/><path d="M12 18h.01"/></svg>'
    title: Native Android Companion
    details: Jetpack Compose app consuming Kotlin Multiplatform terminal engine (kmp-terminal-emulator) with touch-wheel scroll disambiguation and selection handles.
  - icon:
      svg: '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m15.5 7.5 2.3 2.3a1 1 0 0 0 1.4 0l2.1-2.1a1 1 0 0 0 0-1.4L19 4"/><path d="m21 2-9.6 9.6"/><circle cx="7.5" cy="15.5" r="5.5"/></svg>'
    title: Smart GitHub PAT Routing
    details: Automatic Git remote domain detection dynamically injects scoped Personal or Organization PAT tokens per workspace tab.
  - icon:
      svg: '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="16" height="16" x="4" y="4" rx="2"/><rect width="6" height="6" x="9" y="9" rx="1"/><path d="M15 2v2"/><path d="M15 20v2"/><path d="M2 15h2"/><path d="M2 9h2"/><path d="M20 15h2"/><path d="M20 9h2"/><path d="M9 2v2"/><path d="M9 20v2"/></svg>'
    title: Agent CLI Agnostic
    details: First-class native support for AGY (Antigravity CLI), Claude Code, OpenHands, or arbitrary shell environments.
  - icon:
      svg: '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10"/></svg>'
    title: Zero-Exposure Security Model
    details: Localhost-bound PTY daemon architecture designed for end-to-end encrypted private network tunneling via Tailscale, WireGuard, or SSH.
---

<div class="terminal-window">
  <div class="terminal-header">
    <span class="terminal-dot red"></span>
    <span class="terminal-dot yellow"></span>
    <span class="terminal-dot green"></span>
    <span class="terminal-title">orbit — workspace: mobile-kmp (orbit-server PTY)</span>
  </div>
  <div class="terminal-body">
    <span class="terminal-comment"># Start the Orbit backend orchestrator & Web UI</span><br/>
    <span class="terminal-prompt">$ </span><span class="terminal-command">docker compose up -d</span><br/>
    <span class="terminal-output">[+] Running 2/2</span><br/>
    <span class="terminal-output"> ✔ Container orbit-backend   Started (orbit-server: 7681)</span><br/>
    <span class="terminal-output"> ✔ Container orbit-frontend  Started (Vite: 5173)</span><br/>
    <br/>
    <span class="terminal-comment"># Orbit isolates per-workspace PTYs, Podman storage, and GitHub PAT tokens:</span><br/>
    <span class="terminal-prompt">$ </span><span class="terminal-command">orbit workspace switch --name backend-api</span><br/>
    <span class="terminal-output">[orbit] Attached to persistent PTY [backend-api] (hydrated via :terminal-core)</span><br/>
    <span class="terminal-output">[auth]  Injected token: GH_TOKEN_ORG (org: github.com/my-org)</span><br/>
    <span class="terminal-prompt">agy ❯ </span><span class="terminal-command">Refactor KMP canvas draw loop for zero allocations</span>
  </div>
</div>

## Why Orbit?

Modern autonomous AI coding agents (such as **AGY**) require long-running, headless terminal environments capable of running compilers, linters, tests, and git commands autonomously.

Orbit acts as the central command center for these agents:

1. **Persistent Execution**: Agent tasks continue running in persistent `orbit-server` PTY sessions with instant `:terminal-core` reconnect hydration even if you close your browser or disconnect your phone.
2. **Unified Multiplatform Interface**: Access your coding environments via the lightweight desktop Web UI, the native Android app, or the native terminal TUI.
3. **Workspace Isolation & Multi-Tenancy**: Mount your entire `~/projects` folder once and open dedicated tabs for individual repositories dynamically.
4. **Frictionless Auth**: Automatic PAT token detection ensures `git push`, `gh pr create`, and GitHub Actions run smoothly without manual credential prompts.
