#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
variant="${1:-debug}"
case "$variant" in debug) task=assembleDebug; apk=app/build/outputs/apk/debug/app-debug.apk;;
 release) task=assembleRelease; apk=app/build/outputs/apk/release/app-release-unsigned.apk;;
 *) echo 'Usage: bash scripts/build_lab.sh [debug|release]' >&2; exit 2;; esac
export JARVIS_BUILD_REF="$(git rev-parse HEAD)"
python3 scripts/validate_build_doctor.py
python3 scripts/validate_lab_variant.py
python3 scripts/validate_lab_local_authority.py
python3 scripts/validate_voice_local_only.py
python3 scripts/validate_shared_agent_runtime.py
python3 scripts/validate_confirmation_lifecycle.py
python3 scripts/validate_lab_integration.py
python3 scripts/validate_intent_layer.py
python3 scripts/validate_runtime_diagnostics.py
python3 scripts/validate_security_contract.py
python3 scripts/validate_camera_flow.py
python3 scripts/validate_operation_authority.py
python3 scripts/validate_action_contract.py
python3 scripts/validate_voice_lifecycle.py
python3 scripts/validate_user_wake_name.py
python3 scripts/validate_hearing_integration.py
python3 scripts/validate_voice_startup.py
python3 scripts/test_voice_cancellation.py
if command -v kotlinc >/dev/null 2>&1 && command -v java >/dev/null 2>&1; then
    bash scripts/test_intent_layer_jvm.sh
    bash scripts/test_task_evidence_ledger.sh
    bash scripts/test_confirmation_ticket_gate.sh
    bash scripts/test_voice_wake_phrase.sh
    bash scripts/test_voice_local_only.sh
    bash scripts/test_hearing_warmup.sh
    bash scripts/test_cloud_no_action_reply.sh
    bash scripts/test_android_operation_authority_host.sh
else
    echo 'SKIP: host Kotlin/JVM regression suites; Android build is not host-test PASS'
fi
./gradlew --no-daemon --stacktrace ":app:$task"
test -f "$apk"
sha256sum "$apk"
echo 'Build only. Do not install until signature/package/version update compatibility is verified.'
