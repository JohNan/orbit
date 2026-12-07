#!/usr/bin/env bash
set -euo pipefail

su -s /bin/bash ubuntu -c "HOME=/home/ubuntu gh extension install github/gh-stack"
