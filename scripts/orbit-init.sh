#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

# ------------------------------------------------------------------------------
# Defaults & CLI State
# ------------------------------------------------------------------------------
NON_INTERACTIVE=0
CONFIG_DIR="${ORBIT_CONFIG_DIR:-$HOME/.config/orbit}"
WORKSPACE_DIR_VAL="${WORKSPACE_DIR:-$HOME/projects}"
WORKSPACE_DIR_CLI_SET=0
ADDONS_CLI=""
ADDONS_CLI_SET=0
SKILLS_CLI=""
SKILLS_CLI_SET=0
PROJECT_NAME_CLI=""
PROJECT_NAME_CLI_SET=0
IMPORT_ENV_FILE=""
SYMLINK_ENV=0
SYMLINK_ENV_SET=0

# ------------------------------------------------------------------------------
# Color & Terminal Handling (Orbit TrueColor Theme)
# ------------------------------------------------------------------------------
USE_COLOR=1
if [ -n "${NO_COLOR:-}" ] || [ ! -t 1 ]; then
  USE_COLOR=0
fi

C_RESET=""
C_BOLD=""
C_DIM=""
C_SKY=""
C_INDIGO=""
C_BRAND=""
C_ROSE=""
C_LAVENDER=""
C_SLATE=""
C_TEXT=""
C_EMERALD=""
C_AMBER=""
C_RED=""

init_colors() {
  if [ "$USE_COLOR" -eq 1 ]; then
    C_RESET=$'\e[0m'
    C_BOLD=$'\e[1m'
    C_DIM=$'\e[2m'
    C_SKY=$'\e[38;2;56;189;248m'
    C_INDIGO=$'\e[38;2;129;140;248m'
    C_BRAND=$'\e[38;2;99;102;241m'
    C_ROSE=$'\e[38;2;244;63;94m'
    C_LAVENDER=$'\e[38;2;165;180;252m'
    C_SLATE=$'\e[38;2;100;116;139m'
    C_TEXT=$'\e[38;2;226;232;240m'
    C_EMERALD=$'\e[38;2;16;185;129m'
    C_AMBER=$'\e[38;2;245;158;11m'
    C_RED=$'\e[38;2;239;68;68m'
  fi
}

ORIG_STTY=""
TUI_ACTIVE=0

cleanup() {
  if [ -n "${ORIG_STTY:-}" ]; then
    stty "$ORIG_STTY" 2>/dev/null || true
  fi
  if [ "${TUI_ACTIVE:-0}" -eq 1 ]; then
    printf '\e[?25h%s' "$C_RESET"
  fi
}
trap cleanup EXIT INT TERM

# ------------------------------------------------------------------------------
# Usage & Argument Parsing
# ------------------------------------------------------------------------------
usage() {
  cat <<'EOF'
Usage: orbit-init.sh [OPTIONS]

Initialize Orbit container configuration, modular addons, standalone skills,
Compose file chain, and host override files.

Options:
  --non-interactive        Run without interactive prompts
  --config-dir <dir>       Host config directory (default: ~/.config/orbit)
  --workspace-dir <dir>    Host workspace directory (default: ~/projects)
  --addons <csv>           Comma-separated addon names (e.g. podman,mise,gh)
  --skills <csv>           Comma-separated standalone skill names (e.g. review,implement)
  --project-name <name>    Optional COMPOSE_PROJECT_NAME
  --import-env <file>      Import baseline variables from an existing .env file
  --symlink-env            Create/update <repo>/.env -> <config-dir>/.env symlink
  -h, --help               Show this help message
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --non-interactive)
      NON_INTERACTIVE=1
      shift
      ;;
    --config-dir)
      [ "$#" -ge 2 ] || { echo "Error: --config-dir requires an argument" >&2; exit 1; }
      CONFIG_DIR="$2"
      shift 2
      ;;
    --workspace-dir)
      [ "$#" -ge 2 ] || { echo "Error: --workspace-dir requires an argument" >&2; exit 1; }
      WORKSPACE_DIR_VAL="$2"
      WORKSPACE_DIR_CLI_SET=1
      shift 2
      ;;
    --addons)
      [ "$#" -ge 2 ] || { echo "Error: --addons requires an argument" >&2; exit 1; }
      ADDONS_CLI="$2"
      ADDONS_CLI_SET=1
      shift 2
      ;;
    --skills)
      [ "$#" -ge 2 ] || { echo "Error: --skills requires an argument" >&2; exit 1; }
      SKILLS_CLI="$2"
      SKILLS_CLI_SET=1
      shift 2
      ;;
    --project-name)
      [ "$#" -ge 2 ] || { echo "Error: --project-name requires an argument" >&2; exit 1; }
      PROJECT_NAME_CLI="$2"
      PROJECT_NAME_CLI_SET=1
      shift 2
      ;;
    --import-env)
      [ "$#" -ge 2 ] || { echo "Error: --import-env requires an argument" >&2; exit 1; }
      IMPORT_ENV_FILE="$2"
      shift 2
      ;;
    --symlink-env)
      SYMLINK_ENV=1
      SYMLINK_ENV_SET=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Error: unknown argument '$1'" >&2
      usage >&2
      exit 1
      ;;
  esac
