#!/usr/bin/env bash
set -euo pipefail

for dev in /dev/fuse /dev/net/tun; do
  if [ -e "$dev" ]; then
    chmod 666 "$dev" 2>/dev/null || true
  fi
done

if [ "$(id -u)" -eq 0 ]; then
  mount --make-rshared / 2>/dev/null || true
fi
