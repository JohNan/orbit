# Security & Remote Tunneling

Orbit provides direct shell access inside its Docker environment. Because of this, security considerations and remote networking practices are paramount.

---

## Security Model

> [!WARNING]
> **CRITICAL SECURITY NOTICE**
> Orbit exposes an interactive PTY over a WebSocket (`orbit-server`). By design, this interface allows executing arbitrary shell commands inside the container. **Never expose Orbit's backend or frontend ports directly to the public internet without an encrypted, authenticated tunnel or VPN.**

### Best Practices

1. **Bind to Localhost**: Keep `7681`, `7682`, and `5173` bound to `127.0.0.1` on your host.
2. **Enable Server Auth & CORS Allowlist**: Set `ORBIT_AUTH_TOKEN` and restrict `ORBIT_CORS_ORIGIN` in `.env` so API and WebSocket handshakes require authentication.
3. **Container Isolation**: Mount only the necessary project directories into `/workspace`. Avoid mounting host root (`/`) or critical system paths (`/etc`, `~/.ssh`).
4. **Protected Config Sharing**: Mount your personal overlay (`~/.config/orbit/persona`) read-only (`:ro`) and keep `~/.gemini` scoped cleanly.

---

## Remote Access & Tunneling Options

To access Orbit securely from mobile devices or remote workstations, choose one of the following recommended methods:

### Option 1: Tailscale (Recommended)

Tailscale creates a zero-config, encrypted WireGuard mesh network across your devices:

1. Install Tailscale on your host machine and mobile/remote client:
   ```bash
   curl -fsSL https://tailscale.com/install.sh | sh
   sudo tailscale up
   ```
2. Note your host's Tailscale IP (e.g. `100.x.y.z`).
3. In `frontend/.env` or on your Android app, set the WebSocket host to `ws://100.x.y.z:7681/ws`.
4. Only authenticated devices on your Tailnet can connect.

### Option 2: SSH Port Forwarding

If you have SSH access to your host machine:

```bash
# Forward local port 5173 and 7681 from remote host
ssh -L 5173:localhost:5173 -L 7681:localhost:7681 user@remote-host.domain
```

Open `http://localhost:5173` on your local client. Traffic is encrypted through the SSH tunnel.

### Option 3: Cloudflare Tunnel with Access Auth

If exposing over a public hostname is required:
1. Use `cloudflared` to tunnel port `5173` and `7681`.
2. Place Cloudflare Access (SSO / OAuth / 2FA) in front of the tunnel endpoint.
3. Enable WebSocket support in Cloudflare dashboard settings.
