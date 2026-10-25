#!/usr/bin/env bash
set -euo pipefail
# There is one application product; do not build Mobile/bootstrap/performance APKs.
exec bash "$(dirname "$0")/build_lab.sh" "$@"
