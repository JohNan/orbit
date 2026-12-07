# Orbit Standalone Skills Catalog

Optional agent workflow skills opt-in selected at build time via `ORBIT_SKILLS` (or `scripts/orbit-init.sh`).

## Available Skills

| Skill | Summary |
| :--- | :--- |
| `review` | Dual-mode 5-pillar static and dynamic code review workflow (`/review`) |
| `dependabot` | Autonomous Dependabot PR discovery, worktree verification, rebase, and squash-merge workflow (`/dependabot`) |
| `implement` | Two-cycle `Orchestrator` plan implementation workflow with `mise` verification and CI monitoring (`/implement`) |

## Structure

Each skill lives in `skills/<name>/` with a `SKILL.md` manifest (and optional `references/`). During image build, selected skills are copied to `/opt/orbit/addons/.agents/skills/<name>`.
