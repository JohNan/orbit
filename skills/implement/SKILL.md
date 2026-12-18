---
name: implement
description: Autonomous Two-Cycle Orchestrator plan implementation workflow. Captures PR, auto-merge, and conditional post-merge pre-release workflow preferences upfront in read-only Plan Mode, executes adaptive inline or parallel edit-only Executor-tier (Helium/Hydrogen) subagent changes on the execution tier, enforces centralized mise verification, hands back via enter_plan_mode for a mandatory Frontier 5-pillar review and autonomous autofix gate, monitors CI via zero-token scheduled wakeups, squash-merges safely, optionally dispatches a pre-release workflow on main fire-and-forget, and emits OSC 777 session notifications. Triggers on /implement or when the user says 'implement the plan', 'proceed with implementation', or 'execute the plan'.
---

# Implement Skill (`/implement`)

Execute approved implementation plans through a **Two-Cycle `Orchestrator` Plan/Execute State Machine** engineered for minimal frontier token burn, race-free parallel Executor-tier (Helium/Hydrogen) subagent execution, living plan updates, mandatory Frontier-tier 5-pillar code review (`review` skill) with autonomous autofix, centralized local `mise` verification, event-driven CI monitoring, conditional squash-merge, optional fire-and-forget post-merge pre-release workflow dispatch on `main`, and multiplatform `OSC 777` session completion notifications.

---

## 1. Prerequisites, Model Architecture & Pre-Flight Checklist

### 1.1 Recommended Model & Execution Protocol
- **Primary Runtime (`Orchestrator (Neon)` Default)**: Engineered for **`Orchestrator (Neon)`** (default; also supports `Orchestrator (Carbon)` / `Orchestrator (Argon)` for extreme long-horizon architecture or security audits), which enforces `<plan_execute_protocol>`:
  - **Frontier Planner Turns** (`Neon` default, or `Carbon` / `Argon`) run in **read-only Plan Mode** and handle architecture, subtask partitioning, upfront `ask_question` clarification, and the Phase 3 5-pillar `review` audit.
  - **Executor Turns** run on the configured fast execution tier after `exit_plan_mode`—**`Gemini Helium (High)` recommended** (configure via `/model` → `Orchestrator` → `Tab` Executor bar on Pro/Ultra; defaults to `Gemini 4 Hydrogen (High)` and remains `Hydrogen (High)` on Gemini Enterprise)—and handle branch creation, code edits, parallel `Model: "inherit"` subagent or `run_workflow` orchestration (inheriting the active Executor rather than downgrading to `3.8 Flash`), `mise` build/test loops, artifact writes, `git`/`gh` operations, and scheduled CI polling, handing back via `enter_plan_mode` at the Phase 3 Review Gate or on any `Re-plan if:` trigger.
- **`invoke_subagent` Model Schema Rule**: `invoke_subagent` only accepts `Model` enum values `["inherit", "flash_lite", "flash", "pro"]`—**never pass `"helium"` or `"hydrogen"`** to `invoke_subagent`. Inside an `Orchestrator` Executor turn, `Model: "inherit"` (default) runs leaf `self` subagents on the active Executor (`Helium` when selected, else `Hydrogen`) automatically; `Model: "flash_lite"` (`research`) is reserved for broad read-only scans, and `Model: "flash"` (`Gemini 3.8 Flash`) is restricted strictly to trivial non-code mechanical text sweeps.
- **Standalone Session Fallback**: If invoked in a non-`Orchestrator` single-model session:
  - On standalone **`Neon`** (`gemini-4-neon-*`), execute small/medium cohesive work inline and parallelize 2–3 complex disjoint slices via `invoke_subagent(TypeName: "self", Model: "inherit")` (avoiding `swarm` board overhead); only offload high-fan-out ($\ge 4$ slices) to `swarm(action: "add", model: "gemini-helium-high", ...)` when quota conservation matters.
  - On standalone **`Carbon`/`Argon`** (`pro`), where `Model: "inherit"` would inherit heavier frontier tokens, delegate parallel code-synthesis slices via `swarm(action: "add", model: "gemini-helium-medium" | "gemini-helium-high", workspace: "inherit" | "share")`—using `workspace: "inherit"` under the edit-only disjoint-file contract or `workspace: "share"` when isolated compilation is needed (always merging/landing `share` worker branches before `swarm(action: "kill")`, which deletes `share` workspaces)—while reserving `invoke_subagent(..., Model: "flash")` strictly for trivial mechanical edits.
  - On standalone `Helium`, `Hydrogen`, or `Flash`, execute Phases 1, 2, and 4–7 on the session model (using `Model: "inherit"` for parallel leaf subagents on `Helium`/`Hydrogen`), and escalate the Phase 3 5-pillar static audit to `invoke_subagent(TypeName: "research", Model: "pro")` so read-only frontier review depth is preserved.

