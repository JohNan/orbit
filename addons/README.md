# Orbit Addons Catalog

Modular runtime capabilities opt-in selected at build time via `ORBIT_ADDONS` (or `scripts/orbit-init.sh`).

## Built-In Addons

| Addon | Dependencies | Summary | Provided Hooks / Assets |
| :--- | :--- | :--- | :--- |
| `podman` | — | Rootless Podman (`podman-docker`, `podman-compose`, `fuse-overlayfs`, `slirp4netns`) | `install.sh`, `entrypoint.sh`, `compose.yml`, `skills/docker` |
| `mise` | — | Mise polyglot toolchain manager and task runner | `install.sh`, `permissions.json`, `skills/mise` |
| `gh` | — | GitHub CLI with `gh auth git-credential` helper | `install.sh`, `entrypoint.sh`, `compose.yml`, `permissions.json`, `skills/gh` |
| `gh-stack` | `gh` | GitHub CLI stacked PR extension (`github/gh-stack`) | `install.sh`, `entrypoint.sh`, `skills/gh-stack` |
| `node` | — | Node.js 22.x and npm via NodeSource | `install.sh` |
| `firebase` | `node` | Global `firebase-tools` CLI | `install.sh` |
| `android` | — | `chafa` terminal previewer and `~/.android` persistence | `install.sh`, `entrypoint.sh`, `compose.yml`, `skills/android-debug` |
| `gradle` | — | Container-safe `~/.gradle/gradle.properties` memory caps | `entrypoint.sh` |
| `build-tools` | — | `build-essential` C/C++ toolchain | `install.sh` |

## Custom Addon Contract

Create a subdirectory `addons/<name>/` containing:

1. **`addon.conf`** (required):
   ```ini
   NAME="<name>"
   DESCRIPTION="One-line summary"
   DEPENDS="dep1 dep2"
   ```
   `DEPENDS` accepts space- or comma-separated addon names; `scripts/install-addons.sh` resolves transitive dependencies topologically.
2. **`install.sh`** (optional): Executed as `root` during `docker build`.
3. **`entrypoint.sh`** (optional): Installed to `/opt/orbit/entrypoint.d/50-<name>.sh` (`chmod 755`) and executed on container startup before `orbit-server` launches.
4. **`permissions.json`** (optional): JSON array of strings merged into `permissions.allow` in `settings.json` by `scripts/bootstrap-settings.sh`.
5. **`compose.yml`** (optional): Compose fragment chained into `COMPOSE_FILE` by `scripts/orbit-init.sh` (capabilities, devices, volumes).
6. **`skills/`** (optional): Skill directories copied into `/opt/orbit/addons/.agents/skills/`.
