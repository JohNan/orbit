# Multi-Workspace Orchestration

Orbit enables concurrent multi-project development without the overhead of spinning up individual containers per codebase.

---

## How It Works

Instead of running separate containers for each project, Orbit mounts your root projects directory into `/workspace`.

![Multi-Workspace Directory and PTY Mapping](/diagrams/multi-workspace-mapping.svg)

When a user opens a new tab in Orbit:
1. The client queries `GET /api/workspaces` from `orbit-server` to discover existing subdirectories and active session states.
2. When a tab named `backend-api` is selected, Orbit connects to `ws://localhost:7681/ws?arg=backend-api&arg=agy` (using `Sec-WebSocket-Protocol: tty`).
3. `orbit-server` resolves `/workspace/backend-api` and provisions or reuses a dedicated Antigravity project UUID under `~/.gemini/config/projects/`.
4. If a persistent `WorkspaceSession` PTY already exists for `backend-api`, Orbit immediately streams a `:terminal-core` reconnect hydration snapshot and resumes live I/O.
5. If no session exists yet, `orbit-server` spawns a new persistent PTY in `/workspace/backend-api`, exports scoped environment variables (`GH_TOKEN`, isolated `GH_CONFIG_DIR`, optional Podman storage isolation), and launches the CLI process.

---

## Persistent Sessions

Because `orbit-server` manages each workspace PTY directly in the background alongside an in-process `:terminal-core` buffer:
- **Zero Loss on Tab Closure**: Closing a tab or browser window does not terminate the background process.
- **Cross-Device Handoff**: You can begin a task in the Web UI on your desktop, leave your desk, and reattach to the exact same terminal on the Android app or TUI.
- **Concurrent Execution**: Long builds or agent refactorings in Tab 1 run in parallel with tests in Tab 2.

---

## Container Build & Verification Sandboxing

AI coding agents often need to execute container commands (`docker build`, `docker compose up`) to test and verify code changes. When the [`podman` addon](/guide/addons-and-customization) is enabled (`ORBIT_ADDONS=podman`), `orbit-server` (`ORBIT_PODMAN_ISOLATION=auto`) provisions rootless Podman storage partitioned per workspace:

- **Isolated Storage Roots**: Every workspace tab receives a dedicated `CONTAINERS_STORAGE_CONF` configuration pointing to `/home/ubuntu/.local/share/containers_<workspace>`.
- **Zero Cross-Workspace Visibility**: `docker ps` and `docker images` executed in one tab only show containers and images belonging to that specific workspace.
- **Rootless Security**: Workloads run without root privileges or access to the host's `/var/run/docker.sock`, preventing privilege escalation or access to sibling workspaces.

---

## Workspace Discovery REST API

The backend exposes a lightweight REST API on port `7681` (and compatibility port `7682`):

- **Endpoint**: `GET /api/workspaces`
- **Response**:
```json
{
  "workspaces": ["backend-api", "frontend-web"],
  "sessions": [
    {
      "id": "backend-api",
      "running": true,
      "agentState": "working",
      "lastActivityEpochMs": 1793340534000
    }
  ]
}
```

Clients use this endpoint for workspace autocompletion, detached `AgentState` indicators, and triggering `POST /api/sessions/<id>/restart`.