done

init_colors

if [ "$NON_INTERACTIVE" -eq 0 ] && { [ ! -t 0 ] || [ ! -t 1 ]; }; then
  echo "Error: interactive mode requires a TTY; pass --non-interactive for scripted runs." >&2
  exit 1
fi

# ------------------------------------------------------------------------------
# Helpers
# ------------------------------------------------------------------------------
trim() {
  local s="$1"
  s="${s#"${s%%[![:space:]]*}"}"
  s="${s%"${s##*[![:space:]]}"}"
  printf '%s' "$s"
}

expand_tilde() {
  local p="$1"
  case "$p" in
    "~") printf '%s' "$HOME" ;;
    "~/"*) printf '%s/%s' "$HOME" "${p#~/}" ;;
    *) printf '%s' "$p" ;;
  esac
}

validate_name() {
  local kind="$1"
  local name="$2"
  if [ -z "$name" ] || [[ "$name" == *".."* ]] || [[ "$name" == *"/"* ]] || [[ ! "$name" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "Error: invalid ${kind} name '${name}'" >&2
    exit 1
  fi
}

read_conf_field() {
  local conf_file="$1"
  local key="$2"
  local line val=""
  if [ -f "$conf_file" ]; then
    line="$(grep -E "^[[:space:]]*${key}=" "$conf_file" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      val="${line#*=}"
      val="$(trim "$val")"
      val="${val#\"}"
      val="${val%\"}"
      val="${val#\'}"
      val="${val%\'}"
    fi
  fi
  printf '%s' "$val"
}

# ------------------------------------------------------------------------------
# Discover Addons & Standalone Skills
# ------------------------------------------------------------------------------
ALL_ADDONS=()
declare -A ADDON_DESC=()
declare -A ADDON_DEPS=()
declare -A ADDON_HAS_COMPOSE=()
declare -A ADDON_SELECTED=()

if [ -d "${REPO_ROOT}/addons" ]; then
  while IFS= read -r conf_file; do
    addon_dir="$(dirname "$conf_file")"
    name="$(basename "$addon_dir")"
    validate_name "addon" "$name"
    ALL_ADDONS+=("$name")
    ADDON_DESC["$name"]="$(read_conf_field "$conf_file" "DESCRIPTION")"
    ADDON_DEPS["$name"]="$(read_conf_field "$conf_file" "DEPENDS")"
    if [ -f "${addon_dir}/compose.yml" ]; then
      ADDON_HAS_COMPOSE["$name"]=1
    else
      ADDON_HAS_COMPOSE["$name"]=0
    fi
    ADDON_SELECTED["$name"]=0
  done < <(find "${REPO_ROOT}/addons" -mindepth 2 -maxdepth 2 -name 'addon.conf' | sort)
fi

ALL_SKILLS=()
declare -A SKILL_DESC=()
declare -A SKILL_SELECTED=()

read_skill_description() {
  local skill_md="$1"
  local desc=""
  if [ -f "$skill_md" ]; then
    desc="$(grep -E '^description:' "$skill_md" | head -n 1 | sed 's/^description:[[:space:]]*//' || true)"
    desc="${desc#\"}"
    desc="${desc%\"}"
    desc="${desc#\'}"
    desc="${desc%\'}"
  fi
  if [ "${#desc}" -gt 72 ]; then
    desc="${desc:0:69}..."
  fi
  printf '%s' "$desc"
}

if [ -d "${REPO_ROOT}/skills" ]; then
  while IFS= read -r skill_dir; do
    sname="$(basename "$skill_dir")"
    validate_name "skill" "$sname"
    ALL_SKILLS+=("$sname")
    SKILL_DESC["$sname"]="$(read_skill_description "${skill_dir}/SKILL.md")"
    SKILL_SELECTED["$sname"]=0
  done < <(find "${REPO_ROOT}/skills" -mindepth 1 -maxdepth 1 -type d | sort)
fi

# ------------------------------------------------------------------------------
# Load Existing / Imported .env Defaults
# ------------------------------------------------------------------------------
declare -A ENV_MAP=()
EXTRA_ENV_KEYS=()
declare -A MANAGED_KEYS=(
  [ORBIT_CONFIG_DIR]=1
  [WORKSPACE_DIR]=1
  [ORBIT_ADDONS]=1
  [ORBIT_SKILLS]=1
  [COMPOSE_PROJECT_NAME]=1
  [COMPOSE_FILE]=1
  [BACKEND_PORT]=1
  [API_PORT]=1
  [FRONTEND_PORT]=1
  [AGY_DEFAULT_MODEL]=1
  [ORBIT_TOOL_PERMISSION]=1
  [ORBIT_AUTO_UPDATE]=1
  [ORBIT_AUTH_TOKEN]=1
  [ORBIT_PODMAN_APPARMOR]=1
)

load_env_file() {
  local file="$1"
  [ -f "$file" ] || return 0
  local line key val
  while IFS= read -r line || [ -n "$line" ]; do
    line="$(trim "$line")"
    [ -n "$line" ] || continue
    case "$line" in
      \#*) continue ;;
    esac
    line="${line#export }"
    [[ "$line" == *"="* ]] || continue
    key="$(trim "${line%%=*}")"
    val="${line#*=}"
    val="$(trim "$val")"
    if [[ "$val" =~ ^\"(.*)\"$ ]]; then
      val="${BASH_REMATCH[1]}"
      val="${val//\$\$/\$}"
      val="${val//\\\"/\"}"
      val="${val//\\\\/\\}"
    elif [[ "$val" =~ ^\'(.*)\'$ ]]; then
      val="${BASH_REMATCH[1]}"
    fi
    if [[ "$key" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
      if [ -z "${ENV_MAP[$key]+set}" ] && [ -z "${MANAGED_KEYS[$key]:-}" ]; then
        EXTRA_ENV_KEYS+=("$key")
      fi
      ENV_MAP["$key"]="$val"
    fi
  done < "$file"
}

CONFIG_DIR="$(expand_tilde "$CONFIG_DIR")"
WORKSPACE_DIR_VAL="$(expand_tilde "$WORKSPACE_DIR_VAL")"

if [ -f "${CONFIG_DIR}/.env" ]; then
  load_env_file "${CONFIG_DIR}/.env"
fi
if [ -n "$IMPORT_ENV_FILE" ]; then
  IMPORT_ENV_FILE="$(expand_tilde "$IMPORT_ENV_FILE")"
  if [ ! -f "$IMPORT_ENV_FILE" ]; then
    echo "Error: --import-env file not found: ${IMPORT_ENV_FILE}" >&2
    exit 1
  fi
  load_env_file "$IMPORT_ENV_FILE"
fi

apply_env_defaults() {
  if [ "$WORKSPACE_DIR_CLI_SET" -eq 0 ] && [ -n "${ENV_MAP[WORKSPACE_DIR]:-}" ]; then
    WORKSPACE_DIR_VAL="$(expand_tilde "${ENV_MAP[WORKSPACE_DIR]}")"
  fi

  DEFAULT_ADDONS_CSV="${ENV_MAP[ORBIT_ADDONS]:-}"
  if [ "$ADDONS_CLI_SET" -eq 1 ]; then
    DEFAULT_ADDONS_CSV="$ADDONS_CLI"
  fi

  DEFAULT_SKILLS_CSV="${ENV_MAP[ORBIT_SKILLS]:-}"
  if [ "$SKILLS_CLI_SET" -eq 1 ]; then
    DEFAULT_SKILLS_CSV="$SKILLS_CLI"
  fi

  if [ "$PROJECT_NAME_CLI_SET" -eq 1 ]; then
    COMPOSE_PROJECT_NAME_VAL="$PROJECT_NAME_CLI"
  else
    COMPOSE_PROJECT_NAME_VAL="${ENV_MAP[COMPOSE_PROJECT_NAME]:-}"
  fi

  BACKEND_PORT_VAL="${ENV_MAP[BACKEND_PORT]:-7681}"
  API_PORT_VAL="${ENV_MAP[API_PORT]:-7682}"
  FRONTEND_PORT_VAL="${ENV_MAP[FRONTEND_PORT]:-5173}"
  AGY_DEFAULT_MODEL_VAL="${ENV_MAP[AGY_DEFAULT_MODEL]:-}"
  ORBIT_TOOL_PERMISSION_VAL="${ENV_MAP[ORBIT_TOOL_PERMISSION]:-}"
  ORBIT_AUTO_UPDATE_VAL="${ENV_MAP[ORBIT_AUTO_UPDATE]:-true}"
  ORBIT_AUTH_TOKEN_VAL="${ENV_MAP[ORBIT_AUTH_TOKEN]:-}"
  ORBIT_PODMAN_APPARMOR_VAL="${ENV_MAP[ORBIT_PODMAN_APPARMOR]:-unconfined}"
}

populate_selections() {
  local item
  for item in "${ALL_ADDONS[@]}"; do
    ADDON_SELECTED["$item"]=0
  done
  for item in "${ALL_SKILLS[@]}"; do
    SKILL_SELECTED["$item"]=0
  done

  for item in ${DEFAULT_ADDONS_CSV//,/ }; do
    [ -n "$item" ] || continue
    select_addon_with_deps "$item"
  done

  for item in ${DEFAULT_SKILLS_CSV//,/ }; do
    [ -n "$item" ] || continue
    validate_name "skill" "$item"
    if ! skill_exists "$item"; then
      echo "Error: unknown skill '${item}'" >&2
      exit 1
    fi
    SKILL_SELECTED["$item"]=1
  done
}

apply_env_defaults

# ------------------------------------------------------------------------------
# Dependency Resolution Helpers
# ------------------------------------------------------------------------------
addon_exists() {
  local target="$1"
  local a
  for a in "${ALL_ADDONS[@]}"; do
    if [ "$a" = "$target" ]; then
      return 0
    fi
  done
  return 1
}

skill_exists() {
  local target="$1"
  local s
  for s in "${ALL_SKILLS[@]}"; do
    if [ "$s" = "$target" ]; then
      return 0
    fi
  done
  return 1
}

select_addon_with_deps() {
  local name="$1"
  validate_name "addon" "$name"
  if ! addon_exists "$name"; then
    echo "Error: unknown addon '${name}'" >&2
    exit 1
  fi
  ADDON_SELECTED["$name"]=1
  local deps_raw="${ADDON_DEPS[$name]//,/ }"
  local dep
  for dep in $deps_raw; do
    [ -n "$dep" ] || continue
    if [ "${ADDON_SELECTED[$dep]:-0}" -eq 0 ]; then
      select_addon_with_deps "$dep"
    fi
  done
}

# Pre-populate initial addon & skill selections
populate_selections

# Topological ordering of currently selected addons
RESOLVED_ADDONS=()
declare -A TOPO_STATE=()

topo_visit() {
  local name="$1"
  local state="${TOPO_STATE[$name]:-}"
  if [ "$state" = "visited" ]; then
    return 0
  fi
  if [ "$state" = "visiting" ]; then
    echo "Error: cyclic addon dependency involving '${name}'" >&2
    exit 1
  fi
  TOPO_STATE["$name"]="visiting"
  local deps_raw="${ADDON_DEPS[$name]//,/ }"
  local dep
  for dep in $deps_raw; do
    [ -n "$dep" ] || continue
    topo_visit "$dep"
  done
  TOPO_STATE["$name"]="visited"
  RESOLVED_ADDONS+=("$name")
}

compute_resolved_addons() {
  RESOLVED_ADDONS=()
  TOPO_STATE=()
  local a
  for a in "${ALL_ADDONS[@]}"; do
    if [ "${ADDON_SELECTED[$a]:-0}" -eq 1 ]; then
      topo_visit "$a"
    fi
  done
}

required_by_list() {
  local target="$1"
  local holders=()
  local a deps_raw dep
  for a in "${ALL_ADDONS[@]}"; do
    [ "${ADDON_SELECTED[$a]:-0}" -eq 1 ] || continue
    [ "$a" != "$target" ] || continue
    deps_raw="${ADDON_DEPS[$a]//,/ }"
    for dep in $deps_raw; do
      if [ "$dep" = "$target" ]; then
        holders+=("$a")
        break
      fi
    done
  done
  local IFS=", "
  printf '%s' "${holders[*]}"
}

# ------------------------------------------------------------------------------
# Orbit TUI Rendering Primitives
# ------------------------------------------------------------------------------
BOX_WIDTH=76

repeat_char() {
  local ch="$1"
  local count="$2"
  local out=""
  local i
  for ((i = 0; i < count; i++)); do
    out+="$ch"
  done
  printf '%s' "$out"
}

render_header() {
  local step="$1"
  local rail=""
  local labels=("1 Paths" "2 Addons" "3 Skills" "4 Runtime" "5 Review")
  local i idx
  for ((i = 0; i < ${#labels[@]}; i++)); do
    idx=$((i + 1))
    if [ "$idx" -lt "$step" ]; then
      rail+="${C_EMERALD}✓ ${labels[$i]}${C_RESET}"
    elif [ "$idx" -eq "$step" ]; then
      rail+="${C_BOLD}${C_SKY}● ${labels[$i]}${C_RESET}"
    else
      rail+="${C_SLATE}○ ${labels[$i]}${C_RESET}"
    fi
    if [ "$idx" -lt "${#labels[@]}" ]; then
      rail+="${C_SLATE} · ${C_RESET}"
    fi
  done

  printf '\e[2J\e[H'
  printf '%s\n' "${C_SKY}   ____  _____  ____  _____ _______ ${C_RESET}"
  printf '%s\n' "${C_INDIGO}  / __ \\|  __ \\|  _ \\|_   _|__   __|${C_RESET}  ${C_LAVENDER}Orbit Modular Environment Setup${C_RESET}"
  printf '%s\n' "${C_BRAND} | |  | | |__) | |_) | | |    | |   ${C_RESET}  ${C_SLATE}Slim Core + Opt-In Addons & Skills${C_RESET}"
  printf '%s\n' "${C_ROSE}  \\____/|_|  \\_\\____/_____|   |_|   ${C_RESET}"
  printf '\n'
  printf '  %s\n\n' "$rail"
}

draw_box_top() {
  local title="$1"
  local title_len=${#title}
  local inner=$((BOX_WIDTH - 2))
  local dashes=$((inner - title_len - 3))
  [ "$dashes" -ge 1 ] || dashes=1
  printf '  %s╭─ %s%s%s %s╮%s\n' \
    "$C_INDIGO" "$C_BOLD$C_TEXT" "$title" "$C_RESET$C_INDIGO" "$(repeat_char '─' "$dashes")" "$C_RESET"
}

draw_box_bottom() {
  local inner=$((BOX_WIDTH - 2))
  printf '  %s╰%s╯%s\n' "$C_INDIGO" "$(repeat_char '─' "$inner")" "$C_RESET"
}

read_key() {
  local key="" seq=""
  IFS= read -rsn1 key || { printf 'QUIT'; return; }
  if [ "$key" = $'\e' ]; then
    IFS= read -rsn2 -t 0.05 seq || true
    case "$seq" in
      '[A'|'OA') printf 'UP' ;;
      '[B'|'OB') printf 'DOWN' ;;
      '[C'|'OC') printf 'RIGHT' ;;
      '[D'|'OD') printf 'LEFT' ;;
      *) printf 'ESC' ;;
    esac
  elif [ "$key" = "" ]; then
    printf 'ENTER'
  elif [ "$key" = " " ]; then
    printf 'SPACE'
  else
    printf '%s' "$key"
  fi
}

prompt_line() {
  local label="$1"
  local current="$2"
  local input=""
  printf '\e[?25h' >&2
  if [ -n "$ORIG_STTY" ]; then
    stty "$ORIG_STTY" 2>/dev/null || true
  fi
  printf '  %s%s%s %s[%s]%s: ' "$C_LAVENDER" "$label" "$C_RESET" "$C_SLATE" "$current" "$C_RESET" >&2
  IFS= read -r input || exit 130
  input="$(trim "$input")"
  if [ -z "$input" ]; then
    printf '%s' "$current"
  else
    printf '%s' "$input"
  fi
}

# ------------------------------------------------------------------------------
# Interactive 5-Step Wizard
# ------------------------------------------------------------------------------
run_interactive() {
  TUI_ACTIVE=1
  ORIG_STTY="$(stty -g 2>/dev/null || true)"

  # Step 1: Paths
  render_header 1
  draw_box_top "Step 1 · Host Paths & Project"
  printf '  %s│%s %sConfigure where Orbit persists overrides, persona, and workspaces.%s\n' \
    "$C_INDIGO" "$C_RESET" "$C_SLATE" "$C_RESET"
  draw_box_bottom
  printf '\n'
  local val
  local prev_config_dir="$CONFIG_DIR"
  val="$(prompt_line "Orbit Config Dir" "$CONFIG_DIR")"
  CONFIG_DIR="$(expand_tilde "$val")"
  # Reload existing .env if user pointed to a different config dir with an existing .env
  if [ "$CONFIG_DIR" != "$prev_config_dir" ] && [ -f "${CONFIG_DIR}/.env" ] && [ -z "$IMPORT_ENV_FILE" ]; then
    ENV_MAP=()
    EXTRA_ENV_KEYS=()
    load_env_file "${CONFIG_DIR}/.env"
    apply_env_defaults
    populate_selections
  fi
  val="$(prompt_line "Workspace Dir   " "$WORKSPACE_DIR_VAL")"
  WORKSPACE_DIR_VAL="$(expand_tilde "$val")"
  COMPOSE_PROJECT_NAME_VAL="$(prompt_line "Project Name (optional)" "$COMPOSE_PROJECT_NAME_VAL")"

  # Step 2: Addons Checklist
  local cursor=0
  local notice=""
  local count="${#ALL_ADDONS[@]}"
  if [ "$count" -gt 0 ]; then
    stty -echo -icanon min 1 time 0 2>/dev/null || true
    printf '\e[?25l'
    while true; do
      render_header 2
      draw_box_top "Step 2 · Modular Addons"
      printf '  %s│%s %s↑/↓ or j/k move · Space toggle · a toggle all · Enter confirm · q quit%s\n' \
        "$C_INDIGO" "$C_RESET" "$C_SLATE" "$C_RESET"
      printf '  %s│%s\n' "$C_INDIGO" "$C_RESET"
      local i name mark pointer desc req_by badge line_color
      for ((i = 0; i < count; i++)); do
        name="${ALL_ADDONS[$i]}"
        desc="${ADDON_DESC[$name]:-}"
        if [ "${ADDON_SELECTED[$name]:-0}" -eq 1 ]; then
          mark="${C_EMERALD}[✓]${C_RESET}"
        else
          mark="${C_SLATE}[ ]${C_RESET}"
        fi
        if [ "$i" -eq "$cursor" ]; then
          pointer="${C_SKY}❯${C_RESET}"
          line_color="${C_BOLD}${C_TEXT}"
        else
          pointer=" "
          line_color="${C_TEXT}"
        fi
        req_by="$(required_by_list "$name")"
        badge=""
        if [ -n "$req_by" ]; then
          badge=" ${C_AMBER}(← required by ${req_by})${C_RESET}"
        elif [ "${ADDON_HAS_COMPOSE[$name]:-0}" -eq 1 ]; then
          badge=" ${C_LAVENDER}[compose]${C_RESET}"
        fi
        printf '  %s│%s %s %s %s%-12s%s %s%s%s%s\n' \
          "$C_INDIGO" "$C_RESET" "$pointer" "$mark" "$line_color" "$name" "$C_RESET" "$C_SLATE" "$desc" "$C_RESET" "$badge"
      done
      if [ -n "$notice" ]; then
        printf '  %s│%s %s⚠ %s%s\n' "$C_INDIGO" "$C_RESET" "$C_AMBER" "$notice" "$C_RESET"
      fi
      draw_box_bottom

      local key
      key="$(read_key)"
      notice=""
      case "$key" in
        UP|k|K)
          cursor=$(( (cursor - 1 + count) % count ))
          ;;
        DOWN|j|J)
          cursor=$(( (cursor + 1) % count ))
          ;;
        SPACE)
          name="${ALL_ADDONS[$cursor]}"
          if [ "${ADDON_SELECTED[$name]:-0}" -eq 1 ]; then
            req_by="$(required_by_list "$name")"
            if [ -n "$req_by" ]; then
              notice="Cannot disable '${name}' while required by: ${req_by}"
            else
              ADDON_SELECTED["$name"]=0
            fi
          else
            select_addon_with_deps "$name"
          fi
          ;;
        a|A)
          local all_on=1
          for name in "${ALL_ADDONS[@]}"; do
            if [ "${ADDON_SELECTED[$name]:-0}" -eq 0 ]; then
              all_on=0
              break
            fi
          done
          if [ "$all_on" -eq 1 ]; then
            for name in "${ALL_ADDONS[@]}"; do
              ADDON_SELECTED["$name"]=0
            done
          else
            for name in "${ALL_ADDONS[@]}"; do
              select_addon_with_deps "$name"
            done
          fi
          ;;
        ENTER)
          break
          ;;
        q|Q|QUIT)
          printf '\n'
          exit 0
          ;;
      esac
    done
  fi

  # Step 3: Standalone Skills Checklist
  cursor=0
  local scount="${#ALL_SKILLS[@]}"
  if [ "$scount" -gt 0 ]; then
    stty -echo -icanon min 1 time 0 2>/dev/null || true
    printf '\e[?25l'
    while true; do
      render_header 3
      draw_box_top "Step 3 · Standalone Agent Skills"
      printf '  %s│%s %s↑/↓ or j/k move · Space toggle · a toggle all · Enter confirm · q quit%s\n' \
        "$C_INDIGO" "$C_RESET" "$C_SLATE" "$C_RESET"
      printf '  %s│%s\n' "$C_INDIGO" "$C_RESET"
      local i sname mark pointer desc line_color
      for ((i = 0; i < scount; i++)); do
        sname="${ALL_SKILLS[$i]}"
        desc="${SKILL_DESC[$sname]:-}"
        if [ "${SKILL_SELECTED[$sname]:-0}" -eq 1 ]; then
          mark="${C_EMERALD}[✓]${C_RESET}"
        else
          mark="${C_SLATE}[ ]${C_RESET}"
        fi
        if [ "$i" -eq "$cursor" ]; then
          pointer="${C_SKY}❯${C_RESET}"
          line_color="${C_BOLD}${C_TEXT}"
        else
          pointer=" "
          line_color="${C_TEXT}"
        fi
        printf '  %s│%s %s %s %s%-12s%s %s%s%s\n' \
          "$C_INDIGO" "$C_RESET" "$pointer" "$mark" "$line_color" "$sname" "$C_RESET" "$C_SLATE" "$desc" "$C_RESET"
      done
      draw_box_bottom

      local key
      key="$(read_key)"
      case "$key" in
        UP|k|K)
          cursor=$(( (cursor - 1 + scount) % scount ))
          ;;
        DOWN|j|J)
          cursor=$(( (cursor + 1) % scount ))
          ;;
        SPACE)
          sname="${ALL_SKILLS[$cursor]}"
          if [ "${SKILL_SELECTED[$sname]:-0}" -eq 1 ]; then
            SKILL_SELECTED["$sname"]=0
          else
            SKILL_SELECTED["$sname"]=1
          fi
          ;;
        a|A)
          local all_on=1
          for sname in "${ALL_SKILLS[@]}"; do
            if [ "${SKILL_SELECTED[$sname]:-0}" -eq 0 ]; then
              all_on=0
              break
            fi
          done
          for sname in "${ALL_SKILLS[@]}"; do
            SKILL_SELECTED["$sname"]=$(( 1 - all_on ))
          done
          ;;
        ENTER)
          break
          ;;
        q|Q|QUIT)
          printf '\n'
          exit 0
          ;;
      esac
    done
  fi

  # Step 4: Runtime Settings
  render_header 4
  draw_box_top "Step 4 · Runtime Configuration"
  printf '  %s│%s %sPress Enter to keep the current/default value.%s\n' \
    "$C_INDIGO" "$C_RESET" "$C_SLATE" "$C_RESET"
  draw_box_bottom
  printf '\n'
  BACKEND_PORT_VAL="$(prompt_line "Backend PTY Port " "$BACKEND_PORT_VAL")"
  API_PORT_VAL="$(prompt_line "Backend API Port " "$API_PORT_VAL")"
  FRONTEND_PORT_VAL="$(prompt_line "Frontend Web Port" "$FRONTEND_PORT_VAL")"
  AGY_DEFAULT_MODEL_VAL="$(prompt_line "Default AGY Model (empty=preserve)" "$AGY_DEFAULT_MODEL_VAL")"
  ORBIT_TOOL_PERMISSION_VAL="$(prompt_line "Tool Permission (empty=preserve)" "$ORBIT_TOOL_PERMISSION_VAL")"
  ORBIT_AUTO_UPDATE_VAL="$(prompt_line "Auto-Update CLI (true/false)" "$ORBIT_AUTO_UPDATE_VAL")"
  if [ "${ADDON_SELECTED[podman]:-0}" -eq 1 ]; then
    ORBIT_PODMAN_APPARMOR_VAL="$(prompt_line "Podman AppArmor Profile" "$ORBIT_PODMAN_APPARMOR_VAL")"
  fi

  # Step 5: Review & Confirm
  compute_resolved_addons
  local selected_skills_preview=()
  for sname in "${ALL_SKILLS[@]}"; do
    if [ "${SKILL_SELECTED[$sname]:-0}" -eq 1 ]; then
      selected_skills_preview+=("$sname")
    fi
  done

  render_header 5
  draw_box_top "Step 5 · Review & Write Configuration"
  printf '  %s│%s %sConfig Dir  :%s %s\n' "$C_INDIGO" "$C_RESET" "$C_LAVENDER" "$C_RESET" "$CONFIG_DIR"
  printf '  %s│%s %sWorkspace   :%s %s\n' "$C_INDIGO" "$C_RESET" "$C_LAVENDER" "$C_RESET" "$WORKSPACE_DIR_VAL"
  printf '  %s│%s %sAddons      :%s %s\n' "$C_INDIGO" "$C_RESET" "$C_LAVENDER" "$C_RESET" "${RESOLVED_ADDONS[*]:-none}"
  printf '  %s│%s %sSkills      :%s %s\n' "$C_INDIGO" "$C_RESET" "$C_LAVENDER" "$C_RESET" "${selected_skills_preview[*]:-none}"
  printf '  %s│%s %sPorts       :%s backend=%s api=%s frontend=%s\n' \
    "$C_INDIGO" "$C_RESET" "$C_LAVENDER" "$C_RESET" "$BACKEND_PORT_VAL" "$API_PORT_VAL" "$FRONTEND_PORT_VAL"
  draw_box_bottom
  printf '\n'

  if [ "$SYMLINK_ENV_SET" -eq 0 ]; then
    local link_ans
    link_ans="$(prompt_line "Symlink ${REPO_ROOT}/.env -> ${CONFIG_DIR}/.env? (y/N)" "n")"
    case "$link_ans" in
      y|Y|yes|YES) SYMLINK_ENV=1 ;;
      *) SYMLINK_ENV=0 ;;
    esac
  fi

  local confirm_ans
  confirm_ans="$(prompt_line "Write configuration files now? (Y/n)" "y")"
  case "$confirm_ans" in
    n|N|no|NO)
      printf '%sAborted without writing files.%s\n' "$C_AMBER" "$C_RESET"
      exit 0
      ;;
  esac
}