### 1.2 Pre-Flight Checklist (Strictly Read-Only)
Because every user turn under `Orchestrator` opens in read-only Plan Mode, **do NOT execute workspace-mutating commands (`git checkout -b`, file edits, formatters) during Pre-Flight or Phase 1**:

1. **Verify Plan or Design Exists:** Confirm an agreed implementation plan, root-cause specification, or task breakdown exists in conversation history or in `<appDataDir>/brain/<conversation-id>/`. If none exists, prompt the user to establish one (e.g., via conversational investigation, `/plan`, or `/grill-me`) before proceeding.
2. **Identify Working Repository:**
   ```bash
   git rev-parse --show-toplevel
   git remote get-url origin 2>/dev/null
   ```
3. **Inspect Working Tree & Branch State (Read-Only):**
   ```bash
   git status --short
   git branch --show-current
   ```
4. **Detect Dispatchable Pre-Release Workflow (Read-Only):**
   Check `<repo-root>/.github/workflows/` for a pre-release workflow file:
   ```bash
   REPO_ROOT=$(git rev-parse --show-toplevel)
   find "$REPO_ROOT/.github/workflows" -maxdepth 1 -type f \( \
     -iname '*pre-release*.yml' -o -iname '*pre-release*.yaml' \
     -o -iname '*pre_release*.yml' -o -iname '*pre_release*.yaml' \
     -o -iname '*prerelease*.yml' -o -iname '*prerelease*.yaml' \
   \) 2>/dev/null
   ```
   - If matching file(s) exist, inspect them read-only to confirm an `on.workflow_dispatch` trigger is defined (ignore files without `workflow_dispatch`; if multiple dispatchable files match, prefer exact `pre-release.yml`/`pre-release.yaml`).
   - Extract the workflow **basename** filename (e.g., `pre-release.yml` — never pass an absolute path to `gh workflow run`), display `name`, and any `workflow_dispatch.inputs` metadata (input key, `type`, `options`, `default`, `required` — e.g., `track` with `choice` options `[alpha, beta, rc, snapshot]` and default `alpha`).
   - Record the discovered workflow metadata (or `none`) for Phase 1.

---

## 2. Phase 1: Frontier Planning, Subtask Partitioning & Upfront Clarification (Planner Turn 1)

Capture all architectural decisions and delivery preferences upfront in a single read-only Frontier Planner turn so execution runs unattended:

1. **Batch Targeted Reads & Offload Broad Scans (`flash_lite`):**
   - Batch all independent targeted `read_file`/search lookups in parallel within a single Planner turn to minimize round-trips, and delegate broad multi-directory reference scans to `invoke_subagent(TypeName: "research", Model: "flash_lite")` so raw search output does not bloat the shared conversation KV cache paid by subsequent Planner and Executor turns.
