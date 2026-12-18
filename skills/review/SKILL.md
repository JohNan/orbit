---
name: review
description: Comprehensive dual-mode code review workflow aligned with Orchestrator (Neon). Executes the 5-pillar static audit on the Frontier Planner (Neon / pro) across local diffs or remote PRs (using PAT-safe gh run list CI checks) with hybrid local (mise) verification, presents findings in chat, and hands artifact generation, gh pr review submission, and approved remediations to the Orchestrator Executor (Helium/Hydrogen). Triggers on /review or when the user asks to review changes, diffs, or PRs.
---

# Code Review Skill (`/review`)

An autonomous, dual-mode code review workflow engineered for deep static and dynamic inspection across local changes and remote GitHub Pull Requests.

---

## 1. Trigger Conditions & Target Resolution

This skill triggers when invoked with `/review` or phrases such as "review changes", "review my diff", "review PR #<id>", or "code review".

### 1.1 `Orchestrator (Neon)` Plan/Execute Execution Model
- **Frontier Planner Turn (`Neon` Default — Strictly Read-Only):** Runs Phase 1 target resolution and parallel batched diff/context reads (delegating broad cross-repo caller scans to `invoke_subagent(TypeName: "research", Model: "flash_lite")`; for very large diffs spanning $\ge 6$ independent files/modules, optionally fanning out read-only per-file audits via `run_workflow` with `model="pro"` or `"inherit"`), executes **read-only** Phase 2 dynamic verification commands (lint/test/check only—no mutating formatters), performs the **5-pillar static audit directly on the Frontier Planner (`Neon` / `pro`)** (never delegated to `Helium`, `Hydrogen`, or `flash`), renders the complete findings directly in chat, and invokes `ask_question` when findings exist. Do **not** call `write_file` (`review-<target>.md`) or `gh pr review` while read-only Plan Mode is active.
- **Executor Turn (`Helium (High)` recommended / `Hydrogen (High)` default — After `exit_plan_mode`):** Applies Neon-specified surgical remediations (when approved), re-runs centralized `mise` verification, persists `<appDataDir>/brain/<conversation-id>/review-<target>.md` (with `ArtifactMetadata`), and submits `gh pr review` (in PR mode). Call `enter_plan_mode` if remediation triggers unexpected build/test failures.
- **Standalone Session Fallback:** On standalone `Helium`, `Hydrogen`, or `Flash`, escalate the 5-pillar static audit to `invoke_subagent(TypeName: "research", Model: "pro")` so frontier review depth is preserved.

### Target Resolution Priority Matrix

Resolve the review target deterministically using the following order:

1. **Explicit GitHub PR Argument:**
   - If a PR number (e.g. `123`, `#123`) or PR URL is supplied, target that remote PR:
     ```bash
     gh pr view <pr-id> --json number,title,headRefName,baseRefName,url
     gh pr diff <pr-id>
     ```
2. **Dirty Working Tree (Uncommitted Changes):**
   - If unstaged or staged modifications exist in the active git working directory:
     ```bash
     git status --short
     git diff HEAD
     ```
   - Target the uncommitted working tree diff.
3. **Clean Working Tree on Feature Branch:**
   - If the working tree is clean and the current branch is not the base branch (`main` / `master`):
     ```bash
     BASE_BRANCH=$(git symbolic-ref refs/remotes/origin/HEAD 2>/dev/null | sed 's@^refs/remotes/origin/@@')
     BASE_BRANCH=${BASE_BRANCH:-main}
     git diff origin/${BASE_BRANCH}...HEAD
     ```
   - Target the branch diff against the upstream base branch.
4. **Ambiguous or Clean Base Branch:**
   - If no changes are detected or multiple ambiguous targets exist, prompt the user via `ask_question` to select the target (Local uncommitted changes, Branch diff against base, or specific GitHub PR).

---

## 2. Phase 1: Context & Diff Ingestion

1. **Working Repository Detection:**
   ```bash
   REPO_ROOT=$(git rev-parse --show-toplevel)
   ```
2. **Extract Diff & Changed Files:**
   ```bash
   # For local uncommitted changes:
   git diff HEAD --stat
   git diff HEAD

   # For branch diff against base:
   git diff origin/${BASE_BRANCH}...HEAD --stat
   git diff origin/${BASE_BRANCH}...HEAD

   # For remote GitHub PR:
   gh pr diff <pr-id>
   ```
3. **Map Architectural Context:**
   - Check repo-specific guidelines (e.g. `AGENTS.md` in workspace root or subprojects).
   - Identify module boundaries, tech stack (Kotlin Multiplatform, Jetpack Compose, TypeScript, Node.js), and architectural rules (e.g., zero-allocation draw loops, MVVM separation, line-length constraints).

---

## 3. Phase 2: Hybrid Static & Dynamic Verification

Execute both static architectural analysis and dynamic verification.

