---
name: docker
description: Guidelines and instructions for running containerized builds, integration tests, and multi-service stacks using Docker and Docker Compose inside Orbit. Triggers when executing docker commands, testing Dockerfiles, running compose environments, or debugging container workflows.
---

# Docker & Container Helper (`docker`)

Orbit provides rootless container virtualization using Podman with a transparent `docker` and `docker compose` CLI compatibility layer (`podman-docker` and `podman-compose`). Workloads execute unprivileged with user namespace UID mapping.

---

## 1. Runtime Environment & Isolation Architecture

- **Underlying Engine**: Rootless Podman via `podman-docker` drop-in wrapper.
- **Per-Workspace Sandboxing**: The session is dynamically configured with `CONTAINERS_STORAGE_CONF` pointing to `/home/ubuntu/.local/share/containers_<workspace>` and `XDG_RUNTIME_DIR=/tmp/run_containers_<workspace>`.
- **Zero Cross-Workspace Visibility**: Container instances (`docker ps`), local images (`docker images`), and volumes generated in this workspace are strictly isolated from all other workspaces.
- **Rootless Security**: Inner containers run mapped to unprivileged user `ubuntu` (UID 1000). Host daemon sockets (`/var/run/docker.sock`) are not mounted or required.

---

## 2. Best Practices & Operational Rules

### 2.1 Always Clean Up Ephemeral Containers
Avoid accumulating dangling containers that consume workspace disk quota:
```bash
# Always use --rm for one-off tasks, linters, or compilation runs
docker run --rm -v "$(pwd):/app" -w /app node:22-alpine npm test
```

### 2.2 Docker Compose Verification Cycles
When spinning up multi-service stacks for integration testing, ensure resources and networks are torn down upon completion:
```bash
# Start background services
docker compose up -d

# Run verification / test suites
# ...

# Always tear down and prune test volumes
docker compose down -v
```

### 2.3 Port Bindings in Rootless Mode
- Because workloads run unprivileged, avoid binding to privileged host ports (<1024) without mapping:
  - Prefer mapping to unprivileged ports (>=1024), e.g., `-p 8080:80` instead of `-p 80:80`.
  - For intra-stack service communication in Compose, use standard service DNS names (e.g. `http://db:5432`) without exposing host ports.

### 2.4 Volume Mounts
Always use relative paths or workspace-rooted paths for bind mounts:
```bash
docker run --rm -v "$(pwd):/workspace:z" -w /workspace <image> <command>
```
*Tip: When SELinux is active or volume permissions require relabeling, append `:z` to the bind mount.*

### 2.5 Orchestrator Execution & Concurrency
- **Plan Mode vs. Executor Turn:** Read-only diagnostics (`docker info`, `docker ps`, `docker system df`) are safe during `Orchestrator (Neon)` read-only Plan Mode; mutating builds and containers (`docker build`, `docker run`, `docker compose up`) execute on the Orchestrator Executor turn after `exit_plan_mode`.
- **Centralized Builds:** Run container builds centrally on the Executor (or in isolated worktrees) rather than concurrently from overlapping edit-only leaf subagents.

---

## 3. Diagnostic & Troubleshooting Commands

```bash
# Verify nested rootless container prerequisites (AppArmor profile & devices)
cat /proc/self/attr/current
ls -la /dev/fuse /dev/net/tun

# Check container runtime info and storage root
docker info

# List active containers in current workspace
docker ps

# Inspect disk utilization within the workspace container store
docker system df

# Prune unused dangling containers and anonymous volumes
docker system prune -f --volumes
```
