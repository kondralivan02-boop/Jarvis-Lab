#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v kotlinc >/dev/null || { echo "kotlinc is required" >&2; exit 2; }
command -v java >/dev/null || { echo "java is required" >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
kotlinc \
  "$repo_root/app/src/main/java/io/jarvis/mobile/diagnostics/VoiceDiagnosticSession.kt" \
  "$repo_root/tests/kotlin/VoiceDiagnosticSessionTest.kt" \
  -include-runtime -d "$tmp/voice-diagnostic-session.jar"
java -jar "$tmp/voice-diagnostic-session.jar"
