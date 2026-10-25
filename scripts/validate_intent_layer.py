#!/usr/bin/env python3
"""Source-only intent guard validation; not a replacement for JVM/Gradle/device tests."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
intent = (root / "app/src/main/java/io/jarvis/mobile/agent/intent/CommandIntent.kt").read_text(encoding="utf-8")
guard = (root / "app/src/main/java/io/jarvis/mobile/agent/intent/IntentActionGuard.kt").read_text(encoding="utf-8")
orch = (root / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt").read_text(encoding="utf-8")
assert "(?U)" not in intent, "Android does not support the Unicode-character-class inline flag"
assert r"\b" not in intent, "Implicit word boundaries break Cyrillic classification on desktop JVM"
assert r"\p{L}" in intent, "Expected explicit Unicode category word boundaries"
for item in ("TAKE_PHOTO", "TAKE_SCREENSHOT", "OPEN_APP", "GENERIC_AGENT_TASK", "ambiguousCapture"):
    assert item in intent, "Missing typed intent: " + item
for item in ("Action.SystemScreenshot", "isCameraCapture", "prohibitsCameraCapture", "prohibitsScreenCapture"):
    assert item in guard, "Missing local guard: " + item
assert "IntentClassifier.classify(userText)" in orch
assert "if (commandIntent.ambiguousCapture)" in orch
assert "IntentActionGuard.mismatch(" in orch
assert orch.index("IntentActionGuard.mismatch(") < orch.index("val confirmation = engine.confirmationText(")
assert orch.index("IntentActionGuard.mismatch(") < orch.index("executeConfirmed(action, allowAndroidActions = allowAndroidActions, expectedEpoch=presentationEpoch)")
print("INTENT LAYER CONTRACT: PASS (source only)")