if [ "$NON_INTERACTIVE" -eq 0 ]; then
  run_interactive
fi

# ------------------------------------------------------------------------------
# Compute Final Values & Write Output Files
# ------------------------------------------------------------------------------
compute_resolved_addons

FINAL_SKILLS=()
for sname in "${ALL_SKILLS[@]}"; do
  if [ "${SKILL_SELECTED[$sname]:-0}" -eq 1 ]; then
    FINAL_SKILLS+=("$sname")
  fi
done

join_csv() {
  local IFS=","
  printf '%s' "$*"
}

ADDONS_CSV="$(join_csv "${RESOLVED_ADDONS[@]}")"
SKILLS_CSV="$(join_csv "${FINAL_SKILLS[@]}")"

# Build COMPOSE_FILE chain: relative docker-compose.yml + relative addons/<name>/compose.yml + absolute $CONFIG_DIR/compose.override.yml
COMPOSE_CHAIN=("docker-compose.yml")
for addon in "${RESOLVED_ADDONS[@]}"; do
  if [ "${ADDON_HAS_COMPOSE[$addon]:-0}" -eq 1 ]; then
    COMPOSE_CHAIN+=("addons/${addon}/compose.yml")
  fi
done
OVERRIDE_FILE="${CONFIG_DIR}/compose.override.yml"
COMPOSE_CHAIN+=("${OVERRIDE_FILE}")

