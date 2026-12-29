# Configuration Reference

This page details all available environment variables, configuration parameters, addon composition, and volume mount options for Orbit.

---

## Environment Variables

### Addons, Skills & Overlay (`.env` / Compose)

| Variable | Type | Default | Description |
| :--- | :--- | :--- | :--- |
| `ORBIT_ADDONS` | `string` | `""` | Comma-separated list of runtime addons (`podman`, `mise`, `gh`, `gh-stack`, `node`, `firebase`, `android`, `gradle`, `build-tools`). Transitive dependencies (`firebase` &rarr; `node`, `gh-stack` &rarr; `gh`) are resolved automatically. |
| `ORBIT_SKILLS` | `string` | `""` | Comma-separated list of opt-in workflow skills (`review`, `implement`, `dependabot`). |
| `ORBIT_CONFIG_DIR` | `string` | `~/.config/orbit` | Host directory containing your personal overlay (`persona/AGENTS.md`, `entrypoint.d/`, `compose.override.yml`). |
| `ORBIT_ADD_DIRS` | `string` | `/opt/orbit/addons:/opt/persona` | Colon-separated directories passed by `orbit-server` via `--add-dir` when launching `agy`. |
| `ORBIT_PODMAN_ISOLATION` | `boolean` | `true` | Enables per-workspace isolated `CONTAINERS_STORAGE_CONF` and `XDG_RUNTIME_DIR` partitioning when the `podman` addon is active. |
| `ORBIT_PODMAN_APPARMOR` | `string` | `unconfined` | AppArmor profile applied to the `backend` service by `addons/podman/compose.yml` (`unconfined` or `orbit-podman`). |
| `ORBIT_AUTO_UPDATE` | `boolean` | `true` | Controls background `agy update` (and addon self-updates) on container startup. |
| `ORBIT_TOOL_PERMISSION` | `string` | `always-proceed` | Default `toolPermission` value written to `settings.json` by `scripts/bootstrap-settings.sh`. |
| `WORKSPACE_DIR` | `string` | `~/projects` | Host parent directory mounted to `/workspace` inside the backend container. |
| `BACKEND_PORT` | `number` | `7681` | Host port mapped to `orbit-server`'s primary WebSocket PTY and REST API port (`7681`). |
| `API_PORT` | `number` | `7682` | Host port mapped to `orbit-server`'s compatibility REST API port (`7682`). |
| `FRONTEND_PORT` | `number` | `5173` | Host port mapped to the Orbit Web UI nginx server (`80`). |

### Backend Container (`orbit-server`)

| Variable | Type | Default | Description |
| :--- | :--- | :--- | :--- |
| `GH_ORG_NAME` | `string` | `""` | Target GitHub organization name (or comma-separated list) for automatic PAT scoping. |
| `GH_TOKEN_ORG` | `string` | `""` | Fine-grained or classic GitHub Personal Access Token scoped to organization repos. |
| `GH_TOKEN_PERSONAL` | `string` | `""` | GitHub PAT scoped to personal repositories. |
| `AGY_DEFAULT_MODEL` | `string` | `"Orchestrator (Neon)"` | Default Antigravity CLI model written to `settings.json` on container startup. |
| `ORBIT_AUTH_TOKEN` | `string` | `""` | Optional bearer/auth token required by `orbit-server` for API and WebSocket access. |
| `ORBIT_CORS_ORIGIN` | `string` | `*` | Allowed CORS origin header returned by `orbit-server` REST endpoints. |
| `ORBIT_MAX_SCROLLBACK` | `number` | `1000` | Maximum scrollback lines retained in `:terminal-core` per workspace (`0`–`100000`). |
| `ORBIT_MAX_IMAGE_MB` | `number` | `16` | Maximum memory budget in MiB for cached Kitty Graphics Protocol images per workspace (`0`–`512`). |
| `ORBIT_WS_COMPRESSION` | `boolean` | `true` | Enables WebSocket permessage-deflate compression (`true`/`false`). |
| `ORBIT_DELTA_BUFFER_KB` | `number` | `256` | Size in KiB of the per-workspace delta ring buffer for reconnect hydration (`0`–`4096`). |
| `ORBIT_MAX_SESSIONS` | `number` | `8` | Maximum concurrent workspace sessions before evicting the least-recently-used detached, non-busy session (`0` disables cap, `0`–`100`). |
| `ORBIT_SESSION_IDLE_TIMEOUT_MIN` | `number` | `60` | Minutes before a detached, non-busy session is automatically reaped (`0` disables idle reaping, `0`–`10080`). |

### Web UI Frontend (`frontend`)

| Variable | Type | Default | Description |
| :--- | :--- | :--- | :--- |
| `BACKEND_HOST` | `string` | `backend` | Internal hostname used by the frontend nginx proxy to reach `orbit-server`. |
| `VITE_WS_URL` | `string` | `ws://localhost:7681/ws` | Optional override for local Vite development outside Docker Compose. |
| `VITE_API_URL` | `string` | `http://localhost:7681` | Optional override for local Vite development REST requests. |

---

## Docker Compose Configuration (`docker-compose.yml`)

Orbit tracks a minimal core `docker-compose.yml` and layers addon Compose fragments plus your personal overlay via `COMPOSE_FILE` (generated automatically by `./scripts/orbit-init.sh`):

