#!/usr/bin/env bash
set -euo pipefail

mkdir -p "$HOME/.android"
if [ "$(id -u)" -eq 0 ] && id ubuntu >/dev/null 2>&1; then
  chown -R ubuntu:ubuntu "$HOME/.android"
fi
