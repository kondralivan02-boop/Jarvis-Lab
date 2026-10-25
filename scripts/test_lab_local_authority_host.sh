#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
kotlinc tests/fixtures/local-owner/*.kt \
 app/src/main/java/io/jarvis/mobile/security/OwnerGate.kt \
 tests/kotlin/LabLocalAuthorityHostTest.kt -nowarn -include-runtime -d "$tmp/test.jar"
java -jar "$tmp/test.jar"
python3 scripts/validate_lab_local_authority.py
