# Frequently Asked Questions (FAQ)

---

### What is the relationship between AGY and Orbit?
**AGY** is the agentic AI coding CLI and persona engine developed for automated multi-step development. **Orbit** is the full-stack headless workspace orchestrator, Web UI, and Android companion suite designed to host and manage AGY (and other agents like Claude Code) across any device.

---

### How does Orbit differ from standard SSH or VS Code Server?
- **Lightweight & Terminal-Centric**: Orbit does not run a heavy Electron/Node IDE server. It delivers raw, ultra-responsive WebGL/Compose terminal buffers.
- **Multiplexed tmux Engine**: Automatic per-workspace tmux session lifecycle management with persistence across disconnects.
- **Smart Git PAT Routing**: Dynamic credential injection depending on repository ownership.
- **Dedicated Android Companion**: Native Jetpack Compose terminal interface with mobile-optimized touch gesture handling and paste protection.

---

### Can I run Orbit on a remote cloud instance (VPS)?
Yes. Deploy Orbit on your VPS using Docker Compose. For security, never open port `7681` to the public. Connect via **Tailscale**, **WireGuard**, or an **SSH tunnel** (`ssh -L 5173:localhost:5173 -L 7681:localhost:7681 user@vps`).

---

### Why is my Android app showing a black screen or failing to connect?
1. Ensure the backend container is running: `docker compose ps`.
2. Check that your phone can reach the backend IP address (e.g. ping the host on your local Wi-Fi or Tailscale network).
3. If using HTTPS/WSS, ensure your SSL certificates are valid or reverse proxy headers (`Upgrade: websocket`) are properly configured.

---

### How do I add custom agent CLI tools?
Install your toolchain inside `Dockerfile` or mount it from your host. Set the `DEFAULT_CLI` environment variable in `docker-compose.yml` or pass `?arg=<workspace>&arg=<custom_cli>` in the connection URL.
