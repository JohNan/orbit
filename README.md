# Orbit - Headless Workspace & Terminal Companion

[![Documentation](https://img.shields.io/badge/docs-GitHub%20Pages-blue?style=flat-square)](https://johnan.github.io/orbit/)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)

This project sets up the full-stack architecture for **Orbit**, a headless development environment and terminal companion consisting of a Dockerized backend session orchestrator and custom multiplatform frontends (WebGL Web UI & Native Android App) supporting agent CLIs (e.g., `agy` or custom shells).


> [!WARNING]
> **SECURITY DISCLAIMER**: This application exposes a headless terminal console over raw WebSockets with direct shell access to your backend container. Do **NOT** expose this service publicly to the internet. Doing so allows unauthenticated users to execute arbitrary commands on your workspace. Always run this service bound to `localhost` or behind an encrypted, authenticated private network (such as a VPN or SSH tunnel).

## Prerequisites

- [Docker](https://docs.docker.com/get-docker/)
- [Docker Compose](https://docs.docker.com/compose/install/)

## Services

### Backend

The backend is a slim, modular Dockerized environment based on Ubuntu 26.04. The core image ships the coding agent CLI (`agy`), `git`, `jq`, `curl`, `chafa`, **`orbit-server`** (`/usr/local/bin/orbit-server`), and **`orbit-hud`** (`/usr/local/bin/orbit-hud`). Additional toolchains and workflows are opt-in via **`addons/`** (`podman`, `mise`, `gh`, `gh-stack`, `node`, `firebase`, `android`, `gradle`, `build-tools`) and **`skills/`** (`review`, `implement`, `dependabot`), while personal instructions, hooks, and MCP configurations live in an external host overlay (`~/.config/orbit/` via `ORBIT_CONFIG_DIR`).

`orbit-server` (`backend/server/`) is a single native Kotlin/Native daemon replacing `ttyd`, `tmux`, `kitty-tmux-shim`, `session_entrypoint.sh`, and `workspace_api.js`. It manages **1 persistent PTY per workspace** directly, serves the WebSocket PTY endpoint (`/ws` using the `tty` subprotocol) and REST workspace/control API (`/api/workspaces`, `/api/agent-status`, session restart endpoints), performs `:terminal-core` reconnect hydration, and reports detached `AgentState` per workspace in `/api/workspaces`. `orbit-hud` (`backend/hud/`) renders `agy` statusline and terminal title updates.

### Frontend & Clients

- **Orbit Web UI (`frontend/`)**: A Vite + TypeScript web application powered by `@xterm/xterm` with WebGL GPU acceleration (`@xterm/addon-webgl`), automatic 2D canvas fallback, dynamic workspace tabs, customizable themes, responsive design, and active WebSocket heartbeat keep-alives. Dockerized for standalone or compose deployment.
- **Orbit Android App (`android-app/`)**: A native Android companion app built with Jetpack Compose, MVVM architecture, and Ktor WebSockets. Consumes Kotlin Multiplatform terminal emulator libraries (`io.github.johnan:terminal-core` and `terminal-ui`) for low-allocation canvas rendering, touch-scroll wheel disambiguation, native text selection handles, multi-line paste protection, `:terminal-core` reconnect hydration, detached `AgentState` indicators, and a **Restart Session** action.
- **Orbit Terminal TUI App (`tui-app/`)**: A lightweight native terminal user interface (TUI) client for macOS and Linux built with Kotlin Multiplatform and `:terminal-tui`. Features differential ANSI rendering, dynamic multi-workspace tabs, non-active attention and detached `AgentState` indicators, `:terminal-core` reconnect hydration, modal configuration dialogs, **Restart Session** actions, and Leader-key (`Ctrl+O`) command dispatch.

## Architecture & Codebase Layout

The project files are modularized for clarity and maintainability:

*   **[`backend/server/`](backend/server/) (`orbit-server`)**: Native Kotlin/Native backend daemon compiled to `/usr/local/bin/orbit-server`. Owns 1 persistent PTY per workspace, resolves Git remotes to scope personal/organization PAT tokens, passes `ORBIT_ADD_DIRS` (`/opt/orbit/addons:/opt/persona`) to `agy`, exports `CLI_GRAPHICS=kitty`, tracks screen state in `:terminal-core` for reconnect hydration, reports detached `AgentState` in `/api/workspaces`, and handles session restart control requests.
*   **[`backend/hud/`](backend/hud/) (`orbit-hud`)**: Native Kotlin/Native CLI compiled to `/usr/local/bin/orbit-hud`, providing `statusline` and `title` subcommands for `agy`.
*   **[`Dockerfile`](Dockerfile) & [`docker-compose.yml`](docker-compose.yml)**: Slim 2-stage core container build (Stage 1 compiles `orbit-server` and `orbit-hud`; Stage 2 installs Ubuntu 26.04 base packages, `agy` CLI, and selected `ORBIT_ADDONS`/`ORBIT_SKILLS`) paired with a tracked minimal Compose definition.
*   **[`addons/`](addons/) & [`skills/`](skills/)**: Self-contained, opt-in runtime toolchains (`podman`, `mise`, `gh`, `gh-stack`, `node`, `firebase`, `android`, `gradle`, `build-tools`) with optional Compose fragments (`addons/*/compose.yml`) and entrypoint hooks, plus opt-in workflow skills (`review`, `implement`, `dependabot`).
*   **[`scripts/orbit-init.sh`](scripts/orbit-init.sh) & [`scripts/bootstrap-settings.sh`](scripts/bootstrap-settings.sh)**: Interactive/non-interactive initializer that writes `.env`, seeds `~/.config/orbit/` (`ORBIT_CONFIG_DIR`), and composes `COMPOSE_FILE`; plus jq-based startup plumbing (`bootstrap-settings.sh`) that configures `settings.json`, `orbit-hud`, and trusted workspaces without Node.js.
*   **[`entrypoint.sh`](entrypoint.sh)**: Handles container boot permissions, runs `scripts/bootstrap-settings.sh`, executes enabled addon entrypoint hooks and host `~/.config/orbit/entrypoint.d/*.sh` scripts, and launches `/usr/local/bin/orbit-server` as `ubuntu`.
*   **[`examples/mcp/`](examples/mcp/)**: Recipes for user-owned `~/.gemini/config/mcp_config.json` entries and OAuth credential mounts via `~/.config/orbit/compose.override.yml`.
*   **[`frontend/src/main.ts`](frontend/src/main.ts)**: Frontend application entrypoint containing the xterm.js settings, tab handling, theme options, and WebSocket keep-alive loops.

## Downloads & Pre-Built Releases

Pre-built binaries, APKs, and checksums are published on [GitHub Releases](https://github.com/JohNan/orbit/releases):

| Asset | Filename | Notes |
| :--- | :--- | :--- |
| **Android Companion APK** | `orbit-android-v<version>.apk` | Signed, R8-minified (`minSdk 29`) |
| **Orbit TUI Client** | `orbit-tui-v<version>-{macos-arm64,macos-x64,linux-x64}.tar.gz` | Standalone native binary |
| **Orbit Backend Binaries** | `orbit-backend-v<version>-{linux-x64,linux-arm64}.tar.gz` | `orbit-server` + `orbit-hud` |
| **Orbit Web UI Static Bundle** | `orbit-web-v<version>.tar.gz` | Production static bundle |
| **Checksums** | `SHA256SUMS.txt` | SHA-256 verification checksums |

Multi-arch container images are published to GitHub Container Registry (GHCR):

```bash
docker pull ghcr.io/johnan/orbit-backend:latest
docker pull ghcr.io/johnan/orbit-frontend:latest
```

Pre-release track tags (`:alpha`, `:beta`, `:rc`, `:snapshot`) are published separately and do not overwrite `:latest`.

## Quickstart & Running the Application

Run the interactive setup wizard to choose your workspace directory, runtime addons (`ORBIT_ADDONS`), workflow skills (`ORBIT_SKILLS`), and personal overlay directory (`ORBIT_CONFIG_DIR`, default `~/.config/orbit`):

```bash
./scripts/orbit-init.sh
docker compose up -d --build
```

Or copy `.env.example` to `.env`, configure `WORKSPACE_DIR` and `ORBIT_ADDONS`, and start the minimal stack directly:

```bash
cp .env.example .env
docker compose up -d --build
```

This builds and starts:
- **`backend`** (`orbit-server`): Exposes WebSocket PTY on port `7681` and REST/compat API on port `7682`.
- **`frontend`**: Exposes the Orbit Web UI on port `5173`.

## Modular Addons, Skills & Personal Overlay (`~/.config/orbit/`)

Orbit separates core container infrastructure from optional toolchains and personal agent configuration:

- **Runtime Addons (`ORBIT_ADDONS`)**: Comma-separated list chosen from `podman`, `mise`, `gh`, `gh-stack`, `node`, `firebase`, `android`, `gradle`, and `build-tools` (with automatic dependency resolution such as `firebase` &rarr; `node` and `gh-stack` &rarr; `gh`). Addon skills are mounted/copied into `/opt/orbit/addons`.
- **Opt-In Workflow Skills (`ORBIT_SKILLS`)**: Comma-separated list from `review`, `implement`, and `dependabot`.
- **External Personal Overlay (`ORBIT_CONFIG_DIR`, default `~/.config/orbit/`)**: Stores your host-owned `persona/AGENTS.md` (mounted read-only to `/opt/persona`), custom startup scripts in `entrypoint.d/*.sh`, and Compose customizations in `compose.override.yml`.
- **User-Owned MCPs (`examples/mcp/`)**: `~/.gemini/config/mcp_config.json` and plugin OAuth secrets remain strictly user-owned. Pair `ORBIT_ADDONS` (e.g., `firebase`, `node`) with recipes in [`examples/mcp/`](examples/mcp/README.md).

See the [Addons & Customization Guide](docs/guide/addons-and-customization.md) for full details.

## Running Multiple Workspaces / Sessions

You can work on multiple codebases (workspaces) concurrently. Instead of spinning up multiple containers, you can run a **single stack** and mount your parent directory containing all your projects (e.g., `~/projects` or `~/git-clones`) to `/workspace`.

1. Set `WORKSPACE_DIR=~/projects` in `.env` (or configure it during `./scripts/orbit-init.sh`).
2. Run `docker compose up -d --build`.
3. Open `http://localhost:5173` in your browser.
4. Click the **`+`** button in the top tab bar.
5. Type the folder name of the project you want to open (e.g., `my-project`).
6. A new tab will be created. `orbit-server` will automatically provision or reuse a dedicated Antigravity local project under `~/.gemini/config/projects/<uuid>.json` for the workspace and initialize a dedicated persistent PTY session (1 PTY per workspace) launching `agy --project <id> --continue` with `--add-dir` entries from `ORBIT_ADD_DIRS` (default `/opt/orbit/addons:/opt/persona`) inside `/workspace/my-project`.
7. You can switch between active workspace tabs instantly; `:terminal-core` reconnect hydration restores the terminal buffer upon reattach, and detached `AgentState` remains visible in `/api/workspaces`.

> [!NOTE]
> After upgrading from an older version, clear `~/.gemini/antigravity-cli/cache/last_conversations.json` once so pre-existing workspaces migrate off `default-cli-project` into their provisioned workspace projects.

## GitHub CLI Authentication Inside the Container

Enable the `gh` (and optionally `gh-stack`) addon via `ORBIT_ADDONS=gh,gh-stack` to install GitHub CLI support. To commit, push, or clone repositories inside the container, choose between two authentication strategies:

### Strategy 1: Fully Automated Token Injection (Recommended)

You can define your personal and organization fine-grained GitHub Personal Access Tokens (PATs) and your organization name directly in `.env`:

1.  Generate two fine-grained PAT tokens on GitHub:
    *   **Personal PAT**: Scoped to your personal repositories.
    *   **Organization PAT**: Scoped to the organization's repositories (e.g. `your-org`).
2.  Define them in `.env`:
    ```ini
    GH_TOKEN_PERSONAL=github_pat_your_personal_token
    GH_TOKEN_ORG=github_pat_your_org_token
    GH_ORG_NAME=your-org
    ```
3.  Restart your containers (`docker compose up -d`).

**How it works:**
*   On session creation, `orbit-server` inspects each workspace's active Git remote URL and workspace name. If it matches the organization defined in `GH_ORG_NAME`, it automatically injects and exports the `GH_TOKEN_ORG` PAT inside that workspace's PTY session. Otherwise, it defaults to your `GH_TOKEN_PERSONAL` PAT.
*   The `gh` addon entrypoint configures Git to use the `gh` credential helper, enabling seamless HTTPS git actions (`git push`, `git pull`) out-of-the-box.

---

### Strategy 2: Isolated Manual Login per Workspace (Fallback)

If you do not define the environment variables above, you can log in manually inside each workspace's terminal. The config files are fully isolated per workspace tab so they will not overwrite each other during concurrent sessions:

1.  Open the workspace terminal.
2.  Run `gh auth login` and follow the prompts.
3.  Credentials persist inside the `gh_config` named volume provided by `addons/gh/compose.yml` (automatically included in `COMPOSE_FILE` by `orbit-init.sh`). To also share host MCP plugin secrets (`~/.config/antigravity`), add the volume mount in `~/.config/orbit/compose.override.yml` (see [`examples/mcp/figma-oauth.compose.yml`](examples/mcp/figma-oauth.compose.yml)).

## Docker & Container Execution for AI Agents

Enabling the `podman` addon (`ORBIT_ADDONS=podman`) configures **Rootless Podman** with a transparent `docker` and `docker compose` CLI compatibility layer (`podman-docker` and `podman-compose`). This allows AI coding agents (such as `agy`) to build images, launch test containers, and verify multi-container stacks directly from inside the terminal.

### Per-Workspace Sandboxing
To prevent cross-contamination and resource collisions across concurrent workspaces:
- Each workspace session is dynamically partitioned with its own isolated container storage graph (`CONTAINERS_STORAGE_CONF`) and runtime directory (`XDG_RUNTIME_DIR`).
- Container lists (`docker ps`), local images (`docker images`), and volumes generated in Workspace A remain completely isolated from Workspace B.
- No central host root daemon is exposed, maintaining unprivileged boundary isolation.

### Host Compose Configuration
Including `addons/podman/compose.yml` (done automatically by `./scripts/orbit-init.sh` when `podman` is enabled) adds the required capability, device, and security mappings for nested unprivileged namespaces and rootless networking (`SYS_ADMIN`, `/dev/fuse`, `/dev/net/tun`, `seccomp=unconfined`, and `apparmor=${ORBIT_PODMAN_APPARMOR:-unconfined}`).

#### Ubuntu 24.04+ Host AppArmor Requirement
Ubuntu 24.04+ hosts enforce `kernel.apparmor_restrict_unprivileged_userns = 1`, which restricts user namespace capabilities inside nested rootless containers even under `apparmor=unconfined`. Choose one of:
- **Option A (Recommended — Preserves Host Hardening):** Install the bundled AppArmor 4.0 profile on the host and set `ORBIT_PODMAN_APPARMOR=orbit-podman` in `.env`:
  ```bash
  sudo install -m 644 deploy/apparmor/orbit-podman /etc/apparmor.d/orbit-podman
  sudo apparmor_parser -r /etc/apparmor.d/orbit-podman
  ```
- **Option B (Dedicated Dev Hosts):** Keep `ORBIT_PODMAN_APPARMOR=unconfined` and disable the host sysctl:
  ```bash
  echo 'kernel.apparmor_restrict_unprivileged_userns=0' | sudo tee /etc/sysctl.d/99-orbit-userns.conf
  sudo sysctl --system
  ```

## Native `agy` Artifact Graphics (`CLI_GRAPHICS=kitty`)

Orbit's backend (`orbit-server`) and native clients (**Orbit Android** and **Orbit TUI**) support the **Kitty Graphics Protocol** with **Unicode Placeholders (`U=1` / `U+10EEEE`)**:

- Each workspace PTY created by `orbit-server` automatically exports `CLI_GRAPHICS=kitty` and streams raw PTY I/O directly without `tmux` or `kitty-tmux-shim`.
- When inspecting artifacts in `agy`, vector **Mermaid diagrams**, **LaTeX math equations**, and **embedded Markdown/media images** (`![caption](/abs/path.png)`) are rasterized to PNG and written to the PTY using `U=1` virtual placements (`\x1b_Ga=p,U=1,...\x1b\\`) paired with `U+10EEEE` character cells.
- Kitty Graphics Protocol APC sequences flow directly through `orbit-server` to connected clients with zero DCS passthrough wrapping.

## Remote Android Debugging (`android device remote`)

When the `android` (and optionally `gradle`) addon is enabled (`ORBIT_ADDONS=android,gradle`), Orbit supports on-demand remote Android device debugging via `android device remote` (Firebase Android Device Streaming over ADB-over-SSL) without requiring `/dev/kvm` or local emulator overhead:

- **One-Time Headless Login:** Run `mise exec -- android auth login --no-use-keyring` inside a workspace session. Auth state and ADB RSA keys in `/home/ubuntu/.android` persist across container rebuilds via the `android_home` volume in `addons/android/compose.yml`.
- **Strict-Necessity Policy:** Only reserve a remote device when static code inspection and unit tests (`./gradlew testDebugUnitTest`) are insufficient (e.g., live `logcat` diagnostics or unexplained runtime/UI behavior), and always remove reservations immediately after use (`android device remote remove <reservation-id> --project <gcp-project-id>`).
- **Viewing Progress:**
  - **Orbit Android:** Embed `android screen capture --annotate` PNGs in artifacts (`![caption](/abs/path.png)`) for inline rendering via `CLI_GRAPHICS=kitty`.
  - **Orbit TUI:** Preview screenshots inline in TrueColor with `chafa -f symbols --size 60x30 /tmp/android-screen.png`, or forward ADB over SSH (`ssh -L 5037:127.0.0.1:5037 <host>`) and launch local `scrcpy`.

## Frontend UI Features & Customizations

The Web UI comes equipped with several premium features to enhance usability:

*   **GPU-Accelerated WebGL Rendering**: High-speed, smooth rendering powered by `@xterm/addon-webgl` (GPU) with automatic 2D canvas fallback.
*   **Active WebSocket Keep-Alive**: Emits automatic heartbeat ping packets every 30 seconds to prevent reverse-proxies or load-balancers from silently dropping idle terminal sessions.
*   **Auto-Copy Selection**: Highlighted text in the terminal is automatically copied directly to your system clipboard without needing manual mouse or keyboard copy actions.
*   **Settings Dialog**: Access the gear icon (`⚙️`) in the header to:
    *   Change Terminal Theme (Supports **GitHub Dark**, **Dracula**, **Nord**, and **One Dark**).
    *   Adjust Font Size dynamically (restores last size via `localStorage`).
*   **Responsive Layouts**: Designed to adapt perfectly to extremely narrow displays (such as the Samsung Galaxy Fold 5 front screen) by collapsing controls into a modal settings dialog and resizing tabs to maximize screen space.

## Native Android Companion App (`android-app/`)

The repository includes a native Android companion application built with modern Android standards:

*   **Kotlin Multiplatform Emulation**: Consumes `io.github.johnan:terminal-core` and `io.github.johnan:terminal-ui` (`1.0.6`) for hardware-accelerated Compose Multiplatform canvas rendering.
*   **Kitty Graphics Protocol & Unicode Placeholders (`U=1`)**: Full support for inline terminal images via the Kitty Graphics Protocol (`\x1b_G...;\x1b\\`), including RGB/RGBA/PNG decoding, RFC 1950/1951 zlib decompression (`o=z`), pixel-geometry reporting (`CSI 14 t` / `CSI 16 t`), and Unicode Placeholders (`U+10EEEE`) streamed directly through `orbit-server`.
*   **Touch Scroll Disambiguation**: Configures `touchScrollSendsWheelOnly = true` to translate vertical finger drags directly into pure mouse wheel up/down events inside terminal TUIs (`agy`, `vim`, `less`) without triggering selection traps.
*   **Reconnect Hydration, Detached `AgentState`, & Restart Session**: Receives `:terminal-core` reconnect hydration frames from `orbit-server` on attach, surfaces detached `AgentState` from `/api/workspaces`, and provides a **Restart Session** action to recycle a workspace PTY cleanly.
*   **Touch Text Selection**: Native drag handles with two-tap selection workflow, macro selection helpers, and copy-mode overlay for selecting and copying terminal buffer regions to the Android system clipboard.
*   **Tapjacking & Injection Protection**: Multi-line clipboard pastes trigger an interactive `PasteConfirmDialog` displaying monospace syntax preview and character count before dispatching to the PTY.
*   **Ktor WebSocket Client**: Connects to `wss://<host>/ws?arg=<workspace>&arg=agy` using the `Sec-WebSocket-Protocol: tty` subprotocol with automatic reconnect and ping/pong keep-alives.

### Building & Testing Android App Locally

```bash
cd android-app

# Format Kotlin sources
mise exec -- ./gradlew ktlintFormat

# Run unit test suite
mise exec -- ./gradlew testDebugUnitTest

# Assemble debug APK
mise exec -- ./gradlew assembleDebug
```

---

## Native Terminal TUI Companion (`tui-app/`)

Orbit includes a native terminal user interface (TUI) companion engineered in pure Kotlin Multiplatform. It communicates directly with the Orbit WebSocket and discovery API, providing a responsive terminal workflow inside any standard ANSI terminal emulator without requiring a browser or desktop UI.

### Features

- **Low-Allocation Differential ANSI Renderer**: Converts `TerminalScreenState` into TrueColor SGR escape sequences with delta caching and synchronized terminal updates (`\u001b[?2026h`), minimizing serial redraw overhead.
- **Dynamic Multi-Workspace Tabs**: Manage concurrent workspaces across individual tabs with real-time status dots (`●` connected, `◌` connecting, `✖` disconnected/failed) and `:terminal-core` reconnect hydration when switching or reattaching.
- **Attention Badges & Detached `AgentState`**: Non-active background tabs display attention indicators (`🔔 ` / `!`) when terminal bells or OSC notifications fire, alongside detached `AgentState` awareness from `/api/workspaces`. Switching to the tab immediately clears the indicator.
- **Session Control & Restart Session**: Supports reconnecting and invoking **Restart Session** to reset a workspace PTY cleanly inside `orbit-server`.
- **Modal Dialogs**: Centered modal overlays for adding workspaces (with automatic `/api/workspaces` REST discovery) and editing server endpoints / credentials without triggering disk I/O on every keystroke.
- **Mouse Support**: Row 0 click hit-testing switches tabs, opens the Add Workspace modal `[+]`, or launches Settings `[⚙]`. Monospace mouse wheel scrolling is forwarded to remote PTY sessions.

### Keyboard Shortcuts & Leader Key

Orbit TUI features a `tmux`-style modal **Leader Key** workflow (`Ctrl+O`):

| Key Sequence | Action |
| :--- | :--- |
| `Ctrl+O` | **Arm Leader Mode** (status bar illuminates with amber prompt) |
| `Ctrl+O` &rarr; `n` | Open **Add Workspace** modal (triggers `/api/workspaces` discovery) |
| `Ctrl+O` &rarr; `s` | Open **Settings** modal (server URL, auth credentials, theme) |
| `Ctrl+O` &rarr; `x` | Close active workspace tab |
| `Ctrl+O` &rarr; `t` / `Tab` / `Right` | Switch to **next** workspace tab |
| `Ctrl+O` &rarr; `p` / `Left` | Switch to **previous** workspace tab |
| `Ctrl+O` &rarr; `1` .. `9` | Switch directly to workspace tab by index |
| `Ctrl+O` &rarr; `r` | Reconnect active workspace WebSocket session |
| `Ctrl+O` &rarr; `q` | Disconnect all sessions and **quit** Orbit TUI |
| `Ctrl+O` &rarr; `Ctrl+O` | Send literal `Ctrl+O` (`\u000f`) to terminal application |
| `Alt+1` .. `Alt+9` | Fast tab switching without arming leader mode |
| `Shift+PageUp` / `Shift+PageDown` | Scroll terminal viewport scrollback history |

### Command-Line Usage

```text
Usage:
  orbit-tui [options]

Options:
  -u, --url <url>               WebSocket server URL (e.g. ws://localhost:7681)
      --user <user>             HTTP Basic Auth username
      --pass, --password <pass> HTTP Basic Auth password
  -w, --workspace <id>          Initial workspace ID to open
  -t, --theme <theme>           Color theme (orbit-dark, github-dark, dracula, nord, one-dark)
  -h, --help                    Show this help message and exit

Environment Variables:
  ORBIT_WS_URL                  Default server URL
  ORBIT_USER                    Default HTTP Basic Auth username
  ORBIT_PASSWORD                Default HTTP Basic Auth password
  ORBIT_THEME                   Default color theme
```

### Building & Running TUI Locally

```bash
cd tui-app

# Format & lint check
mise exec -- ./gradlew ktlintCheck

# Run unit test suite (JVM + macOS Native)
mise exec -- ./gradlew jvmTest macosArm64Test

# Build release native binary for your platform
mise exec -- ./gradlew linkReleaseExecutableMacosArm64   # macOS Apple Silicon (M1/M2/M3/M4)
mise exec -- ./gradlew linkReleaseExecutableMacosX64     # macOS Intel
mise exec -- ./gradlew linkReleaseExecutableLinuxX64     # Linux X64
```

#### What is `.kexe` and how do I launch it?
When Kotlin/Native compiles a standalone native binary on macOS or Linux, Gradle names the output file `orbit-tui.kexe` (**K**otlin **Exe**cutable) inside `tui-app/build/bin/<target>/releaseExecutable/`.

Despite the `.kexe` extension, it is a **standard standalone native Mach-O (macOS) / ELF (Linux) machine-code executable** that requires **no JVM or runtime installed**. You can launch it directly or copy it into your `PATH` without the extension:

```bash
# Run directly from the build output
./tui-app/build/bin/macosArm64/releaseExecutable/orbit-tui.kexe --url ws://localhost:7681

# Or install it onto your PATH as `orbit-tui`
mkdir -p ~/.local/bin
cp ./tui-app/build/bin/macosArm64/releaseExecutable/orbit-tui.kexe ~/.local/bin/orbit-tui
chmod +x ~/.local/bin/orbit-tui
orbit-tui --url ws://localhost:7681
```

---

## Development: Linting, Formatting, and CI Validation

To maintain code quality across Backend Server, Web UI, Android, and TUI targets:

### Backend Server Checks
```bash
cd backend
mise exec -- ./gradlew ktlintCheck jvmTest linuxX64Test linkReleaseExecutableLinuxX64
```

### Frontend Checks
```bash
cd frontend
npm run lint
npm run format
npm run build
```

### CI Validation & Build Workflows
GitHub Actions workflows in `.github/workflows/`:
1. **CI Gate** (`ci-gate.yml`): Central PR gatekeeper that dynamically detects changed component paths and orchestrates reusable validation workflows on `ubuntu-latest` runners.
2. **Validate Web UI Project** (`validate.yml`): Reusable workflow running Prettier, ESLint, and Vite production builds on `ubuntu-latest` runners when `frontend/` or `docs/` change.
3. **Android Lint & Test** (`android-lint-test.yml`): Reusable workflow running `ktlintCheck` and `testDebugUnitTest` against SDK 36 on `ubuntu-latest` runners when `android-app/` changes.
4. **Android Debug Build** (`android-debug.yml`): Reusable workflow assembling debug APK on `ubuntu-latest` runners when `android-app/` changes, uploading the artifact for review.
5. **TUI App Lint & Test** (`tui-lint-test.yml`): Reusable workflow running `ktlintCheck`, `jvmTest`, and `compileKotlinLinuxX64` on `ubuntu-latest` runners with composite `kmp-terminal-emulator` resolution when `tui-app/` changes.
6. **Server Lint & Test** (`server-lint-test.yml`): Reusable workflow running `ktlintCheck`, `jvmTest`, `linuxX64Test`, and `linkReleaseExecutableLinuxX64` on `ubuntu-latest` runners with composite `kmp-terminal-emulator` resolution when `backend/`, `Dockerfile`, `entrypoint.sh`, `scripts/`, `addons/`, or `server-lint-test.yml` change.
7. **Build macOS TUI Binary** (`tui-macos-build.yml`): Manually triggered (`workflow_dispatch`) workflow that compiles the release `macosArm64` native executable (`orbit-tui`), uploads the `orbit-tui-macos-arm64` artifact, and publishes the download link, SHA-256 checksum, and launch commands to the GitHub Actions workflow summary.



