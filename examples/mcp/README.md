# User-Owned MCP Server Recipes

Orbit keeps `~/.gemini/config/mcp_config.json`, plugin OAuth secrets, and user-scope credentials **strictly user-owned**. Orbit never overwrites or injects entries into your MCP configuration—instead, you pair the runtime CLI binaries provided by Orbit addons with your own entries in `~/.gemini/config/mcp_config.json`.

## Pairing Orbit Addons with Local MCP Servers

If an MCP server launches a local CLI inside the container, enable the corresponding runtime addon in `.env` (`ORBIT_ADDONS`) so the binary is installed when the backend image builds:

| MCP Server | Required `ORBIT_ADDONS` | Recipe |
| :--- | :--- | :--- |
| Firebase MCP (`firebase mcp`) | `firebase` (transitively includes `node`) | [`firebase.json`](firebase.json) |
| Node / `npx`-based MCP servers | `node` | Merge into `~/.gemini/config/mcp_config.json` |
| Remote HTTP / SSE MCP servers | *(none required)* | [`remote-http.json`](remote-http.json) |

### Example: Firebase MCP (`firebase.json`)

1. Enable the `firebase` addon (either via `./scripts/orbit-init.sh` or in `.env`):
   ```ini
   ORBIT_ADDONS=firebase
   ```
   Enabling `firebase` automatically resolves its `node` dependency and pre-installs `firebase-tools` globally.
2. Merge the `firebase` block from [`firebase.json`](firebase.json) into `~/.gemini/config/mcp_config.json` on your host (which is mounted into `/home/ubuntu/.gemini` inside the container).
3. Rebuild the backend container if you changed `ORBIT_ADDONS`:
   ```bash
   docker compose up -d --build
   ```

### Example: Remote HTTP / SSE MCP (`remote-http.json`)

Remote MCP servers over HTTP/SSE require no extra container addons. Merge [`remote-http.json`](remote-http.json) into `~/.gemini/config/mcp_config.json` and replace `serverUrl` and the `Authorization` header placeholder with your endpoint and token.

## Mounting Plugin OAuth Secrets via `compose.override.yml`

Plugins that store OAuth credentials outside `~/.gemini` (for example, Figma MCP OAuth tokens in `~/.config/antigravity/plugin-secrets.json`) can be shared into the container through your personal Compose overlay at `~/.config/orbit/compose.override.yml`.

1. Copy or merge [`figma-oauth.compose.yml`](figma-oauth.compose.yml) into `~/.config/orbit/compose.override.yml`:
   ```yaml
   services:
     backend:
       volumes:
         - ~/.config/antigravity:/home/ubuntu/.config/antigravity
   ```
2. Ensure `~/.config/orbit/compose.override.yml` is included when running Compose (generated automatically by `./scripts/orbit-init.sh`, or referenced via `COMPOSE_FILE` / `-f ~/.config/orbit/compose.override.yml`).
3. Apply the volume mount:
   ```bash
   docker compose up -d
   ```
