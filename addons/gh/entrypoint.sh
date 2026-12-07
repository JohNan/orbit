#!/usr/bin/env bash
set -euo pipefail

git config --system credential.helper '!gh auth git-credential'
