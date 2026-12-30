---
name: GitHub CLI (gh) Helper
description: Provides guidelines and instructions for using the GitHub CLI (gh) to manage repositories, authenticate, create pull requests, check status, and debug credential issues.
---

# GitHub CLI (gh) Helper Skill

This skill helps the agent interact with GitHub repositories using the `gh` CLI tool inside the Docker container environment.

## 0. Execution Sandbox & Permissions (IMPORTANT)
`gh` runs inside the Antigravity CLI execution sandbox, which intercepts every call to `/usr/bin/gh` and checks it against fine-grained resource grants. Keep permission checks deterministic:

- **Run `gh` from inside the target repository directory and do NOT pass `--repo`.** With `--repo` omitted, the sandbox resolves the org/repo target to empty strings and matches the pre-provisioned `gh.create`/`gh.read` grants for `{"org":"","repo":"","pr":"*"}` (configured via `addons/gh/permissions.json` and `scripts/bootstrap-settings.sh`). `gh` still infers the real repository from the current directory's git remote, so commands behave normally.
- **Avoid `--repo owner/name`** for `pr`/`issue` commands: it makes the sandbox check a repo-specific grant that is not provisioned, so the call is denied with e.g. `Permission denied for gh command ... gh.create({"org":"","repo":"","pr":"*"})`.
- If you hit `Permission denied for gh command`, re-run the same command **without `--repo`** from within the repo directory. Do not attempt to self-grant new permissions via `ask_permission`; the grants are managed centrally in `addons/gh/permissions.json` and `scripts/bootstrap-settings.sh`.
- **Fine-Grained PAT GraphQL Constraint:** Avoid `gh pr checks`, `gh pr status`, and bare `gh pr view <id>` without `--json`, which fail with HTTP 403 (`Resource not accessible by personal access token (statusCheckRollup)`). Always pass explicit `--json` field lists and query CI with `gh run list --branch <branch> --json ...`.
- **`Orchestrator (Neon)` Plan Mode Separation:** Read-only queries (`gh auth status`, `gh pr list`, `gh pr view --json`, `gh pr diff`, `gh run list`, `gh workflow list`) are safe in Plan Mode; mutating actions (`gh pr create`, `gh pr merge`, `gh pr review`, `gh pr comment`, `gh issue create`, `gh workflow run`) run on the Orchestrator Executor turn after `exit_plan_mode`.

## 1. Authentication & Scopes
Always check your current authentication status before performing repository operations:
```bash
gh auth status
```
If you need to check which GitHub config directory is active, look at the `GH_CONFIG_DIR` environment variable:
```bash
echo $GH_CONFIG_DIR
```

## 2. Dynamic Token Selection
The container automatically selects and exports the correct PAT token on startup:
- **`GH_ORG_TOKENS`**: Optional comma-separated `org=token` or `owner/repo=token` mapping checked first for multi-org or repo-specific PATs.
- **`GH_TOKEN_ORG`**: Fallback token for repositories matching the organization(s) configured in `GH_ORG_NAME` (e.g., `your-org`).
- **`GH_TOKEN_PERSONAL`**: Default token used for repositories that do not match any configured org/repo rule.
- If you encounter a `Permission denied` error, check if the remote URL matches your tokens.

## 3. Common Operations

### Checking PRs & CI Runs (PAT-Safe)
To list open Pull Requests and check GitHub Actions runs without triggering `statusCheckRollup` GraphQL 403 errors:
```bash
gh pr list --state open --json number,title,headRefName,url
gh run list --branch <branch-name> --limit 5 --json databaseId,status,conclusion,name,workflowName
```

### Creating a Pull Request
To push your active branch and create a pull request:
```bash
# Push the current branch first
git push origin HEAD

# Create the pull request
gh pr create --title "Your PR Title" --body "Detailed description of your changes"
```

### Listing and Creating Issues
To view active issues:
```bash
gh issue list --limit 10
```
To create a new issue:
```bash
gh issue create --title "Issue Title" --body "Description of the issue"
```

### Listing & Dispatching Workflows
Run from inside the repository directory without `--repo`:
```bash
# List repository workflows (read-only, Plan Mode safe)
gh workflow list --json id,name,path,state

# Trigger a workflow_dispatch workflow on main (mutating, requires actions: write PAT scope)
gh workflow run <workflow-file> --ref main -f <key>=<value>
```

### Repository Clones & Status
To clone another repository into your workspace:
```bash
gh repo clone <owner>/<repo>
```

### Stacked Pull Requests (`gh stack`)
The [`github/gh-stack`](https://github.com/github/gh-stack) extension (`gh stack`) is pre-installed for creating, rebasing, syncing, and merging stacked branches and pull requests. When working with stacked PRs, load and follow the `gh-stack` skill (`addons/gh-stack/skills/gh-stack/SKILL.md`) and always invoke non-interactive flags (`gh stack view --json`, `gh stack submit --auto`, `gh stack merge <target> --yes`).

## 4. Troubleshooting Credentials
If you receive a `git@github.com: Permission denied (publickey)` or HTTPS authentication fails:
1. Make sure you are using HTTPS remote URLs (e.g., `https://github.com/owner/repo.git`) rather than SSH URLs if you want to use the automated PAT token injection.
2. Verify that the Git credential helper is configured system-wide to use `gh auth git-credential`:
   ```bash
   git config --system credential.helper
   ```
3. Run `gh auth status` to confirm that the active token is recognized and valid.