COMPOSE_FILE_VAL="$(IFS=:; printf '%s' "${COMPOSE_CHAIN[*]}")"

mkdir -p "${CONFIG_DIR}/persona/.agents/skills" "${CONFIG_DIR}/entrypoint.d"

format_env_line() {
  local k="$1"
  local v="$2"
  if [[ "$v" == *'$'* ]] && [[ "$v" != *"'"* ]] && [[ "$v" != *$'\n'* ]]; then
    printf "%s='%s'\n" "$k" "$v"
  elif [[ "$v" =~ [[:space:]#\"\'\$] ]]; then
    local escaped="${v//\\/\\\\}"
    escaped="${escaped//\"/\\\"}"
    escaped="${escaped//\$/\$\$}"
    printf '%s="%s"\n' "$k" "$escaped"
  else
    printf '%s=%s\n' "$k" "$v"
  fi
}

ENV_OUT="${CONFIG_DIR}/.env"
TMP_ENV="$(mktemp "${CONFIG_DIR}/.env.XXXXXX")"
{
  printf '# Generated by scripts/orbit-init.sh\n'
  format_env_line "ORBIT_CONFIG_DIR" "$CONFIG_DIR"
  format_env_line "WORKSPACE_DIR" "$WORKSPACE_DIR_VAL"
  format_env_line "ORBIT_ADDONS" "$ADDONS_CSV"
  format_env_line "ORBIT_SKILLS" "$SKILLS_CSV"
  if [ -n "$COMPOSE_PROJECT_NAME_VAL" ]; then
    format_env_line "COMPOSE_PROJECT_NAME" "$COMPOSE_PROJECT_NAME_VAL"
  fi
  format_env_line "COMPOSE_FILE" "$COMPOSE_FILE_VAL"
  format_env_line "BACKEND_PORT" "$BACKEND_PORT_VAL"
  format_env_line "API_PORT" "$API_PORT_VAL"
  format_env_line "FRONTEND_PORT" "$FRONTEND_PORT_VAL"
  format_env_line "ORBIT_AUTO_UPDATE" "$ORBIT_AUTO_UPDATE_VAL"
  if [ -n "$AGY_DEFAULT_MODEL_VAL" ]; then
    format_env_line "AGY_DEFAULT_MODEL" "$AGY_DEFAULT_MODEL_VAL"
  fi
  if [ -n "$ORBIT_TOOL_PERMISSION_VAL" ]; then
    format_env_line "ORBIT_TOOL_PERMISSION" "$ORBIT_TOOL_PERMISSION_VAL"
  fi
  if [ -n "$ORBIT_AUTH_TOKEN_VAL" ]; then
    format_env_line "ORBIT_AUTH_TOKEN" "$ORBIT_AUTH_TOKEN_VAL"
  fi
  if [ "${ADDON_SELECTED[podman]:-0}" -eq 1 ] || [ "$ORBIT_PODMAN_APPARMOR_VAL" != "unconfined" ]; then
    format_env_line "ORBIT_PODMAN_APPARMOR" "$ORBIT_PODMAN_APPARMOR_VAL"
  fi
  if [ "${#EXTRA_ENV_KEYS[@]}" -gt 0 ]; then
    printf '\n# Imported / Preserved Variables\n'
    for key in "${EXTRA_ENV_KEYS[@]}"; do
      format_env_line "$key" "${ENV_MAP[$key]}"
    done
  fi
} > "$TMP_ENV"
chmod 600 "$TMP_ENV"
mv -f "$TMP_ENV" "$ENV_OUT"

OVERRIDE_TEMPLATE=$(cat <<'EOF'
# User-specific Orbit Compose overrides.
# Managed safely by orbit-init.sh: existing compose.override.yml files are never overwritten.
services:
  backend:
    volumes:
      - ${ORBIT_CONFIG_DIR:-~/.config/orbit}/persona:/opt/persona:ro
      - ${ORBIT_CONFIG_DIR:-~/.config/orbit}/entrypoint.d:/opt/orbit/user-entrypoint.d:ro
      # Optional host credential / configuration mounts:
      # - ~/.gitconfig:/home/ubuntu/.gitconfig:ro
      # - ~/.config/antigravity:/home/ubuntu/.config/antigravity
EOF
)

if [ ! -f "$OVERRIDE_FILE" ]; then
  printf '%s\n' "$OVERRIDE_TEMPLATE" > "$OVERRIDE_FILE"
  OVERRIDE_STATUS="created ${OVERRIDE_FILE}"
else
  printf '%s\n' "$OVERRIDE_TEMPLATE" > "${CONFIG_DIR}/compose.override.yml.example"
  OVERRIDE_STATUS="preserved existing ${OVERRIDE_FILE} (wrote compose.override.yml.example)"
fi

if [ "$SYMLINK_ENV" -eq 1 ]; then
  ln -sfn "$ENV_OUT" "${REPO_ROOT}/.env"
fi

printf '%s[orbit-init] Wrote %s%s\n' "$C_EMERALD" "$ENV_OUT" "$C_RESET"
printf '%s[orbit-init] %s%s\n' "$C_SKY" "$OVERRIDE_STATUS" "$C_RESET"
printf '%s[orbit-init] Ensured %s/persona/.agents/skills and %s/entrypoint.d%s\n' "$C_SKY" "$CONFIG_DIR" "$CONFIG_DIR" "$C_RESET"
if [ "$SYMLINK_ENV" -eq 1 ]; then
  printf '%s[orbit-init] Linked %s/.env -> %s%s\n' "$C_EMERALD" "$REPO_ROOT" "$ENV_OUT" "$C_RESET"
fi
