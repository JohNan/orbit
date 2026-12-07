# Multi-Workspace Orchestration

Orbit enables concurrent multi-project development without the overhead of spinning up individual containers per codebase.

---

## How It Works

Instead of running separate containers for each project, Orbit mounts your root projects directory into `/workspace`. 

```
Host Filesystem                    Orbit Container (/workspace)
~/projects/
├── backend-api/         ───►      /workspace/backend-api  (tmux: agy_backend_api)
├── frontend-web/        ───►      /workspace/frontend-web (tmux: agy_frontend_web)
└── mobile-kmp/          ───►      /workspace/mobile-kmp   (tmux: agy_mobile_kmp)
```

When a user opens a new tab in Orbit:
1. The frontend queries `GET /api/workspaces` from `workspace_api.js` to list existing directories.
2. When a tab named `backend-api` is selected, Orbit connects to `ws://localhost:7681/ws?arg=backend-api&arg=agy`.
3. `session_entrypoint.sh` calculates a normalized tmux session name (`agy_backend_api`).
4. If the session already exists, Orbit seamlessly re-attaches (`tmux attach-session -t agy_backend_api`).
5. If the session does not exist, Orbit spawns a new detached tmux session, changes directory to `/workspace/backend-api`, scopes the environment tokens, and executes the selected CLI tool.

---

## Persistent Sessions

Because sessions run inside background `tmux` instances:
- **Zero Loss on Tab Closure**: Closing a tab or browser window does not terminate the background process.
- **Cross-Device Handoff**: You can begin a task in the Web UI on your desktop, leave your desk, and reattach to the exact same terminal on the Android app.
- **Concurrent Execution**: Long builds or agent refactorings in Tab 1 run in parallel with tests in Tab 2.

---

## Container Build & Verification Sandboxing

AI coding agents often need to execute Docker commands (`docker build`, `docker compose up`) to test and verify code changes. Orbit integrates rootless container virtualization partitioned per workspace:

- **Isolated Storage Roots**: Every workspace tab receives a dedicated `CONTAINERS_STORAGE_CONF` configuration pointing to `/home/ubuntu/.local/share/containers_<workspace>`.
- **Zero Cross-Workspace Visibility**: `docker ps` and `docker images` executed in one tab only show containers and images belonging to that specific workspace.
- **Rootless Security**: Workloads run without root privileges or access to the host's `/var/run/docker.sock`, preventing privilege escalation or access to sibling workspaces.

---

## Workspace Discovery REST API

The backend exposes a lightweight REST API on port `7681`:

- **Endpoint**: `GET /api/workspaces`
- **Response**:
```json
{
  "workspaces": [
    { "name": "backend-api", "path": "/workspace/backend-api", "isGit": true },
    { "name": "frontend-web", "path": "/workspace/frontend-web", "isGit": true }
  ]
}
```

The Web UI uses this endpoint for autocompletion in the "Add Workspace" dialog.
