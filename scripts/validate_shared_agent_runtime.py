#!/usr/bin/env python3
"""Static wiring checks only; these do not replace JVM/Gradle/device tests."""
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "app/src/main/java/io/jarvis/mobile"
ui = (root / "MainActivity.kt").read_text()
voice = (root / "voice/VoiceForegroundService.kt").read_text()
runtime = (root / "agent/runtime/AgentRuntime.kt").read_text()

for name, source in (("UI", ui), ("Voice", voice)):
    for method in ("matchLocal", "executeLocal", "plan", "confirm"):
        assert "AgentRuntime." + method + "(" in source, f"{name}: missing {method}"
    for old in ("LocalCommandRouter.match(", "OpenAiCommandMetrics.record(", "conversationStore.append("):
        assert old not in source, f"{name}: duplicated {old}"
for method in ("orchestrator.run(", "orchestrator.executeConfirmed(", "store.asPairs(16)", "OpenAiCommandMetrics.record("):
    assert method in runtime, f"Runtime missing {method}"
local_runtime = runtime[runtime.index("fun executeLocal("):runtime.index("fun plan(")]
assert local_runtime.index("if (!shouldContinue())") < local_runtime.index("orchestrator.executeConfirmed("), (
    "Local Android action must not dispatch when its command is already cancelled")
assert 'java.util.concurrent.CancellationException("Local command cancelled before dispatch")' in local_runtime, (
    "Cancelled local execution must use a typed cancellation failure")
local_evidence = (root / "diagnostics/LocalActionEvidence.kt").read_text()
assert "is java.util.concurrent.CancellationException -> VoiceTaskTrace.Evidence.CANCELLED" in local_evidence, (
    "Cancellation must be CANCELLED evidence, not FAILED")
verifier = (root / "agent/runtime/CompletionVerifier.kt").read_text()
assert "CompletionVerifier.local(match.action, result, match.successReply)" in runtime, ("Local replies must be based on typed verification")
assert "LocalActionEvidence.classify(action, execution)" in verifier, ("Local verdict must reuse evidence ledger semantics")
assert "VoiceTaskTrace.Evidence.STATE_CONFIRMED -> confirmedReply" in verifier, ("Only a confirmed result can use success text")
assert "result.isSuccess) match.successReply" not in runtime, ("Dispatch-only success must not be spoken as completion")
assert "CompletionVerifier.local(" in ui and "CompletionVerifier.local(" in voice, (
    "Both text and voice confirmations must apply the same evidence gate")
assert 'voice.speak("Подтверждено")' not in ui and 'speakIfActive("Подтверждено"' not in voice, (
    "Confirmation dispatch alone must not be voiced as confirmed success")
print("SHARED AGENT RUNTIME WIRING: PASS (static source checks)")
