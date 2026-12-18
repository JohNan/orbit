---
name: dependabot
description: Autonomous Dependabot PR verification, conflict resolution, and merge workflow. Supports targeted single-PR processing (/dependabot #123) and unattended batch sweeping across one or multiple repositories (/dependabot, /dependabot --all). Uses an Orchestrator (Neon) Plan/Execute workflow with ephemeral git worktrees, adaptive Executor-inherited (Helium/Hydrogen) subagent or run_workflow delegation, hybrid remote CI (gh run list) with zero-token scheduled CI wakeups, dynamic ecosystem verification (mise / docker), squash merging, automatic @dependabot rebase recovery, and a mandatory user confirmation gate for updates requiring large fixes or refactors. Triggers on /dependabot or when the user asks to handle, review, test, or merge Dependabot PRs.
---

# Dependabot PR Skill (`/dependabot`)

An autonomous, repository-agnostic workflow for discovering, verifying, rebasing, and squash-merging Dependabot Pull Requests across any project or multi-repository workspace.

---

## 1. Trigger Conditions & Execution Modes

This skill triggers when invoked with `/dependabot` or phrases such as "handle dependabot PRs", "merge dependabot", "sweep dependabot PRs", or `/dependabot #<id>`.

The workflow operates **autonomously and non-interactively** across three target modes:

1. **Targeted Single-PR Mode (`/dependabot <pr-id>` or `/dependabot #<pr-id>`):**
   - Evaluates, verifies in an isolated worktree, and merges (or triggers `@dependabot rebase` / reports failure diagnostics for) the specified Dependabot PR in the active repository.
2. **Repository Sweeper Mode (`/dependabot` — Default):**
   - Discovers and processes all open Dependabot PRs in the current Git repository (`git rev-parse --show-toplevel`).
3. **Workspace Multi-Repository Sweeper Mode (`/dependabot --all`):**
   - Dynamically discovers all Git repositories in the active workspace (`find . -maxdepth 2 -name ".git"`), orders repositories topologically (upstream/shared libraries before downstream applications), and sweeps all open Dependabot PRs across every repository.

### 1.1 `Orchestrator (Neon)` Execution Protocol
- **Planner Turn (`Neon`, Read-Only):** Execute Phase 1 discovery (`gh pr list`), deterministic triage, and multi-repo topological ordering strictly read-only—never run `git worktree add`, `gh pr comment`, `gh pr merge`, or `write_file` in Plan Mode—then call `exit_plan_mode` with exact candidate PR lists and delegation strategy.
- **Executor Turn (`Helium (High)` recommended / `Hydrogen (High)` default):** Post `@dependabot rebase` comments for conflicted PRs, execute Phase 2 isolated worktree verification (inline / parallel `Model: "inherit"` / `run_workflow`), Phase 3 sequential squash-merges, and Phase 4 base branch sync + `dependabot-report.md` artifact + OSC 777 notification, calling `enter_plan_mode` on unexpected merge or verification anomalies.

---

## 2. Phase 1: Discovery, Filtering & Deterministic Triage

### 2.1 GitHub CLI Sandbox & Token Constraints (CRITICAL)
Follow the `gh` execution rules strictly across all commands:
1. **Working Directory:** Always `cd` into the target repository root (`REPO_ROOT=$(git rev-parse --show-toplevel)`) before running `gh`.
2. **Omit `--repo`:** Never pass `--repo <owner>/<name>` to `gh` commands; omitting `--repo` preserves pre-provisioned execution sandbox grants.
3. **Avoid `statusCheckRollup` GraphQL Queries:** Do **NOT** run `gh pr checks <id>` or bare `gh pr view <id>` without `--json`, as personal access tokens without check-suite GraphQL scopes fail with HTTP 403 (`Resource not accessible by personal access token (statusCheckRollup)`). Always pass explicit `--json` field lists and use `gh run list` for CI status.

### 2.2 Discover Open Dependabot Pull Requests
Query open PRs in the target repository:
```bash
gh pr list --state open --json number,title,author,headRefName,headRefOid,baseRefName,mergeable,mergeStateStatus,labels,url
```

Filter for Dependabot PRs matching either condition:
- `author.login` equals `"app/dependabot"` or `"dependabot[bot]"`
- `headRefName` starts with `"dependabot/"`

If no open Dependabot PRs exist in the target repository, report that the queue is clean and conclude (or advance to the next repository in `--all` mode).

### 2.3 Initial Triage & Deterministic Ordering
Partition discovered Dependabot PRs into two buckets:

1. **Immediately Conflicted (`mergeable == "CONFLICTING"` or `mergeStateStatus == "DIRTY"`):**
   - Skip local verification to avoid wasted compute.
   - Immediately request a rebase from Dependabot:
     ```bash
     gh pr comment <pr-number> --body "@dependabot rebase"
     ```
   - Record PR outcome as `REBASE_REQUESTED`.

2. **Verification Candidates (`MERGEABLE`, `CLEAN`, `BEHIND`, `HAS_HOOKS`, or `UNKNOWN`):**
   - Sort candidates deterministically to minimize lockfile contention and rebase cascades:
     1. CI / workflow updates (`.github/workflows/**`, `github-actions`)
     2. Container base image updates (`Dockerfile*`, `docker`)
     3. Isolated subprojects / documentation (`docs/**`, demo directories)
     4. Core dependency manifests and lockfiles (`npm`, `gradle`, `cargo`, `pip`, `gomod`, etc.)

---

## 3. Phase 2: Hybrid Verification via Ephemeral Worktrees & Adaptive Executor Delegation

For each candidate PR, execute **Hybrid Verification** combining remote GitHub Actions status with local toolchain validation inside an isolated, detached Git worktree.

### 3.1 Adaptive Executor Delegation (Executor Turn)
Choose the execution path based on candidate PR count—**never pass `"helium"` or `"hydrogen"` to `invoke_subagent` and do not downgrade verification/triage workers to `Model: "flash"` (`Gemini 3.8 Flash`)**:
- **Single PR (1 candidate / `/dependabot #<id>`):** Execute Steps 3.2–3.6 inline on the `Orchestrator` Executor (warm KV cache, zero subagent bootstrap overhead).
- **Small Batch (2–3 candidate PRs):** Fan out in parallel via `invoke_subagent(TypeName: "self", Model: "inherit", Workspace: "inherit")` (inheriting the active Executor—`Gemini Helium (High)` when configured, else `Gemini 4 Hydrogen (High)`). Each worker isolates its build inside its own `/tmp/dependabot-<repo>-<pr>` detached worktree.
- **Large Sweep ($\ge 4$ candidate PRs or `--all`):** Prefer `run_workflow` (`model="inherit"`, inheriting the active Executor) returning a structured JSON verdict per PR (`pr_number`, `remote_ci`, `local_verification`, `outcome`, `root_cause`, `affected_files`, `refactor_scope`) so raw build/test logs stay out of the main conversation KV cache.
- **Standalone Session Fallback:** On standalone `Neon`, `Helium`, or `Hydrogen`, use inline / `Model: "inherit"`; on standalone `Carbon`/`Argon`, offload $\ge 4$-PR sweeps via `swarm(action: "add", model: "gemini-helium-high")`.

Provide each delegated worker with:
- `REPO_ROOT`: Absolute path to the repository
- `PR_NUMBER`: Pull request number
- `HEAD_REF`: `headRefName`
- `HEAD_OID`: `headRefOid`
- `BASE_REF`: `baseRefName` (e.g., `main` or `master`)

Reserve the primary agent for orchestrating workers, executing sequential merges (Phase 3), and generating the final report artifact.

### 3.2 Remote CI Workflow Verification (`gh run list`)
Inspect workflow runs triggered for the PR branch:
```bash
gh run list --branch "<headRefName>" --json databaseId,status,conclusion,name,workflowName,headSha
```
- Filter runs where `headSha == <headRefOid>`.
- Run local worktree verification while CI runs are in flight. If any run still has `status != "completed"` after local verification finishes on the Executor, use zero-token `schedule(DurationSeconds: 25, Prompt: "Re-check Dependabot CI runs and continue /dependabot Phase 2–3")` and end the turn rather than shell `sleep` loops.
- If any completed run for `headRefOid` has `conclusion == "failure"` or `"cancelled"`, retrieve failure logs:
  ```bash
  gh run view <databaseId> --log-failed
  ```
  and mark Remote CI as `FAILED`.

### 3.3 Ephemeral Detached Worktree & Up-to-Date Base Merge Gate
Never switch branches or stash changes in the user's active working directory. Always create an ephemeral detached worktree in `/tmp`:

```bash
REPO_ROOT=$(git rev-parse --show-toplevel)
REPO_NAME=$(basename "$REPO_ROOT")
WORKTREE_DIR="/tmp/dependabot-${REPO_NAME}-${PR_NUMBER}"

# Ensure clean state if a previous run was interrupted
git worktree remove --force "$WORKTREE_DIR" 2>/dev/null || rm -rf "$WORKTREE_DIR"
git worktree prune

# Fetch latest base branch and PR head branch
git fetch origin "${BASE_REF}" "${HEAD_REF}"

# Create isolated detached worktree at PR head
git worktree add --detach "$WORKTREE_DIR" "origin/${HEAD_REF}"
```

#### Up-to-Date Base Merge Gate (CRITICAL)
A PR branch may have been created against an older commit on `${BASE_REF}`. Before running build/test suites, merge the current `origin/${BASE_REF}` into the detached worktree so verification tests the exact post-merge tree:

```bash
cd "$WORKTREE_DIR"
if ! git merge --no-commit --no-ff "origin/${BASE_REF}"; then
  git merge --abort 2>/dev/null || true
  cd "$REPO_ROOT"
  git worktree remove --force "$WORKTREE_DIR" 2>/dev/null || rm -rf "$WORKTREE_DIR"
  git worktree prune
  # Return status: CONFLICTED_WITH_BASE
fi
```
If the local merge fails with conflicts, abort verification immediately, clean up the worktree, issue `gh pr comment <pr-number> --body "@dependabot rebase"`, and record the PR as `REBASE_REQUESTED`.

### 3.4 Dynamic Ecosystem & Manifest Verification (`mise` & `docker`)
Remote CI workflows frequently rely on path filters that skip root `Dockerfile` changes or secondary subdirectories. Always determine changed files in the PR and run local verification inside `"$WORKTREE_DIR"`:

```bash
CHANGED_FILES=$(git diff --name-only "origin/${BASE_REF}...origin/${HEAD_REF}")
```

For each modified file path, locate the nearest enclosing project/module directory and execute the matching ecosystem verification commands using `mise` (per `mise_helper` skill) or `docker` (per `docker` skill):

| Ecosystem / Changed Path | Detection Heuristic | Local Verification Commands (inside `$WORKTREE_DIR`) |
| :--- | :--- | :--- |
| **Docker / Containers** | `Dockerfile*`, `Containerfile*` in diff | `docker build -f <dockerfile-path> <context-dir>` |
| **Node.js / TypeScript** | `package.json` in affected directory | Install dependencies (`mise exec -- npm ci`, `pnpm install --frozen-lockfile`, or `yarn install --immutable`), then execute scripts present in `package.json`: `mise exec -- npm run lint`, `mise exec -- npm test`, `mise exec -- npm run build` |
| **Gradle (JVM / Android / KMP)** | `build.gradle*`, `settings.gradle*`, `libs.versions.toml` | Locate nearest `./gradlew` upward; run `mise exec -- ./gradlew check` or module-specific tasks (e.g. `ktlintCheck testDebugUnitTest assembleDebug` for Android, `test installDist` for CLI/TUI, `compile-wasm` if Wasm tasks exist) |
| **Rust / Cargo** | `Cargo.toml`, `Cargo.lock` | `mise exec -- cargo check --all-targets && mise exec -- cargo test` |
| **Python** | `pyproject.toml`, `requirements*.txt`, `uv.lock`, `poetry.lock` | Run configured test/lint runners via `mise exec -- pytest`, `mise exec -- ruff check` |
| **Go** | `go.mod`, `go.sum` | `mise exec -- go build ./... && mise exec -- go test ./...` |
| **GitHub Actions** | `.github/workflows/*.yml` | Validate workflow YAML syntax and confirm `gh run list` jobs succeeded |
| **Task Runner (`mise.toml`)** | `mise.toml` / `.mise.toml` tasks | If repo defines standard `lint`, `test`, or `build` tasks in `mise.toml`, run `mise run <task>` |

### 3.5 Verification Failure Triage: Trivial Fix vs. Large Refactor Gate
When remote CI or local worktree verification fails on a Dependabot PR, classify the required remediation by blast radius:

1. **Small / Trivial Fix (Low Blast Radius — Autonomous Remediation Permitted):**
   - **Criteria:** Single-command autofix (e.g., `ktlintFormat`, `npm run format`, lockfile regeneration) or $\le 1\text{–}2$ lines of non-behavioral configuration adjustment.
   - **Action:** Apply the surgical fix onto the PR branch, push to `origin/${HEAD_REF}`, re-run verification, and qualify for merge if green.

2. **Large Fix or Refactor (High Blast Radius — Queue for Final Batched Confirmation):**
   - **Criteria:** Breaking API or signature changes spanning multiple files/modules, architectural or behavioral modifications, SDK/compiler/runtime incompatibilities (e.g., `compileSdk` upgrades), or non-trivial test suite rewrites.
   - **Action (CRITICAL):**
     - **Do NOT apply unconfirmed refactors, do NOT merge the PR, and do NOT call `ask_question` mid-sweep.**
     - Capture the root-cause compiler/test error, list the affected files/modules, and estimate the refactor scope.
     - Append the PR to the `FLAGGED_REQUIRES_REFACTOR` queue.
     - Continue sweeping all remaining PRs and repositories uninterrupted. Only after all merges, syncs, reports, and OSC 777 notifications are complete, present a **single batched `ask_question`** at the very end of the workflow (Section 5.4).

### 3.6 Unconditional Worktree Cleanup
Regardless of whether verification passes or fails, **always** remove the ephemeral worktree and prune metadata before completing the check:

```bash
cd "$REPO_ROOT"
git worktree remove --force "$WORKTREE_DIR" 2>/dev/null || rm -rf "$WORKTREE_DIR"
git worktree prune
```

---

## 4. Phase 3: Qualification, Sequential Squash Merge & Conflict Cascade Recovery

### 4.1 All-Green SemVer Policy
Any Dependabot PR (`patch`, `minor`, or `major`) qualifies for automatic merging **if and only if**:
1. Remote GitHub Actions runs (`gh run list`) for `headRefOid` completed with `conclusion: "success"` (or no failing runs exist).
2. Local worktree base-merge and ecosystem verification (`mise` / `docker`) passed with exit code `0` (either out-of-the-box or after a trivial fix per Section 3.5.1).

If verification fails and requires a large fix or refactor (Section 3.5.2), **do not merge**—keep the PR open, record its status as `FLAGGED_REQUIRES_REFACTOR` (or `FAILED_VERIFICATION`), and defer to the User Confirmation Gate in Section 5.4.

### 4.2 Sequential Merge Execution & Re-Evaluation Loop
Execute merges **sequentially** in the primary agent to prevent race conditions as `origin/<baseRefName>` advances:

For each verified green PR:
1. **Re-Query Mergeability State:**
   When a prior PR in the batch has been merged, GitHub asynchronously recomputes `mergeable` (`UNKNOWN` $\rightarrow$ `MERGEABLE` or `CONFLICTING`). Poll until `mergeable != "UNKNOWN"` (up to 3 retries with 3–5s backoff):
   ```bash
   gh pr view <pr-number> --json mergeable,mergeStateStatus
   ```
2. **Handle Post-Merge Conflict Cascade (`CONFLICTING` / `DIRTY`):**
   If an earlier merge in the sweep caused the current PR to become `CONFLICTING` or `DIRTY`:
   - Do not fail the sweep.
   - Trigger Dependabot to rebase the PR against the new `main`:
     ```bash
     gh pr comment <pr-number> --body "@dependabot rebase"
     ```
   - Record outcome as `REBASE_REQUESTED` and continue to the next PR.
3. **Approve & Squash Merge:**
   If the PR remains `MERGEABLE`:
   ```bash
   gh pr review <pr-number> --approve --body "Verified via hybrid CI and isolated worktree build/test suite." 2>/dev/null || true
   gh pr merge <pr-number> --squash --delete-branch
   ```
   - If `gh pr merge` fails due to a base-branch advancement race (`Base branch was modified` or merge conflict), verify mergeability again and issue `gh pr comment <pr-number> --body "@dependabot rebase"`.
   - Otherwise, record outcome as `MERGED`.

---

## 5. Phase 4: Post-Sweep Sync, Reporting, Notifications & User Confirmation Gate

### 5.1 Local Base Branch Synchronization
After processing all PRs in a repository where at least one PR was `MERGED`:
1. Fetch updated remote refs:
   ```bash
   git fetch origin
   ```
2. If the active working tree is currently checked out on the base branch (`main` / `master`) and `git status --porcelain` is clean (or has no conflicting changes on merged files), fast-forward the local branch:
   ```bash
   git merge --ff-only "origin/${BASE_REF}" 2>/dev/null || true
   ```

### 5.2 Execution Report Artifact & Chat Summary
Generate a structured Markdown report in the artifact directory (`<appDataDir>/brain/<conversation-id>/dependabot-report.md`) and present an executive summary table directly in the chat response:

```markdown
# Dependabot Sweep Report

## Summary
- **Repositories Scanned:** `<repo-list>`
- **Total PRs Processed:** `<total>` (`<merged>` Merged, `<rebased>` Rebase Requested, `<flagged>` Flagged for Refactor, `<failed>` Failed Verification)

## Pull Request Outcomes

| Repo | PR | Title | Ecosystem | SemVer | Remote CI | Local Verification | Outcome |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `<repo>` | `#<id>` | `<title>` | `docker` / `npm` / `gradle` | `major` / `minor` / `patch` | Pass / Fail | Pass (`<cmds>`) / Fail | `MERGED` / `REBASE_REQUESTED` / `FLAGGED_REQUIRES_REFACTOR` / `FAILED_VERIFICATION` |

## Diagnostics & Flagged Refactor Analysis
- Detailed root-cause errors, affected files, and blast-radius assessments for any PRs marked `FLAGGED_REQUIRES_REFACTOR` or `FAILED_VERIFICATION`.
```

### 5.3 Multiplatform Session Completion Notification
Emit an OSC 777 terminal notification (triggering native alerts in Orbit Android, Orbit Web, and desktop terminals) and a system desktop notification fallback:

```bash
printf '\e]777;notify;Dependabot Skill;Sweep complete: %d merged, %d rebase requested, %d flagged.\a\a' "$MERGED_COUNT" "$REBASE_COUNT" "$FLAGGED_COUNT"
command -v notify-send >/dev/null 2>&1 && notify-send "Dependabot Skill" "Sweep complete: ${MERGED_COUNT} merged, ${REBASE_COUNT} rebase requested, ${FLAGGED_COUNT} flagged."
```

### 5.4 Final Batched Confirmation Gate for All Remaining Flagged PRs
> [!IMPORTANT]
> **Strict Gate: Never Call `ask_question` Mid-Sweep — Batch All Flagged PRs into a Single Final Call**
> 1. **Zero-Flagged Bypass:** If `0` PRs are marked `FLAGGED_REQUIRES_REFACTOR`, do **NOT** call `ask_question`; finish the turn immediately after presenting the summary and emitting the OSC 777 notification.
> 2. **Post-Sweep Batched Prompt:** If $\ge 1$ PRs are marked `FLAGGED_REQUIRES_REFACTOR`, wait until **all** mergeable PRs across all target repositories have been merged, local branches synced, the report artifact written, the full blast-radius breakdown rendered in the chat response body, and the OSC 777 completion notification emitted. Then invoke a **single `ask_question` call** containing one question object per flagged PR in the `questions` array (under `Orchestrator (Neon)`, choosing a refactor or `/plan` option automatically wakes a Neon Planner turn to architect the migration before handing execution to the Executor):

```json
{
  "questions": [
    {
      "question": "### Flagged Dependabot PR: <Repo> #<id> — <title>\n**Root Cause:** <concise breaking change / compiler or test failure>\n**Affected Files (<count>):** <file list>\n**Estimated Refactor Scope:** <concise summary of required code migration>\n\nHow should <Repo> PR #<id> be handled?",
      "options": [
        "(Recommended) Checkout branch, implement the refactor, verify via mise, and merge if green",
        "Create an architectural /plan first for review before modifying code",
        "Ignore this version via '@dependabot ignore this major/minor version' and close PR",
        "Add dependency ignore rule to .github/dependabot.yml and close PR",
        "Leave PR open as-is for manual handling"
      ],
      "is_multi_select": false
    }
  ]
}
```
