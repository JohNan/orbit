#!/usr/bin/env bash
set -euo pipefail

git config --system rerere.enabled true
git config --system remote.pushDefault origin

if [ ! -x "$HOME/.local/share/gh/extensions/gh-stack/gh-stack" ]; then
  su -s /bin/bash ubuntu -c "gh extension install github/gh-stack || true"
fi

if [ "${ORBIT_AUTO_UPDATE:-true}" = "true" ]; then
  su -s /bin/bash ubuntu -c "gh extension install --force github/gh-stack || true" >/dev/null 2>&1 &
fi