2. **Partition Subtasks Using the Adaptive Delegation Threshold:**
   - **Inline Executor Path ($\le 2$ coupled files / single module):** Assign directly to the `Orchestrator` Executor. Because the Executor already runs on the fast Executor tier (`Helium`/`Hydrogen`) with a warm KV cache, spawning a subagent for small cohesive edits wastes bootstrap tokens and latency.
   - **Parallel Executor-Inherited Subagent Fan-Out (2–3 disjoint file sets):** Partition into strictly non-overlapping file ownership slices for parallel `invoke_subagent(TypeName: "self", Model: "inherit", Workspace: "inherit")` workers during Executor Cycle 1 under an **edit-only leaf contract** (no concurrent formatters, builds, or `git` commands). Use `Workspace: "share"` when parallel workers must independently compile isolated slices (e.g., cross-repo library + application edits), landing `share` changes before terminating subagents. Do **not** pass `Model: "flash"` for code synthesis (which downgrades from `Helium`/`Hydrogen` to `Gemini 3.8 Flash`), except for trivial non-code mechanical text sweeps.
   - **High-Fan-Out Dynamic Workflows ($\ge 4$ independent modules/files):** For repetitive multi-package migrations or large fan-outs on the Executor, prefer `run_workflow` (`model="inherit"`, inheriting the active Executor (`Helium`/`Hydrogen`)) over manual subagent calls or `swarm` so child outputs return via compact JSON schemas without bloating the main conversation context.
   - **Rare Explicit `swarm` Pinning (`xhigh` Overrides or Standalone `Carbon`/`Argon` Offload):** Inside `Orchestrator`, the Executor already runs on `Gemini Helium (High)` (when configured) or `Gemini 4 Hydrogen (High)`—do **not** start a `swarm` just for `gemini-helium-high`. Reserve `swarm(action: "add", ...)` strictly for pinning an **`xhigh`** thinking budget (`gemini-helium-xhigh` or `gemini-4-neon-xhigh`) on an exceptionally complex algorithmic slice, or offloading high-fan-out slices from standalone `Carbon`/`Argon` sessions (always landing `share` worker branches before `swarm(action: "kill")`).
3. **Upfront Delivery Clarification via `ask_question`:**
   Prompt the user immediately with PR creation and auto-merge options (unless already confirmed in the current conversation):

   ```json
   {
     "questions": [
       {
         "question": "Would you like to open a Pull Request for these changes once verified?",
         "options": [
           "(Recommended) Yes, create a pull request on GitHub",
           "No, keep changes committed to the local branch only"
         ],
         "is_multi_select": false
       },
       {
         "question": "If a pull request is created, should it be merged automatically once CI checks pass?",
         "options": [
           "(Recommended) Yes, monitor CI checks and merge automatically when they pass",
           "No, monitor CI checks but leave the PR open for manual review",
           "Do not monitor CI or auto-merge"
         ],
         "is_multi_select": false
       }
     ]
   }
   ```
   - **Conditional Pre-Release Question (ONLY when Pre-Flight 1.2.4 detected a dispatchable pre-release workflow):**
     Append a 3rd question to the **same** upfront `ask_question` call (omit it completely when no dispatchable pre-release workflow exists):
     - **When the workflow defines a `choice` input (e.g., `track` with `[alpha, beta, rc, snapshot]`):**
       ```json
       {
         "question": "A pre-release workflow (<workflow-file>) was detected. Once the PR is merged into `main`, should it be triggered? (Requires PR creation and merge into `main`)",
         "options": [
           "(Recommended) No, do not trigger the pre-release workflow",
           "Yes, trigger pre-release (<input>=<option-1>)",
           "Yes, trigger pre-release (<input>=<option-2>)"
         ],
         "is_multi_select": false
       }
       ```
       Optional non-choice inputs use their workflow defaults; if any required non-choice input lacks a default, append a concise follow-up question in the same `ask_question` call.
     - **When the workflow defines no `choice` inputs:**
       ```json
       {
         "question": "A pre-release workflow (<workflow-file>) was detected. Once the PR is merged into `main`, should it be triggered? (Requires PR creation and merge into `main`)",
         "options": [
           "(Recommended) No, do not trigger the pre-release workflow",
           "Yes, trigger `<workflow-file>` on `main` after merge"
         ],
         "is_multi_select": false
       }
       ```
   - **Strict `main`-Merge Prerequisite & Contradiction Rule:**
     Triggering the pre-release workflow strictly requires the PR to be created **and** merged into `main`. If the user opts in to pre-release dispatch while selecting `"No, keep changes committed to the local branch only"`, `"No, monitor CI checks but leave the PR open for manual review"`, or `"Do not monitor CI or auto-merge"`, do **not** trigger the workflow—explicitly note in the Phase 1 execution outline and Phase 7 summary that pre-release dispatch is skipped because it requires the PR to be merged into `main`.
