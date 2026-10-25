#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cell_test_dir=$(mktemp -d)
trap 'rm -rf "$cell_test_dir"' EXIT
kotlinc cell-contract/src/main/java/io/jarvis/mobile/cell07/*.kt tests/kotlin/CellLabIntegrationTest.kt tests/kotlin/CellBridgeBoundaryTest.kt -include-runtime -d "$cell_test_dir/tests.jar"
java -cp "$cell_test_dir/tests.jar" CellLabIntegrationTestKt
java -cp "$cell_test_dir/tests.jar" io.jarvis.mobile.cell07.JarvisCellBridgeBoundaryTest
