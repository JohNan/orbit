#!/usr/bin/env bash
set -euo pipefail

mkdir -p "$HOME/.gradle"
MARKER="# Managed by Orbit gradle addon"
if [ ! -f "$HOME/.gradle/gradle.properties" ] || grep -qF "$MARKER" "$HOME/.gradle/gradle.properties"; then
  cat > "$HOME/.gradle/gradle.properties" <<'EOF'
# Managed by Orbit gradle addon
org.gradle.daemon=false
org.gradle.daemon.idletimeout=60000
org.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m -XX:+UseG1GC -Dfile.encoding=UTF-8
org.gradle.workers.max=2
kotlin.daemon.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=384m
EOF
fi
if [ "$(id -u)" -eq 0 ] && id ubuntu >/dev/null 2>&1; then
  chown -R ubuntu:ubuntu "$HOME/.gradle"
fi
