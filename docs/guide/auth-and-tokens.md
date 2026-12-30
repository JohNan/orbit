# GitHub PAT & Authentication Routing

Orbit includes a dynamic credential routing mechanism that eliminates manual token switching when juggling personal open-source projects and private organization repositories.

---

## The Dual-PAT Strategy

When working with GitHub repositories, personal tokens often lack organization permissions, while organization tokens may not have access to private personal forks.

Orbit solves this by allowing you to define both tokens in your environment. `GH_ORG_NAME` accepts a single organization name or a comma-separated list of organization names:

```yaml
# docker-compose.yml or .env
environment:
  - GH_ORG_NAME=my-company-org,my-subsidiary-org
  - GH_TOKEN_ORG=github_pat_company_token_here
  - GH_TOKEN_PERSONAL=github_pat_personal_token_here
```

### Multiple Organization Tokens (`GH_ORG_TOKENS`)

If you work across multiple organizations that each require their own PAT (or need a repo-specific override), use `GH_ORG_TOKENS` with comma-separated `org=token` or `owner/repo=token` entries. In `.env`, Docker Compose v2 expands variable references so you can keep individual tokens in named variables:

```ini
GH_TOKEN_JN_APPS=github_pat_jn_apps_token_here
GH_ORG_TOKENS=jn-apps=${GH_TOKEN_JN_APPS}
# Multiple orgs or a repo-specific override:
# GH_ORG_TOKENS=jn-apps=${GH_TOKEN_JN_APPS},other-org=${GH_TOKEN_OTHER},acme/special-repo=${GH_TOKEN_SPECIAL}
```

Precedence order when resolving a workspace:

1. `GH_ORG_TOKENS` repo-specific `owner/repo` match (case-insensitive)
2. `GH_ORG_TOKENS` organization match (case-insensitive)
3. Legacy `GH_ORG_NAME` → `GH_TOKEN_ORG` match (case-insensitive)
4. `GH_TOKEN_PERSONAL` fallback

`GH_ORG_TOKENS`, `GH_ORG_NAME`, `GH_TOKEN_ORG`, and `GH_TOKEN_PERSONAL` are stripped from workspace PTY environments so tokens for unrelated organizations are never exposed inside a session.

---

## Token Resolution Flow

When a terminal session starts or restarts in `/workspace/<project>`, `orbit-server` (`WorkspaceResolver`) evaluates the workspace and injects the matching `GH_TOKEN` into the session environment:

![GitHub Token Resolution Flow](/diagrams/token-resolution-flow.svg)

1. **Workspace & Multi-Repo Inspection**: `orbit-server` (`WorkspaceResolver`) checks `/workspace/<project>` for a `.git` directory and reads its `origin` remote URL. If the workspace root does not contain `.git` (for example, a multi-repo workspace holding several repositories), it inspects immediate non-hidden child directories for Git repositories.
2. **Case-Insensitive Remote Owner Matching**: Remote URLs in `https://`, `ssh://`, and `git@host:owner/repo.git` formats are parsed to extract the repository owner and name. They are matched case-insensitively against `GH_ORG_TOKENS` (`owner/repo` first, then `owner`) before falling back to `GH_ORG_NAME` (supporting comma-separated organization names) with `GH_TOKEN_ORG`.
3. **Workspace-Name & Personal Fallbacks**: For empty or uncloned workspaces without any Git remotes, `WorkspaceResolver` falls back to matching the workspace directory name against `GH_ORG_NAME`. If neither remote owners nor the workspace name match, `GH_TOKEN` defaults to `GH_TOKEN_PERSONAL`.
4. **Automatic Re-evaluation on Session Restart**: Token selection is re-run whenever a session restarts, so newly cloned repositories or added remotes inside an initially empty workspace are picked up automatically on the next session restart.
5. **Git Credential Helper**: When the `gh` addon is enabled (`ORBIT_ADDONS=gh`), the container configures `git config --system credential.helper '!gh auth git-credential'`. Git commands (`git push`, `git fetch`) authenticate automatically without passwords or prompts.

---

## Diagnostic Logs

`orbit-server` emits non-secret diagnostic entries to container logs so you can verify credential routing without exposing token values:

- **Startup configuration**: Logs `Orbit GitHub auth config: ...` at startup showing the configured organization names, `GH_ORG_TOKENS` target names (`orgTokens=...`), and which token slots are populated (without printing secrets).
- **Per-session resolution**: Logs `[auth]` lines when a session launches or restarts, reporting the `workspace` ID, resolved `scope` (`org`, `personal`, or `none`), matched `org` (when resolved via `GH_ORG_TOKENS`), and match `reason` (such as `root-remote`, `child-remote`, or `workspace-name`) without printing tokens or remote URLs.

---

## Manual Login Fallback

If you prefer not to store tokens in `.env`, you can authenticate interactively per workspace:

```bash
gh auth login
```

Orbit isolates the `.config/gh/` directory configuration per workspace session to ensure separate credentials do not conflict.
