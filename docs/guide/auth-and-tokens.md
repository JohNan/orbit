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

---

## Token Resolution Flow

When a terminal session starts or restarts in `/workspace/<project>`, `orbit-server` (`WorkspaceResolver`) evaluates the workspace and injects the matching `GH_TOKEN` into the session environment:

```
┌─────────────────────────────────────────────────────────────────────────┐
│    orbit-server (WorkspaceResolver) inspects /workspace/<project>       │
└────────────────────────────────────┬────────────────────────────────────┘
                                     │
         ┌───────────────────────────┴───────────────────────────┐
         ▼                                                       ▼
  Root has .git?                                          No root .git?
         │                                                       │
         ▼                                                       ▼
  Read origin URL                                  Scan immediate non-hidden
         │                                         child dirs (multi-repo)
         │                                                       │
         └───────────────────────────┬───────────────────────────┘
                                     │
                                     ▼
                Case-insensitive remote owner matches GH_ORG_NAME?
                (or workspace-name fallback if empty / uncloned)
                                     │
                     ┌───────────────┴───────────────┐
                     ▼                               ▼
                   Match                         No match
                     │                               │
                     ▼                               ▼
             Export GH_TOKEN_ORG            Export GH_TOKEN_PERSONAL
                     │                               │
                     └───────────────┬───────────────┘
                                     │
                                     ▼
                   Configure git credential.helper = gh
```

1. **Workspace & Multi-Repo Inspection**: `orbit-server` (`WorkspaceResolver`) checks `/workspace/<project>` for a `.git` directory and reads its `origin` remote URL. If the workspace root does not contain `.git` (for example, a multi-repo workspace holding several repositories), it inspects immediate non-hidden child directories for Git repositories.
2. **Case-Insensitive Remote Owner Matching**: Remote URLs in `https://`, `ssh://`, and `git@host:owner/repo.git` formats are parsed to extract the repository owner. The owner is compared case-insensitively against the configured `GH_ORG_NAME` entries (supporting comma-separated organization names). If matched, `GH_TOKEN` is exported as `GH_TOKEN_ORG`.
3. **Workspace-Name & Personal Fallbacks**: For empty or uncloned workspaces without any Git remotes, `WorkspaceResolver` falls back to matching the workspace directory name against `GH_ORG_NAME`. If neither remote owners nor the workspace name match, `GH_TOKEN` defaults to `GH_TOKEN_PERSONAL`.
4. **Automatic Re-evaluation on Session Restart**: Token selection is re-run whenever a session restarts, so newly cloned repositories or added remotes inside an initially empty workspace are picked up automatically on the next session restart.
5. **Git Credential Helper**: The container registers GitHub CLI (`gh auth setup-git`) as the system credential helper. Git commands (`git push`, `git fetch`) automatically authenticate without passwords or prompts.

---

## Diagnostic Logs

`orbit-server` emits non-secret diagnostic entries to container logs so you can verify credential routing without exposing token values:

- **Startup configuration**: Logs `Orbit GitHub auth config: ...` at startup showing the configured organization names and which token slots are populated (without printing secrets).
- **Per-session resolution**: Logs `[auth]` lines when a session launches or restarts, reporting the `workspace` ID, resolved `scope` (`org`, `personal`, or `none`), and match `reason` (such as `root-remote`, `child-remote`, or `workspace-name`) without printing tokens or remote URLs.

---

## Manual Login Fallback

If you prefer not to store tokens in `.env`, you can authenticate interactively per workspace:

```bash
gh auth login
```

Orbit isolates the `.config/gh/` directory configuration per workspace session to ensure separate credentials do not conflict.