```yaml
services:
  backend:
    build:
      context: .
      args:
        ORBIT_ADDONS: ${ORBIT_ADDONS:-}
        ORBIT_SKILLS: ${ORBIT_SKILLS:-}
    ports:
      - "127.0.0.1:${BACKEND_PORT:-7681}:7681"
      - "127.0.0.1:${API_PORT:-7682}:7682"
    environment:
      - AGY_DEFAULT_MODEL=${AGY_DEFAULT_MODEL:-}
      - GH_ORG_NAME=${GH_ORG_NAME:-}
      - GH_TOKEN_PERSONAL=${GH_TOKEN_PERSONAL:-}
      - GH_TOKEN_ORG=${GH_TOKEN_ORG:-}
      - ORBIT_ADD_DIRS=${ORBIT_ADD_DIRS:-/opt/orbit/addons:/opt/persona}
      - ORBIT_AUTO_UPDATE=${ORBIT_AUTO_UPDATE:-true}
      - ORBIT_TOOL_PERMISSION=${ORBIT_TOOL_PERMISSION:-always-proceed}
      - ORBIT_AUTH_TOKEN=${ORBIT_AUTH_TOKEN:-}
      - ORBIT_CORS_ORIGIN=${ORBIT_CORS_ORIGIN:-*}
      - ORBIT_MAX_SCROLLBACK=${ORBIT_MAX_SCROLLBACK:-1000}
      - ORBIT_MAX_IMAGE_MB=${ORBIT_MAX_IMAGE_MB:-16}
      - ORBIT_WS_COMPRESSION=${ORBIT_WS_COMPRESSION:-true}
      - ORBIT_DELTA_BUFFER_KB=${ORBIT_DELTA_BUFFER_KB:-256}
      - ORBIT_MAX_SESSIONS=${ORBIT_MAX_SESSIONS:-8}
      - ORBIT_SESSION_IDLE_TIMEOUT_MIN=${ORBIT_SESSION_IDLE_TIMEOUT_MIN:-60}
    volumes:
      - ${WORKSPACE_DIR:-~/projects}:/workspace
      - ~/.gemini:/home/ubuntu/.gemini
      - ${ORBIT_CONFIG_DIR:-~/.config/orbit}/persona:/opt/persona:ro
      - ${ORBIT_CONFIG_DIR:-~/.config/orbit}/entrypoint.d:/opt/orbit/entrypoint.d:ro
    working_dir: /workspace
    restart: unless-stopped

  frontend:
    build: ./frontend
    ports:
      - "127.0.0.1:${FRONTEND_PORT:-5173}:80"
    environment:
      - BACKEND_HOST=${BACKEND_HOST:-backend}
      - BACKEND_PORT=7681
    depends_on:
      - backend
    restart: unless-stopped
```

When addons are enabled, `.env` sets `COMPOSE_FILE` to compose the base file with addon fragments and your personal override:

```ini
COMPOSE_FILE=docker-compose.yml:addons/podman/compose.yml:addons/gh/compose.yml:addons/android/compose.yml:/home/user/.config/orbit/compose.override.yml
```

---

## Mount Volumes Reference

- **`/workspace`**: The primary host project root (`WORKSPACE_DIR`) containing all sub-repositories.
- **`/home/ubuntu/.gemini`**: Host `~/.gemini` directory containing Antigravity CLI auth keys, project state, and user-owned `config/mcp_config.json`.
- **`/opt/persona`** *(read-only)*: Host `${ORBIT_CONFIG_DIR:-~/.config/orbit}/persona` containing your custom `AGENTS.md`.
- **`/opt/orbit/entrypoint.d`** *(read-only)*: Host `${ORBIT_CONFIG_DIR:-~/.config/orbit}/entrypoint.d` containing optional startup `*.sh` hooks.
- **`gh_config` (`/home/ubuntu/.config`)**: Added by `addons/gh/compose.yml` to persist GitHub CLI (`gh`) login state across container rebuilds.
- **`android_home` (`/home/ubuntu/.android`)**: Added by `addons/android/compose.yml` to persist Android CLI auth (`--no-use-keyring`) and ADB keys across rebuilds.
- **`/home/ubuntu/.config/antigravity`** *(optional)*: Add via `~/.config/orbit/compose.override.yml` (see `examples/mcp/figma-oauth.compose.yml`) to share MCP plugin OAuth credentials (`plugin-secrets.json`).

---

## Ubuntu 24.04+ Host AppArmor Note

Ubuntu 24.04+ hosts enforce `kernel.apparmor_restrict_unprivileged_userns = 1`, which restricts user namespace capabilities inside nested rootless Podman containers even when `apparmor=unconfined` is set. When using `addons/podman/compose.yml`, configure one of:

- **Option A (Recommended):** Install `deploy/apparmor/orbit-podman` to `/etc/apparmor.d/orbit-podman`, load it with `sudo apparmor_parser -r /etc/apparmor.d/orbit-podman`, and set `ORBIT_PODMAN_APPARMOR=orbit-podman` in `.env` (which `addons/podman/compose.yml` maps into `security_opt`).
- **Option B (Dev hosts):** Keep `ORBIT_PODMAN_APPARMOR=unconfined` and set `kernel.apparmor_restrict_unprivileged_userns=0` in `/etc/sysctl.d/99-orbit-userns.conf` followed by `sudo sysctl --system`.
