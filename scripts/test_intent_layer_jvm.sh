#!/usr/bin/env bash
set -euo pipefail

ROOT="${JARVIS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
KOTLINC="${KOTLINC:-kotlinc}"
command -v "$KOTLINC" >/dev/null || { echo "SKIP: kotlinc is not installed" >&2; exit 2; }
command -v java >/dev/null || { echo "SKIP: Java is not installed" >&2; exit 2; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
cat > "$TMP/ActionStubs.kt" <<'KOTLIN'
package io.jarvis.mobile.agent

// These are the only Action types referenced by the pure JVM intent-guard tests.
// Do not compile the Android ActionEngine into a host JVM test.
sealed interface Action {
    data class OpenApp(val appName: String) : Action
    data object SystemScreenshot : Action
    data class ClickText(val text: String) : Action
    data object Home : Action
}
KOTLIN

"$KOTLINC" \
  "$ROOT/app/src/main/java/io/jarvis/mobile/agent/intent/CommandIntent.kt" \
  "$ROOT/app/src/main/java/io/jarvis/mobile/agent/intent/IntentActionGuard.kt" \
  "$ROOT/scripts/tests/IntentLayerJvmTest.kt" \
  "$TMP/ActionStubs.kt" \
  -include-runtime -d "$TMP/intent-tests.jar"
java -jar "$TMP/intent-tests.jar"
