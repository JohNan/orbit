# Security Policy

## Supported Versions

| Version | Supported          |
| ------- | ------------------ |
| 1.x.x   | :white_check_mark: |
| < 1.0.0 | :x:                |

---

## Security Invariants & Disclaimers

> [!WARNING]
> Orbit exposes headless terminal PTY sessions over WebSockets with direct shell access to your backend container.
> Always run Orbit bound to `localhost`, behind an authenticated reverse proxy (e.g. Authelia, Cloudflare Access), or over a private VPN / Tailscale network.

---

## Reporting a Vulnerability

The Orbit team takes security seriously. If you discover a security vulnerability, please report it responsibly:

1. **Do not create a public GitHub issue.**
2. Report the vulnerability privately via **GitHub Security Advisory** on the repository page.
3. Include detailed information:
   - Description of the vulnerability.
   - Steps to reproduce or proof-of-concept payload.
   - Affected component (Web UI, Android App, or Backend Orchestrator).

### What to Expect
- **Acknowledgment**: Within 48 hours.
- **Triage & Fix**: We will investigate and develop a patch in a private branch.
- **Disclosure**: Once a fix is verified and released, a security advisory will be published.