4. **Present Execution Outline & Hand Off Cycle 1 (`exit_plan_mode`):**
   - Display a concise bulleted outline of the two-cycle execution plan, parallel worker assignments (if any), confirmed delivery path, and confirmed pre-release dispatch config (`<workflow-file>` + `-f` flags, `skipped`, or `none`).
   - Call `exit_plan_mode` with a symbol-and-file-exact specification for **Executor Cycle 1** (Phase 2), explicitly instructing the Executor to **stop before `git commit` and call `enter_plan_mode`** once centralized `mise` verification passes, alongside task-specific `Re-plan if:` triggers, and carrying forward the confirmed pre-release dispatch config.
   - **Pre-Implemented Dirty Tree Fast-Path:** If the target changes are already implemented and locally verified in the working tree when `/implement` is invoked, execute the Phase 3 5-pillar static audit directly on Planner Turn 1 and hand off a single Executor cycle covering branch creation (`git checkout -b`), autofixes, `mise` re-verification, artifacts, commit, PR, CI, merge, and conditional pre-release dispatch.

---

## 3. Phase 2: Executor Cycle 1 — Branch Setup, Implementation & Centralized `mise` Verification

### 3.1 Branch Isolation & Living Plan Artifact
1. Establish a clean feature/fix branch off the up-to-date base branch:
   ```bash
   git checkout -b <type>/<descriptive-feature-name>
   ```
2. Create or update the living plan artifact (`<appDataDir>/brain/<conversation-id>/implementation_plan.md`, always supplying `ArtifactMetadata` with `UserFacing: true` and `RequestFeedback: false`).

### 3.2 Implementation & Edit-Only Parallel Leaf Contract
- **Inline vs Parallel Execution:**
  - For single-slice ($\le 2$ coupled files) changes, apply minimal, surgical edits directly on the Executor.
  - For multi-slice (2–3 disjoint file sets) changes during an `Orchestrator` Executor turn, invoke all `invoke_subagent(TypeName: "self", Model: "inherit", Workspace: "inherit")` workers **in parallel in the same turn** (inheriting the active Executor—`Helium`/`Hydrogen`; never pass `"helium"` or `"hydrogen"` to `invoke_subagent`; for $\ge 4$ independent modules/files, use `run_workflow` with `model="inherit"`), giving each worker:
    1. Its **exclusive list of owned files** (zero overlap across workers).
    2. Exact target symbols, interfaces, and architectural constraints (e.g., Kotlin line length $\le 140$ chars, MVVM separation, zero-allocation Canvas draw loops, ESLint rules).
    3. **Strict Edit-Only Rule:** Leaf subagents in `Workspace: "inherit"` may only read files and call `edit_file`/`write_file` on their assigned paths—they must **never** invoke `./gradlew`, `npm run format`, `ktlintFormat`, or `git` commands concurrently.
- **Dynamic Plan Updates:** Update `implementation_plan.md` as subtasks complete.

### 3.3 Centralized `mise` Toolchain Verification
After inline edits or all parallel leaf subagents finish, run formatting, linting, unit tests, and compilation **once centrally** on the Executor via `mise`:

```bash
# Formatting & linting checks
mise exec -- npm run lint                 # Frontend / Node
mise exec -- ./gradlew ktlintFormat ktlintCheck # Android / Kotlin
mise run lint                             # If mise task defined

# Unit tests
mise exec -- npm test                     # Frontend / Node
mise exec -- ./gradlew testDebugUnitTest  # Android / Kotlin
mise run test                             # If mise task defined

# Production compilation / build verification
mise exec -- npm run build                # Web / VitePress docs build
mise exec -- ./gradlew assembleDebug      # Android build
mise run build                            # If mise task defined
```

Fix local syntax, lint, or unit test failures until green. If a failure reveals a flawed plan assumption or cross-module design conflict, call `enter_plan_mode` immediately rather than improvising.

### 3.4 Checkpoint 1: Hand Back for Frontier Phase 3 Review (`enter_plan_mode`)
- Keep all verified changes **uncommitted** in the working tree (`git status --short` / `git diff HEAD`).
- Call `enter_plan_mode` with a concise verification report (modified files, `mise` commands run, pass status) so the Frontier Planner wakes in `[plan review]` mode to execute Phase 3.

---

## 4. Phase 3: Frontier Coordinator Code Review (`review` Skill) & Autonomous Autofix

> [!IMPORTANT]
> **Frontier Review Gate Rule (`Orchestrator` Planner / `pro` Tier Only):**
> The 5-pillar static `review` audit MUST execute on the Frontier Planner turn (`[plan review]` in `Orchestrator`, or `pro` tier)—never self-approved by a `Helium`/`Hydrogen`/`flash` worker or non-frontier execution model.

