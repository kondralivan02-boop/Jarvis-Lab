#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
kotlinc app/src/main/java/io/jarvis/mobile/agent/CloudNoActionReply.kt tests/kotlin/CloudNoActionReplyTest.kt -include-runtime -d "$tmp/cloud-no-action-reply.jar"
java -jar "$tmp/cloud-no-action-reply.jar"
