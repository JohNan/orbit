#!/usr/bin/env bash
set -euo pipefail

SRC_DIR="${ORBIT_SRC_DIR:-/opt/orbit/src}"
OUT_DIR="${ORBIT_OUT_DIR:-/opt/orbit}"
ADDONS_INPUT="${ORBIT_ADDONS:-}"
SKILLS_INPUT="${ORBIT_SKILLS:-}"

usage() {
  cat <<'EOF'
Usage: install-addons.sh [OPTIONS]

Install selected Orbit addons and standalone skills into the container image.

Options:
  --src-dir <dir>    Source directory containing addons/ and skills/ (default: $ORBIT_SRC_DIR or /opt/orbit/src)
  --out-dir <dir>    Output directory (default: $ORBIT_OUT_DIR or /opt/orbit)
  --addons <list>    Comma/space-separated addon names (default: $ORBIT_ADDONS)
  --skills <list>    Comma/space-separated skill names (default: $ORBIT_SKILLS)
  -h, --help         Show this help message
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --src-dir)
      [ "$#" -ge 2 ] || { echo "Error: --src-dir requires an argument" >&2; exit 1; }
      SRC_DIR="$2"
      shift 2
      ;;
    --out-dir)
      [ "$#" -ge 2 ] || { echo "Error: --out-dir requires an argument" >&2; exit 1; }
      OUT_DIR="$2"
      shift 2
      ;;
    --addons)
      [ "$#" -ge 2 ] || { echo "Error: --addons requires an argument" >&2; exit 1; }
      ADDONS_INPUT="$2"
      shift 2
      ;;
    --skills)
      [ "$#" -ge 2 ] || { echo "Error: --skills requires an argument" >&2; exit 1; }
      SKILLS_INPUT="$2"
      shift 2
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

validate_name() {
  local kind="$1"
  local name="$2"
  if [ -z "$name" ] || [[ "$name" == *".."* ]] || [[ "$name" == *"/"* ]] || [[ ! "$name" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "Error: invalid ${kind} name '${name}'" >&2
    exit 1
  fi
}

read_addon_depends() {
  local conf_file="$1"
  local line val=""
  if [ -f "$conf_file" ]; then
    line="$(grep -E '^[[:space:]]*DEPENDS=' "$conf_file" | tail -n 1 || true)"
    if [ -n "$line" ]; then
      val="${line#*=}"
      val="${val#"${val%%[![:space:]]*}"}"
      val="${val%"${val##*[![:space:]]}"}"
      val="${val#\"}"
      val="${val%\"}"
      val="${val#\'}"
      val="${val%\'}"
    fi
  fi
  printf '%s' "$val"
}

declare -A ADDON_STATE=()
RESOLVED_ADDONS=()

resolve_addon() {
  local name="$1"
  validate_name "addon" "$name"

  local state="${ADDON_STATE[$name]:-}"
  if [ "$state" = "visited" ]; then
    return 0
  fi
  if [ "$state" = "visiting" ]; then
    echo "Error: cyclic dependency detected involving addon '${name}'" >&2
    exit 1
  fi

  local addon_dir="${SRC_DIR}/addons/${name}"
  local conf_file="${addon_dir}/addon.conf"
  if [ ! -d "$addon_dir" ] || [ ! -f "$conf_file" ]; then
    echo "Error: unknown addon '${name}'" >&2
    exit 1
  fi

  ADDON_STATE["$name"]="visiting"

  local deps_raw dep
  deps_raw="$(read_addon_depends "$conf_file")"
  deps_raw="${deps_raw//,/ }"
  for dep in $deps_raw; do
    [ -n "$dep" ] || continue
    resolve_addon "$dep"
  done

  ADDON_STATE["$name"]="visited"
  RESOLVED_ADDONS+=("$name")
}

ENTRYPOINT_OUT_DIR="${OUT_DIR}/entrypoint.d"
PERMISSIONS_OUT_DIR="${OUT_DIR}/permissions.d"
SKILLS_OUT_DIR="${OUT_DIR}/addons/.agents/skills"

mkdir -p "$ENTRYPOINT_OUT_DIR" "$PERMISSIONS_OUT_DIR"

# Resolve addons topologically
addons_normalized="${ADDONS_INPUT//,/ }"
for addon in $addons_normalized; do
  [ -n "$addon" ] || continue
  resolve_addon "$addon"
done

# Validate skills upfront before running potentially slow installs
declare -A SEEN_SKILLS=()
RESOLVED_SKILLS=()
skills_normalized="${SKILLS_INPUT//,/ }"
for skill in $skills_normalized; do
  [ -n "$skill" ] || continue
  validate_name "skill" "$skill"
  if [ -n "${SEEN_SKILLS[$skill]:-}" ]; then
    continue
  fi
  if [ ! -d "${SRC_DIR}/skills/${skill}" ]; then
    echo "Error: unknown skill '${skill}'" >&2
    exit 1
  fi
  SEEN_SKILLS["$skill"]=1
  RESOLVED_SKILLS+=("$skill")
done

# Install resolved addons in topological order
for name in "${RESOLVED_ADDONS[@]}"; do
  addon_dir="${SRC_DIR}/addons/${name}"
  echo "[orbit] Installing addon: ${name}"

  if [ -f "${addon_dir}/install.sh" ]; then
    bash "${addon_dir}/install.sh"
  fi

  if [ -f "${addon_dir}/entrypoint.sh" ]; then
    cp "${addon_dir}/entrypoint.sh" "${ENTRYPOINT_OUT_DIR}/50-${name}.sh"
    chmod 755 "${ENTRYPOINT_OUT_DIR}/50-${name}.sh"
  fi

  if [ -f "${addon_dir}/permissions.json" ]; then
    cp "${addon_dir}/permissions.json" "${PERMISSIONS_OUT_DIR}/${name}.json"
    chmod 644 "${PERMISSIONS_OUT_DIR}/${name}.json"
  fi

  if [ -d "${addon_dir}/skills" ]; then
    shopt -s nullglob
    for skill_entry in "${addon_dir}/skills"/*; do
      [ -e "$skill_entry" ] || continue
      mkdir -p "$SKILLS_OUT_DIR"
      skill_base="$(basename "$skill_entry")"
      rm -rf "${SKILLS_OUT_DIR}/${skill_base}"
      cp -a "$skill_entry" "${SKILLS_OUT_DIR}/${skill_base}"
    done
    shopt -u nullglob
  fi
done

# Install standalone skills
for skill in "${RESOLVED_SKILLS[@]}"; do
  echo "[orbit] Installing skill: ${skill}"
  mkdir -p "$SKILLS_OUT_DIR"
  rm -rf "${SKILLS_OUT_DIR}/${skill}"
  cp -a "${SRC_DIR}/skills/${skill}" "${SKILLS_OUT_DIR}/${skill}"
done

# Clean apt lists when running as root
if [ "$(id -u)" -eq 0 ] && [ -d /var/lib/apt/lists ]; then
  rm -rf /var/lib/apt/lists/*
fi

# Ensure addons skill/config directory is owned by ubuntu when running as root
if [ "$(id -u)" -eq 0 ] && [ -d "${OUT_DIR}/addons" ] && id ubuntu >/dev/null 2>&1; then
  chown -R ubuntu:ubuntu "${OUT_DIR}/addons"
fi

echo "[orbit] Addons installed: ${RESOLVED_ADDONS[*]:-none}; Skills installed: ${RESOLVED_SKILLS[*]:-none}"