1. **Frontier 5-Pillar Audit (`[plan review]` Turn 2):**
   - Inspect `git diff HEAD` read-only against the 5-pillar rubric defined in the `review` skill (`review/SKILL.md`: **Architecture & Patterns**, **Correctness & Edge Cases**, **Performance & Memory**, **Security & Secrets**, **Testing & Maintainability**).
   - **Autonomous Remediation Policy (Do NOT Call `ask_question`):** During `/implement`, do **not** pause or prompt the user for remediation approval. Specify exact surgical autofixes for **every** finding across all severities (`[CRITICAL]`, `[MAJOR]`, `[MINOR]`, and `[NIT]`).
   - Call `exit_plan_mode` #2 with **Executor Cycle 2** instructions: exact autofix edits (if any), review report artifact specification (`<appDataDir>/brain/<conversation-id>/review-<branch>.md`), commit message, PR title/body, and Phase 4–7 delivery steps.
2. **Apply Autofixes, Re-Verify & Synchronize Artifacts (Executor Cycle 2 Start):**
   - If Phase 3 specified autofixes, apply them and re-run the centralized `mise` verification suite (Section 3.3) to confirm zero regressions. *(If an autofix fails compilation or tests beyond a trivial typo, hand back via `enter_plan_mode`.)* If Phase 3 returned **0 findings (`APPROVED` with no edits)**, skip redundant re-verification and proceed directly to artifact write and commit.
   - Write `<appDataDir>/brain/<conversation-id>/review-<branch>.md` with status `REMEDIATED` / `VERIFIED` (supplying `ArtifactMetadata`) and update `implementation_plan.md`.

---

## 5. Phase 4: Staging & Conventional Commit (Executor Cycle 2)

Stage and commit the verified changes using Conventional Commits format:
```bash
git add <modified-files>
git commit -m "<type>(<scope>): <clear descriptive summary>"
```

- **Branch Handoff Decision:**
  - If the user selected **"No, keep changes committed to the local branch only"** in Phase 1, skip Phases 5 and 6 and proceed directly to **Phase 7: Session Notification & Completion Alert**.
  - Otherwise, proceed autonomously to **Phase 5: Push & Pull Request Creation**.

---

## 6. Phase 5: Push & Pull Request Creation (Executor Cycle 2)

1. **Push Branch:**
   ```bash
   git push -u origin HEAD
   ```
