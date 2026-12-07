# Getting Started with Orbit

This guide walks you through setting up and launching Orbit using Docker Compose.

---

## Prerequisites

Before starting, ensure you have the following installed on your host system:
- **Docker Engine** (24.0 or newer)
- **Docker Compose** (v2.20 or newer)
- *(Optional)* **Node.js 22+** if developing or building the Web UI or VitePress docs locally.
- *(Optional)* **Android SDK & JDK 21** if compiling the Android Companion app.

---

## Quickstart (Docker Compose)

### 1. Clone the Repository

```bash
git clone https://github.com/JohNan/orbit.git
cd orbit
```

### 2. Initialize Your Configuration

Run the interactive setup script to configure `WORKSPACE_DIR`, opt-in runtime addons (`ORBIT_ADDONS`), workflow skills (`ORBIT_SKILLS`), and your external personal overlay (`~/.config/orbit/`):

```bash
./scripts/orbit-init.sh
```

Alternatively, copy `.env.example` to `.env` and edit it directly:

```bash
cp .env.example .env
```

```ini
# Path on host containing your project repositories
WORKSPACE_DIR=/home/user/projects

# Optional runtime addons & workflow skills
ORBIT_ADDONS=podman,mise,gh,gh-stack
ORBIT_SKILLS=review,implement

# (Optional) Automatic PAT token routing
GH_ORG_NAME=my-github-org
GH_TOKEN_PERSONAL=github_pat_11AAAAAA...
GH_TOKEN_ORG=github_pat_11BBBBBB...

# Port bindings
BACKEND_PORT=7681
API_PORT=7682
FRONTEND_PORT=5173
```

### 3. Launch Services

Start the Orbit stack in detached mode:

```bash
docker compose up -d --build
```

This builds and starts two containers:
1. **`backend`** (`orbit-server`): Exposes the WebSocket PTY server and workspace REST API on `http://localhost:7681` (and compatibility API port `7682`).
2. **`frontend`**: Exposes the Vite Web UI on `http://localhost:5173`.

### 4. Access the Orbit Web UI

Open your browser to:

```
http://localhost:5173
```

---

## Validating Your Environment

Once connected:
1. Click the **`+`** icon in the top tab bar.
2. Select or type a folder name mounted inside `/workspace`.
3. `orbit-server` spawns a dedicated persistent PTY session directly for that workspace and attaches immediately (with `:terminal-core` reconnect hydration across tabs and devices).
4. Verify your agent or shell environment:

```bash
# Inside the Orbit terminal:
which agy
git status
```

Next, see [Addons & Customization](/guide/addons-and-customization) to enable extra toolchains, customize your personal `AGENTS.md` in `~/.config/orbit/`, or connect user-owned MCP servers.
