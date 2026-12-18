---
name: mise_helper
description: Guidelines and instructions for using mise (dev toolchain manager & task runner) to run tasks, manage tool versions (Node, Python, Go, etc.), set environment variables, and execute commands reproducibly.
---

# Mise Helper Skill

This skill provides guidelines and instructions for using `mise` (formerly `rtx`) for local command execution, task running, tool version management, and environment variable configuration inside the execution container.

## 0. Execution Sandbox & System Overview
`mise` is pre-installed in the execution environment (`/usr/bin/mise`) and integrated with bash. Always use `mise` to ensure commands execute within proper toolchain versions and task definitions without modifying global system defaults.

When running commands:
- **Use `mise exec` or `mise run`** to ensure full access to project-scoped environment variables and tools defined in `mise.toml`.
- **Command permissions:** Pre-configured via `command(mise)` permissions.

## 1. Running Tasks (`mise run`)
`mise` manages project tasks defined in `mise.toml` or `.mise/tasks/`:

```bash
# Run a specific task
mise run <task_name>

# Short alias for running tasks
mise r <task_name>

# Common development tasks
mise run build
mise run test
mise run lint
mise run format
```

To list all available tasks in the current repository:
```bash
mise tasks
```

## 2. Command Execution in Mise Environment (`mise exec`)
To execute arbitrary shell commands with toolchain environment variables pre-loaded:

```bash
# Run commands through the active mise environment
mise exec -- <command>

# Examples:
mise exec -- npm run build
mise exec -- npm test
mise exec -- npm run lint
mise exec -- npm run format
```

To execute a command with a temporary or specific tool version override without altering configuration files:
```bash
# Execute with specific runtime versions
mise x node@22 -- npm run build
mise x python@3.12 -- python main.py
mise x go@1.22 -- go test ./...
```

## 3. Tool Version Management (`mise use` & `mise ls`)
Manage runtime tools (Node.js, Python, Go, Rust, Java, etc.) per project or globally:

```bash
# Check currently active tool versions
mise current

# List installed tool versions
mise ls

# Install tools configured in mise.toml / .mise.toml
mise install

# Pin/use a specific tool version in the current directory (creates/updates mise.toml)
mise use node@22
mise use python@3.12
```

## 4. Environment & Configuration (`mise.toml`)
Project-level configuration can be placed in `mise.toml` or `.mise.toml` in the repository root:

```toml
[tools]
node = "22"
python = "3.12"

[env]
NODE_ENV = "development"
PORT = "3000"

[tasks.build]
run = "npm run build"
description = "Build production artifacts"

[tasks.test]
run = "npm test"
description = "Execute test suite"

[tasks.lint]
run = "npm run lint"
description = "Run linter"

[tasks.format]
run = "npm run format"
description = "Format source code"
```

## 5. Troubleshooting & Best Practices
1. **Tool Not Found:** If a binary is missing from PATH, execute the command using `mise exec -- <command>` or run `eval "$(mise activate bash)"`.
2. **Trust Configuration:** If `mise` warns about untrusted configuration files when operating in a workspace directory, run:
   ```bash
   mise trust
   ```
3. **Reproducibility:** Prefer `mise run <task>` or `mise exec -- <command>` over invoking global binaries directly to guarantee reproducible runtime execution.
4. **`Orchestrator (Neon)` Plan vs. Execute Separation:** Read-only inspection and verification (`mise tasks`, `mise current`, `mise exec -- npm run lint`, `mise exec -- ./gradlew testDebugUnitTest`) are safe to observe in Plan Mode; mutating tasks (`mise install`, `mise use`, `ktlintFormat`, `npm run format`) run on the Orchestrator Executor turn after `exit_plan_mode`.
5. **Centralized Chained Verification:** Chain related checks in a single shell invocation (e.g., `mise exec -- ./gradlew ktlintFormat testDebugUnitTest`) and run builds/formatters centrally on the Executor rather than concurrently across parallel edit-only leaf subagents.
