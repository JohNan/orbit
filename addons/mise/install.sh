#!/usr/bin/env bash
set -euo pipefail

mkdir -p -m 755 /etc/apt/keyrings
curl -fSs https://mise.jdx.dev/gpg-key.pub | gpg --dearmor --yes -o /etc/apt/keyrings/mise-archive-keyring.gpg
chmod go+r /etc/apt/keyrings/mise-archive-keyring.gpg
echo "deb [signed-by=/etc/apt/keyrings/mise-archive-keyring.gpg arch=$(dpkg --print-architecture)] https://mise.jdx.dev/deb stable main" > /etc/apt/sources.list.d/mise.list

apt-get update
apt-get install -y --no-install-recommends mise

if ! grep -qF 'eval "$(mise activate bash)"' /etc/bash.bashrc; then
  echo 'eval "$(mise activate bash)"' >> /etc/bash.bashrc
fi
