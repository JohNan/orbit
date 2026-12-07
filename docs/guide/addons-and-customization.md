# Addons & Customization

Orbit keeps its core container image minimal—shipping only `orbit-server`, `orbit-hud`, `agy`, `git`, `jq`, `curl`, `unzip`, `gnupg`, and `tini`—while letting you opt into toolchains, workflow skills, personal agent instructions, and MCP servers without modifying tracked repository files.

---

## Modular Runtime Addons (`addons/`)

Enable runtime toolchains via the comma-separated `ORBIT_ADDONS` environment variable in `.env` (or interactively via `./scripts/orbit-init.sh`). Each addon lives under `addons/<name>/` and can contribute build steps, runtime entrypoint hooks, skills (installed into `/opt/orbit/addons`), and Compose fragments (`addons/<name>/compose.yml`).

| Addon | Installs / Configures | Dependencies | Compose Fragment |
| :--- | :--- | :--- | :--- |
| `podman` | Rootless Podman + `podman-docker` + `podman-compose`, per-workspace container storage isolation | — | `addons/podman/compose.yml` (`SYS_ADMIN`, `/dev/fuse`, `/dev/net/tun`, AppArmor) |
| `mise` | `mise` toolchain manager & shell activation | — | — |
| `gh` | GitHub CLI (`gh`) + git credential helper | — | `addons/gh/compose.yml` (`gh_config` volume) |
| `gh-stack` | `github/gh-stack` CLI extension + git `rerere` / `pushDefault` setup | `gh` | — |
| `node` | Node.js 22 LTS (NodeSource) | — | — |
| `firebase` | Global `firebase-tools` (`firebase mcp`) | `node` | — |
| `android` | Installs `chafa` for TUI image preview, persistent `android_home` volume, and `android-debug` skill | — | `addons/android/compose.yml` (`android_home` volume) |
| `gradle` | Non-daemon memory-capped `~/.gradle/gradle.properties` | — | — |
| `build-tools` | `build-essential` (`gcc`, `g++`, `make`, libc headers) | — | — |

### Transitive Dependency Resolution

Addons declare their dependencies so you only need to list top-level features:
- Enabling `firebase` automatically resolves and installs **`node`**.
- Enabling `gh-stack` automatically resolves and installs **`gh`**.

Both `Dockerfile` (at image build time) and `./scripts/orbit-init.sh` (when composing `COMPOSE_FILE`) expand these transitive dependencies consistently.

---

## Opt-In Workflow Skills (`skills/`)

Generic workflow skills live under `skills/` and are selected via `ORBIT_SKILLS` (comma-separated):

- `review`: Dual-mode 5-pillar static audit & PR review workflow.
- `implement`: Autonomous two-cycle plan implementation workflow.
- `dependabot`: Autonomous Dependabot PR verification, conflict resolution, and merge workflow.

Selected skills are bundled into `/opt/orbit/addons/.agents/skills/` and discovered by `agy` automatically via `ORBIT_ADD_DIRS`.

---

## External Personal Overlay (`~/.config/orbit/`)

Your personal instructions, custom boot hooks, and local Docker Compose overrides live outside the Git repository under `ORBIT_CONFIG_DIR` (default: `~/.config/orbit/`):

```text
~/.config/orbit/
├── persona/
│   └── AGENTS.md            # Mounted read-only to /opt/persona/AGENTS.md
├── entrypoint.d/
│   └── *.sh                 # Executed in lexical order on container startup
└── compose.override.yml     # Merged last via COMPOSE_FILE
```

- **`persona/AGENTS.md`**: Mounted read-only into `/opt/persona`. `scripts/bootstrap-settings.sh` loads `/opt/persona/AGENTS.md` into `settings.json` (`systemPrompt` / `system_prompt`) if present, and `orbit-server` passes `ORBIT_ADD_DIRS` (`/opt/orbit/addons:/opt/persona`) as `--add-dir` flags to `agy`.
- **`entrypoint.d/`**: Drop executable shell snippets (`00-custom.sh`, etc.) into `~/.config/orbit/entrypoint.d/` to customize container startup without editing `entrypoint.sh`.
- **`compose.override.yml`**: Add host-specific bind mounts (such as `~/.gitconfig:/home/ubuntu/.gitconfig:ro` or `~/.config/antigravity:/home/ubuntu/.config/antigravity`), extra environment variables, or custom port bindings.

---

## User-Owned MCP Servers (`examples/mcp/`)

`~/.gemini/config/mcp_config.json` and plugin OAuth credentials remain **strictly user-owned**—Orbit never overwrites or injects MCP entries on startup.

Ready-to-use recipes live in `examples/mcp/`:
- `examples/mcp/firebase.json`: Configures `"firebase": { "command": "firebase", "args": ["mcp"] }` paired with `ORBIT_ADDONS=firebase`.
- `examples/mcp/remote-http.json`: Template for remote HTTP/SSE MCP servers (`serverUrl` + `Authorization` header).
- `examples/mcp/figma-oauth.compose.yml`: Snippet for `~/.config/orbit/compose.override.yml` mounting `~/.config/antigravity:/home/ubuntu/.config/antigravity`.

---

## Writing a Custom Addon

To create a new addon `<my-addon>` under `addons/<my-addon>/`:

1. **Metadata (`addon.conf`)**: Declare `NAME`, `DESCRIPTION`, and `DEPENDS` (space/comma-separated dependency names for transitive resolution).
2. **Build script (`install.sh`, optional)**: Executed during the Docker build stage when `<my-addon>` is present in `ORBIT_ADDONS`. Install APT/binary packages cleanly and clean package caches in the same layer.
3. **Runtime hook (`entrypoint.sh`, optional)**: Installed to `/opt/orbit/entrypoint.d/50-<my-addon>.sh` and executed on container boot before `orbit-server` launches (e.g., writing per-user config or verifying CLI extensions).
4. **CLI permissions (`permissions.json`, optional)**: JSON array of `agy` `permissions.allow` entries merged into `settings.json` on startup by `scripts/bootstrap-settings.sh`.
5. **Compose fragment (`compose.yml`, optional)**: Add extra `volumes`, `devices`, `cap_add`, or `security_opt` required by the addon. `./scripts/orbit-init.sh` automatically appends `addons/<my-addon>/compose.yml` to `COMPOSE_FILE` in `.env` when selected.
6. **Skill documentation (`skills/<skill>/SKILL.md`, optional)**: Add agent-facing skill instructions that will be exposed under `/opt/orbit/addons/.agents/skills/` whenever the addon is enabled.