### 3.1 Dynamic Verification Gate

For local diffs, execute the relevant project verification commands via `mise`:

```bash
# Frontend / Web:
mise exec -- npm run lint
mise exec -- npm test
mise exec -- npm run build

# Android / Kotlin:
mise exec -- ./gradlew ktlintCheck
mise exec -- ./gradlew testDebugUnitTest
mise exec -- ./gradlew assembleDebug
```

For remote GitHub PRs:
```bash
# Avoid `gh pr checks` / `gh pr status` (HTTP 403 on fine-grained PATs lacking GraphQL statusCheckRollup).
# Resolve `headRefName` and `headRefOid` via `gh pr view <pr-id> --json headRefName,headRefOid`, then query runs:
gh run list --branch "<headRefName>" --limit 5 --json databaseId,status,conclusion,name,workflowName,headSha
```
Record pass/fail statuses and include compiler warnings or test failures in the review findings.

### 3.2 5-Pillar Static Evaluation Matrix

Analyze the diff systematically across five core pillars:

| Pillar | Focus Areas & Evaluation Heuristics |
| :--- | :--- |
| **1. Architecture & Patterns** | Layer boundary adherence, dependency flow, separation of concerns (e.g. MVVM, unidirectional data flow), API design contracts, proper component decomposition. |
| **2. Correctness & Edge Cases** | Null/undefined handling, concurrency/race conditions, error propagation, resource leaks, off-by-one errors, boundary value handling. |
| **3. Performance & Memory** | Allocation bottlenecks in hot loops/draw calls, redundant re-computations or re-renders, unmemoized expensive operations, buffer sizing, unindexed iterations. |
| **4. Security & Secrets** | Exposed secrets/tokens, injection vulnerabilities, unsafe deserialization, missing authorization checks, improper sanitization of external inputs. |
| **5. Testing & Maintainability** | Test coverage for new/modified branches, test determinism, documentation integrity, dead code, code readability, adherence to style guides (e.g. line length limits). |

---

## 4. Phase 3: Severity Classification & Artifact Generation

### 4.1 Severity Classification

Every identified issue MUST be categorized into one of four severity levels:

- `[CRITICAL]`: High risk of data loss, security vulnerability, broken build, or complete feature failure. Blocks approval.
- `[MAJOR]`: Architectural violation, potential regression, unhandled edge case, or severe performance bottleneck. Strongly recommended to fix before merging.
- `[MINOR]`: Suboptimal implementation, missing test coverage for an edge case, or minor code smell.
- `[NIT]`: Stylistic suggestions, naming improvements, or non-blocking documentation touch-ups.

### 4.2 Report Artifact Generation

Generate a structured review report in the artifact directory (`<appDataDir>/brain/<conversation-id>/review-<target>.md`). Under `Orchestrator` read-only Plan Mode, defer `write_file` to the Orchestrator Executor turn after `exit_plan_mode` so in-chat presentation and `ask_question` never fail on Plan Mode's write block.

#### Artifact Report Structure:

```markdown
# Code Review Report: <Target Identifier>

## Executive Summary
- **Target:** `<branch>` / `PR #<id>` / `Local Working Tree`
- **Result:** `APPROVED` | `CHANGES_REQUESTED` | `COMMENT`
- **Dynamic Verification:** Passed / Failed / Pending
- **Findings Summary:** <Count> Critical, <Count> Major, <Count> Minor, <Count> Nits

## Dynamic Checks & Test Status
- Linter / Formatting: Pass / Fail
- Unit Tests: Pass / Fail
- Build / Compilation: Pass / Fail
- CI Status (PR): Pass / Fail / In Progress

## Detailed Findings Matrix

