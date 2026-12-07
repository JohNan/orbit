#!/usr/bin/env bash
set -euo pipefail

ORBIT_SETTINGS_PATH="${ORBIT_SETTINGS_PATH:-/home/ubuntu/.gemini/antigravity-cli/settings.json}"
ORBIT_PERMISSIONS_DIR="${ORBIT_PERMISSIONS_DIR:-/opt/orbit/permissions.d}"
ORBIT_WORKSPACE_DIR="${ORBIT_WORKSPACE_DIR:-/workspace}"
ORBIT_PERSONA_FILE="${ORBIT_PERSONA_FILE:-/opt/persona/AGENTS.md}"
ORBIT_ADD_DIRS="${ORBIT_ADD_DIRS-/opt/orbit/addons:/opt/persona}"

trim() {
  local s="$1"
  s="${s#"${s%%[![:space:]]*}"}"
  s="${s%"${s##*[![:space:]]}"}"
  printf '%s' "$s"
}

normalize_dir() {
  local d="$1"
  if [ "$d" = "/" ]; then
    printf '/'
  else
    printf '%s' "${d%/}"
  fi
}

# Read existing settings.json, falling back to {} if missing or invalid JSON
existing_json="{}"
if [ -f "$ORBIT_SETTINGS_PATH" ]; then
  if parsed="$(jq -ce 'if type == "object" then . else {} end' "$ORBIT_SETTINGS_PATH" 2>/dev/null)"; then
    existing_json="$parsed"
  fi
fi

# Collect permissions from core + $ORBIT_PERMISSIONS_DIR/*.json
extra_perms='["command(git)","command(curl)","command(jq)"]'
if [ -d "$ORBIT_PERMISSIONS_DIR" ]; then
  shopt -s nullglob
  for pfile in "$ORBIT_PERMISSIONS_DIR"/*.json; do
    [ -f "$pfile" ] || continue
    if arr="$(jq -ce 'if type == "array" then map(select(type == "string")) else empty end' "$pfile" 2>/dev/null)"; then
      extra_perms="$(jq -cn --argjson a "$extra_perms" --argjson b "$arr" '$a + $b')"
    fi
  done
  shopt -u nullglob
fi

# Collect trustedWorkspaces directories
trusted_dirs_lines=()
ws_norm="$(normalize_dir "$ORBIT_WORKSPACE_DIR")"
if [ -d "$ws_norm" ]; then
  trusted_dirs_lines+=("$ws_norm")
  while IFS= read -r -d '' subdir; do
    trusted_dirs_lines+=("$(normalize_dir "$subdir")")
  done < <(find "$ws_norm" -mindepth 1 -maxdepth 1 -type d ! -name '.*' -print0 2>/dev/null | sort -z)
fi

if [ -n "$ORBIT_ADD_DIRS" ]; then
  IFS=':' read -ra add_dir_list <<< "$ORBIT_ADD_DIRS"
  for adir in "${add_dir_list[@]}"; do
    adir="$(trim "$adir")"
    [ -n "$adir" ] || continue
    adir="$(normalize_dir "$adir")"
    if [ -d "$adir" ]; then
      trusted_dirs_lines+=("$adir")
    fi
  done
fi

if [ "${#trusted_dirs_lines[@]}" -gt 0 ]; then
  trusted_dirs_json="$(printf '%s\n' "${trusted_dirs_lines[@]}" | jq -Rsc 'split("\n") | map(select(length > 0))')"
else
  trusted_dirs_json="[]"
fi

model_val="$(trim "${AGY_DEFAULT_MODEL:-}")"
tool_perm_val="$(trim "${ORBIT_TOOL_PERMISSION:-}")"

persona_args=()
if [ -f "$ORBIT_PERSONA_FILE" ]; then
  persona_args=(--rawfile persona_raw "$ORBIT_PERSONA_FILE")
else
  persona_args=(--arg persona_raw "")
fi

settings_dir="$(dirname "$ORBIT_SETTINGS_PATH")"
mkdir -p "$settings_dir"
tmp_file="$(mktemp "${settings_dir}/.settings.json.XXXXXX")"
trap 'rm -f "$tmp_file"' EXIT

jq -n \
  --argjson base "$existing_json" \
  --argjson extra_perms "$extra_perms" \
  --argjson trusted_extra "$trusted_dirs_json" \
  --arg model_val "$model_val" \
  --arg tool_perm_val "$tool_perm_val" \
  "${persona_args[@]}" \
  '
  def dedup: reduce .[] as $x ([]; if index($x) then . else . + [$x] end);
  ($base | if type == "object" then . else {} end)
  | .statusLine = {type: "command", command: "/usr/local/bin/orbit-hud statusline", enabled: true}
  | .title = {type: "command", command: "/usr/local/bin/orbit-hud title", enabled: true}
  | .permissions = ((.permissions // {}) | if type == "object" then . else {} end)
  | .permissions.allow = (((.permissions.allow // []) | if type == "array" then . else [] end) + $extra_perms | dedup)
  | .trustedWorkspaces = (((.trustedWorkspaces // []) | if type == "array" then . else [] end) + $trusted_extra | dedup)
  | if ($model_val | length) > 0 then .model = $model_val else . end
  | if ($tool_perm_val | length) > 0 then .toolPermission = $tool_perm_val else . end
  | ($persona_raw | gsub("^[ \\t\\r\\n]+|[ \\t\\r\\n]+$"; "")) as $persona_trimmed
  | if ($persona_trimmed | length) > 0 then
      .systemPrompt = $persona_trimmed
      | .system_prompt = $persona_trimmed
    else . end
  ' > "$tmp_file"

chmod 600 "$tmp_file"
if [ "$(id -u)" -eq 0 ] && id ubuntu >/dev/null 2>&1; then
  chown ubuntu:ubuntu "$tmp_file"
fi
mv -f "$tmp_file" "$ORBIT_SETTINGS_PATH"
trap - EXIT