2. **Create Pull Request (`gh` Sandbox Compliance):**
   - Run `gh` from inside the repository directory.
   - **NEVER pass `--repo`** (omitting `--repo` matches Orbit's pre-provisioned empty-org/repo sandbox grants).
   ```bash
   gh pr create --title "<PR Title>" --body "<Detailed markdown description linking to the plan and listing verified changes>"
   ```
3. Record the created PR number and URL.
   - If the user selected **"Do not monitor CI or auto-merge"**, proceed directly to **Phase 7**.
   - Otherwise, proceed to **Phase 6**.

---

## 7. Phase 6: Event-Driven CI Monitoring, Safe Squash-Merge & Pre-Release Dispatch (Executor Cycle 2)

### 7.1 Zero-Token Scheduled CI Monitoring
Monitor GitHub Actions runs from inside the repository directory **without `--repo`** and **without `gh pr checks` / `gh pr status`** (which fail on fine-grained PATs lacking GraphQL `statusCheckRollup` access):

```bash
# List workflow runs for the branch
gh run list --branch <branch-name> --limit 5 --json databaseId,status,conclusion,name,workflowName

# Inspect specific run status
gh run view <run-id> --json status,conclusion
```

- Whenever runs are queued or `in_progress`, schedule a one-shot wakeup via `schedule(DurationSeconds: 25, Prompt: "Check CI run status for <branch-name> and continue /implement Phase 6")` and **end the turn** (never use shell `sleep` polling loops). Sleeping on `schedule` consumes zero tokens and keeps CI checks on the cheap Executor tier.

### 7.2 Evaluate Results, Merge Hygiene & Failure Escalation
1. **If all applicable CI checks pass (`conclusion: "success"`):**
   - If auto-merge was approved upfront, **checkout the base branch BEFORE `--delete-branch`** so deleting the local feature branch never fails due to being checked out at `HEAD`:
     ```bash
     BASE_BRANCH=$(git symbolic-ref refs/remotes/origin/HEAD 2>/dev/null | sed 's@^refs/remotes/origin/@@')
     BASE_BRANCH=${BASE_BRANCH:-main}
     git checkout "$BASE_BRANCH" && gh pr merge <pr-number> --squash --delete-branch && git pull origin "$BASE_BRANCH"
     ```
     Clean up any leftover local feature branch ref if needed (`git branch -D <branch-name> 2>/dev/null || true`) and record the merged base commit SHA.
   - If manual review was selected upfront, leave the PR open and record that all CI checks passed.
2. **If any CI check fails (`conclusion: "failure"`):**
   - Retrieve failure logs:
     ```bash
     gh run view <run-id> --log-failed
     ```
   - **Do NOT merge** and do NOT improvise unreviewed workarounds—call `enter_plan_mode` with the failed job log so the Frontier Planner determines the remediation or halts cleanly.

### 7.3 Conditional Pre-Release Workflow Dispatch (Fire-and-Forget)
Execute **ONLY IF** all four conditions hold:
1. A dispatchable pre-release workflow was detected in Pre-Flight 1.2.4.
2. The user explicitly opted in to pre-release dispatch in Phase 1.
3. Section 7.2 merged the PR cleanly (`gh pr merge` succeeded).
4. GitHub confirms the merged PR targeted **`main`** and is `MERGED`:
   ```bash
   read -r PR_BASE PR_STATE <<< "$(gh pr view <pr-number> --json baseRefName,state -q '"\(.baseRefName) \(.state)"')"
   if [ "$PR_BASE" = "main" ] && [ "$PR_STATE" = "MERGED" ]; then
     # Run from inside the repository directory; NEVER pass --repo; pass workflow basename (e.g. pre-release.yml):
     gh workflow run <workflow-file> --ref main -f <key>=<value>
     # Omit -f flags if no workflow_dispatch inputs apply
   fi
   ```
- **Fire-and-Forget Semantics:** Verify `gh workflow run` exits with code `0`, capture any returned run URL/stdout, and proceed immediately to **Phase 7** (do **not** schedule a polling loop for the pre-release run).
- **Non-`main` Base Branch Skip:** If `PR_BASE != "main"` (e.g., a stacked PR targeting a feature branch), skip dispatch and record the skip reason for Phase 7.
- **Non-Destructive Failure Handling:** If `gh workflow run` exits non-zero (e.g., missing `actions: write` PAT scope or disabled workflow), do **not** revert the merge; record stderr and the exact manual fallback command (`gh workflow run <workflow-file> --ref main ...`) and proceed to Phase 7 with a warning.

---

## 8. Phase 7: Session Notification & Completion Alert

At the conclusion of `/implement` (merged PR, open PR ready for review, local commit, or halted failure), emit a multiplatform session attention notification:

### 8.1 Terminal OSC 777 Notification (Orbit Android, Orbit Web & Modern Terminals)
```bash
# Successful merge completion:
printf '\e]777;notify;Implement Skill;Workflow completed successfully: all changes verified and merged.\a\a'

# Successful merge + pre-release workflow dispatched:
printf '\e]777;notify;Implement Skill;Workflow completed: PR merged to main and pre-release dispatched.\a\a'

# Merged to main, but pre-release workflow dispatch failed:
printf '\e]777;notify;Implement Skill;PR merged to main, but pre-release workflow dispatch failed.\a\a'

# Manual review ready:
printf '\e]777;notify;Implement Skill;Pull Request ready for review. CI checks passed.\a\a'

# Halted on failure:
printf '\e]777;notify;Implement Skill;Workflow halted: CI checks or tests failed.\a\a'
```

### 8.2 System Desktop Notification (Fallback)
```bash
command -v notify-send >/dev/null 2>&1 && notify-send "Implement Skill" "<Summary message>"
```

### 8.3 Final Technical Summary
Output a concise technical summary containing:
- Subtasks executed and delegation path (inline Executor vs parallel edit-only Executor-inherited subagents, `run_workflow`, or `swarm` workers)
- Frontier Phase 3 `review` findings, autofixes applied, and review artifact link
- Centralized `mise` verification results
- Commit SHA and branch name
- PR URL, CI run status, and merge commit SHA
- Pre-release workflow dispatch status (none detected / skipped with reason / dispatched `<workflow-file>` on `main` with inputs & run URL / failed with error & fallback command)
