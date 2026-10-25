#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "kotlinc is required" >&2; exit 2; }
command -v java >/dev/null || { echo "java is required" >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/agent/OperationPreflight.kt" \
  "$repo_root/tests/kotlin/OperationPreflightTest.kt" \
  -include-runtime -d "$tmp/operation-preflight.jar"
java -jar "$tmp/operation-preflight.jar"
