#!/usr/bin/env python3
"""Cross-PR static contract. Does not replace Android build or device tests."""
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "app/src/main/java/io/jarvis/mobile"
ui = (root / "MainActivity.kt").read_text(encoding="utf-8")
voice = (root / "voice/VoiceForegroundService.kt").read_text(encoding="utf-8")
agent = root / "agent"
runtime = (agent / "runtime/AgentRuntime.kt").read_text(encoding="utf-8")
proof = (agent / "runtime/CompletionVerifier.kt").read_text(encoding="utf-8")
tickets = (agent / "ConfirmationTicketGate.kt").read_text(encoding="utf-8")
cancel = (agent / "AgentCommandCancellation.kt").read_text(encoding="utf-8")
camera = (agent / "ActionSafetyPolicy.kt").read_text(encoding="utf-8")
classifier = (agent / "intent/CommandIntent.kt").read_text(encoding="utf-8")
diagnostics = (root / "diagnostics/RuntimeDiagnostics.kt").read_text(encoding="utf-8")

def require(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)

require("(?U)" not in classifier, "Android-incompatible inline regex flag returned")
require("fun recordAgentFailure(" in diagnostics, "No sanitized agent crash trace")
for name, source, stage in (
    ("UI", ui, "TEXT"),
    ("Voice", voice, "VOICE"),
):
    require("RuntimeDiagnostics.AgentFailureStage." + stage in source,
            name + ": missing agent failure diagnostics")
    require(source.count("AgentRuntime.confirm(") == 1,
            name + ": unexpected confirmation execution path")
    require(source.count("ConfirmationTicketGate.consume(confirmationTicket, pending)") == 1,
            name + ": missing or duplicate approval gate")
    approval_start = source.index("ConfirmationTicketGate.consume(confirmationTicket, pending)")
    approval_end = source.index("AgentRuntime.confirm(", approval_start)
    require(approval_start < approval_end,
            name + ": Android action may execute before consuming approval")
    require("val cancellationEpoch = confirmationTicket.cancellationEpoch" in
            source[approval_start:approval_end],
            name + ": approved work must retain the original ticket epoch")
    require("confirmationTicket = confirmationTicket" in source[approval_end:],
            name + ": confirmation execution must carry the consumed camera-scoped ticket")
    require("ConfirmationTicketGate.issue(it, cancellationEpoch, outcome.confirmationText, outcome.operationBinding)" in source,
            name + ": approval ticket must bind command epoch and actual user prompt")
    require("ConfirmationTicketGate.invalidateAll()" in source,
            name + ": new commands do not supersede old approvals")
    require("CompletionVerifier.local(" in source,
            name + ": confirmed action reply does not use typed proof")
require("ConfirmationTicketGate.invalidateAll()" in cancel,
        "Cancellation does not revoke cross-channel approvals")
require("if (!AgentCommandCancellation.isActive(expectedEpoch)) return null" in tickets,
        "Late model replies may mint new approval tickets")
require("CompletionVerifier.local(match.action, result, match.successReply)" in runtime,
        "Local fast path bypasses evidence gate")
require("VoiceTaskTrace.Evidence.STATE_CONFIRMED -> confirmedReply" in proof,
        "Unverified action may be announced as done")
require("captureDescriptor(action.text, targetDescriptor)" in camera
        and "captureDescriptor(action.viewId, targetDescriptor)" in camera,
        "Capture safety does not include requested action identifier")
require('it == "фото" || it == "photo"' in camera,
        "Short camera shutter labels no longer require consent")
require('else -> "Готово"' not in voice
        and '"Ответ пустой. Выполнение команды не подтверждено."' in voice,
        "Blank model reply is incorrectly voiced as a completed action")
# Codex build entry point must run existing JVM safety suites before compiling
# the Lab APK. GitHub Actions do not participate in verification.
build_script = (Path(__file__).resolve().parents[1] / "scripts/build_lab.sh").read_text(encoding="utf-8")
gradle_start = build_script.index('./gradlew --no-daemon --stacktrace ":app:$task"')
for command in (
    "python3 scripts/test_voice_cancellation.py",
    "bash scripts/test_intent_layer_jvm.sh",
    "bash scripts/test_task_evidence_ledger.sh",
    "bash scripts/test_confirmation_ticket_gate.sh",
    "bash scripts/test_voice_wake_phrase.sh",
):
    require(build_script.count(command) == 1 and build_script.index(command) < gradle_start,
            f"Codex Lab build must execute {command} before Gradle")
require('if command -v kotlinc' in build_script and
        'SKIP: host Kotlin/JVM regression suites' in build_script,
        "Host Kotlin suite omission must be visible, never silently reported PASS")

# VoiceStopPhrases now reuses the strict wake parser. A standalone JVM
# cancellation compile must include both production sources, not just the stop
# matcher. This catches a regression before Gradle is attempted.
voice_cancellation_script = (
    Path(__file__).resolve().parents[1] / "scripts/test_voice_cancellation.py"
).read_text(encoding="utf-8")
source_list_start = voice_cancellation_script.find("sources = [")
source_list_end = voice_cancellation_script.find("]\nwith tempfile.TemporaryDirectory", source_list_start)
require(source_list_start >= 0 and source_list_end > source_list_start,
        "Voice cancellation JVM compiler source list must exist")
voice_compiler_sources = voice_cancellation_script[source_list_start:source_list_end]
require(
    voice_compiler_sources.count('voice/VoiceWakePhrase.kt') == 1
    and voice_compiler_sources.count('voice/VoiceStopPhrases.kt') == 1,
    "Voice cancellation JVM compiler must include wake and stop parser sources",
)

# The model can return a no-action plan with an empty reply. Lab must never
# synthesize an unverified "Готово" for that case. Stable Mobile behavior
# is not changed by this isolated Lab correction.
orchestrator = (agent / "AgentOrchestrator.kt").read_text(encoding="utf-8")
empty_policy = (agent / "CloudNoActionReply.kt").read_text(encoding="utf-8")
require("CloudNoActionReply.resolve(" in orchestrator,
        "Missing no-action empty-reply truthfulness gate")
require('APPLICATION_ID.endsWith(".lab")' in orchestrator,
        "No-action fallback must be gated to JarvisLab")
require('Ответ модели пустой. Выполнение команды не подтверждено.' in empty_policy,
        "Missing explicit unverified Lab reply")
require(build_script.count("bash scripts/test_cloud_no_action_reply.sh") == 1 and
        build_script.index("bash scripts/test_cloud_no_action_reply.sh") < gradle_start,
        "Lab build must test empty cloud reply before Android assemble")

print("LAB CROSS-PR INTEGRATION CONTRACT: PASS (static source checks only)")
