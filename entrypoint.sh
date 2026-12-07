#!/usr/bin/env bash
set -euo pipefail

# Set up home directory path
export HOME="/home/ubuntu"
mkdir -p "$HOME/.gemini/antigravity-cli"
mkdir -p "$HOME/.ssh"
chmod 700 "$HOME/.ssh"

# Ensure correct permissions on specific directories without slow full $HOME traversal
# or corrupting Podman subuid/subgid ownership inside $HOME/.local/share/containers_*
if [ "$(id -u)" -eq 0 ] && id ubuntu >/dev/null 2>&1; then
  chown ubuntu:ubuntu "$HOME"
  for dir in "$HOME/.config" "$HOME/.cache" "$HOME/.gemini" "$HOME/.gradle" "$HOME/.ssh" "$HOME/.android"; do
    if [ -d "$dir" ]; then
      chown -R ubuntu:ubuntu "$dir"
    fi
  done
  if [ -d "$HOME/.local" ]; then
    chown ubuntu:ubuntu "$HOME/.local"
    find "$HOME/.local" -mindepth 1 -maxdepth 1 ! -name 'share' -exec chown -R ubuntu:ubuntu {} +
    if [ -d "$HOME/.local/share" ]; then
      chown ubuntu:ubuntu "$HOME/.local/share"
      find "$HOME/.local/share" -mindepth 1 -maxdepth 1 ! -name 'containers' ! -name 'containers_*' -exec chown -R ubuntu:ubuntu {} +
      find "$HOME/.local/share" -mindepth 1 -maxdepth 1 \( -name 'containers' -o -name 'containers_*' \) -exec chown ubuntu:ubuntu {} +
    fi
  fi
  if [ -d "/opt/orbit/addons" ]; then
    chown -R ubuntu:ubuntu /opt/orbit/addons
  fi
fi

# Configure git system-wide to trust all directories under /workspace
if ! git config --system --get-all safe.directory 2>/dev/null | grep -q '\*'; then
  git config --system --add safe.directory '*'
fi

# Execute sorted addon and user entrypoint hooks
for hook_dir in /opt/orbit/entrypoint.d /opt/orbit/user-entrypoint.d; do
  if [ -d "$hook_dir" ]; then
    while IFS= read -r -d '' script; do
      if [ -x "$script" ]; then
        "$script"
      fi
    done < <(find "$hook_dir" -maxdepth 1 -type f -name '*.sh' -print0 | sort -z)
  fi
done

# Merge Orbit plumbing and optional defaults into settings.json
/opt/orbit/scripts/bootstrap-settings.sh

# Optionally update agy CLI in the background on container startup
if [ "${ORBIT_AUTO_UPDATE:-true}" = "true" ]; then
  su -s /bin/bash ubuntu -c "/home/ubuntu/.local/bin/agy update || true" >/dev/null 2>&1 &
fi

# Execute orbit-server as the ubuntu user
exec su -s /bin/bash -c "exec /usr/local/bin/orbit-server" ubuntu