### [CRITICAL] Issue Title
- **Pillar:** Security & Secrets
- **Location:** [path/to/file.kt#L45-L52](file:///abs/path/to/file.kt#L45-L52)
- **Description:** Explanation of vulnerability or defect.
- **Remediation:** Surgical code suggestion or patch.

### [MAJOR] Issue Title
- **Pillar:** Performance & Memory
- **Location:** [path/to/file.ts#L110](file:///abs/path/to/file.ts#L110)
- **Description:** Allocation inside render loop.
- **Remediation:** Pre-allocate or hoist allocation.

### [MINOR] / [NIT] Notes
- ...

## Architectural Observations & Strengths
- Highlights of clean patterns, well-structured logic, or good practices in the diff.
```

---

## 5. Phase 4: Findings Presentation & Delivery Gate

> [!IMPORTANT]
> **Strict Gate: Findings MUST Be Fully Presented Before Triggering Remediation**
> Under no circumstances may `ask_question` be invoked in a blind or empty state without first presenting the complete review findings directly to the user. Writing a report artifact or submitting a GitHub PR review does NOT fulfill user presentation. The user must see the findings, severities, locations, and descriptions in the chat stream before being asked what action to take.

### 4.1 Mandatory In-Chat Findings Presentation
The agent's chat response body MUST explicitly render the complete review breakdown before or alongside any remediation question:

1. **Executive Summary Table:**
   - Target (`branch`, `PR #<id>`, or `working tree`)
   - Review Verdict (`APPROVED` | `CHANGES_REQUESTED` | `COMMENT`)
   - Dynamic Verification Results (linter, unit tests, build status)
   - Severity Breakdown: `<count> Critical, <count> Major, <count> Minor, <count> Nits`

2. **Detailed Findings List (Directly in Chat):**
   List every identified finding so the user does not have to guess or open external files to know what was found:
   - Severity badge: `[CRITICAL]`, `[MAJOR]`, `[MINOR]`, or `[NIT]`
   - Pillar & Title
   - Clickable source link: `[path/to/file.ext#L12-L20](file:///abs/path/to/file.ext#L12-L20)`
   - Concise explanation of the defect or architectural violation
   - Concrete proposed remediation

3. **Artifact Reference:**
   - Clickable link to the generated report (if already written): `[Review Report](file:///absolute/path/to/review-<target>.md)`

### 4.2 GitHub PR Review Submission (PR Mode Only)
If reviewing a remote GitHub PR, submit the review via `gh` (on the Orchestrator Executor turn after `exit_plan_mode` when running under `Orchestrator`):
```bash
# To submit review comments or status:
gh pr review <pr-id> --comment --body "<summary-from-report>"
# Or if requesting changes:
gh pr review <pr-id> --request-changes --body "<summary-of-critical-major-blockers>"
# Or if fully clean:
gh pr review <pr-id> --approve --body "<summary-of-approval>"
```
- **Sandbox Rule:** Execute `gh` from inside the repository directory and omit `--repo` to utilize pre-provisioned execution sandbox grants.

---

## 6. Phase 5: Interactive Remediation Workflow

### 5.1 Zero-Findings Bypass
- If **0 issues** were identified (`Verdict: APPROVED`), do NOT call `ask_question`. Report the approval status, celebrate clean code, and finish the turn.

### 5.2 Context-Rich `ask_question` Invocation
When issues exist, query the user via `ask_question`. The `question` field MUST embed the findings summary directly into the prompt string so that the modal dialog presents full context even if it overlays the chat stream:

```json
{
  "questions": [
    {
      "question": "### Review Findings Summary (<Target>)\n**Verdict:** CHANGES_REQUESTED (1 Critical, 1 Major, 1 Minor)\n\n**Identified Issues:**\n- **[CRITICAL]** [src/auth.ts#L45](file:///abs/path/src/auth.ts#L45) - Unsanitized token in auth header\n- **[MAJOR]** [src/draw.kt#L120](file:///abs/path/src/draw.kt#L120) - Allocation inside Canvas draw loop\n- **[MINOR]** [src/utils.ts#L12](file:///abs/path/src/utils.ts#L12) - Unused helper export\n\nFull Report (if already written): [review-pr-123.md](file:///abs/path/review-pr-123.md)\n\nHow would you like to proceed with these findings?",
      "options": [
        "(Recommended) Automatically apply fixes for Critical and Major issues, then re-verify",
        "Automatically apply all suggested fixes (Critical, Major, Minor, and Nits), then re-verify",
        "Keep changes as-is without applying automated fixes",
        "Select specific findings to remediate"
      ],
      "is_multi_select": false
    }
  ]
}
```

### 5.3 Adaptive Options & Specific Finding Selection
1. **Dynamic Options Tailored to Severities:**
   - If **NO Critical or Major issues exist** (only Minor and/or Nits), omit the "Critical and Major" option and tailor the recommendation:
     - `"(Recommended) Automatically apply suggested fixes for Minor and Nit issues, then re-verify"`
     - `"Keep changes as-is without applying automated fixes"`
     - `"Select specific findings to remediate"`
2. **Specific Finding Selection Flow:**
   - If the user selects `"Select specific findings to remediate"`, immediately prompt with a follow-up `ask_question` with `is_multi_select: true` listing each specific finding as an option:
     ```json
     {
       "questions": [
         {
           "question": "Select which specific findings to remediate:",
           "options": [
             "[CRITICAL] Fix unsanitized token in src/auth.ts#L45",
             "[MAJOR] Hoist allocation out of Canvas draw loop in src/draw.kt#L120",
             "[MINOR] Remove unused helper export in src/utils.ts#L12"
           ],
           "is_multi_select": true
         }
       ]
     }
     ```

### 5.4 Remediation Execution Rules
- When the user selects automated remediation, apply surgical, minimal diffs addressing each target finding.
- Re-run local verification (`mise exec -- ...`) to ensure no regressions were introduced.
- Update the review artifact with the remediation status (`REMEDIATED` / `VERIFIED`).
