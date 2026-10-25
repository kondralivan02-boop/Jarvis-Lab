#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
orch = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt").read_text(encoding="utf-8")
client = (ROOT / "app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt").read_text(encoding="utf-8")
accessibility = (ROOT / "app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt").read_text(encoding="utf-8")
engine = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require('val plannedReply = root?.optString("reply", "").orEmpty()' in orch,
        "Planner reply must be separated from verified execution state")
require('val previousFailed =' in orch and 'startsWith("ERROR:")' in orch,
        "Failed Android execution must be detected before final reply")
final_reply = orch[orch.find("finalReply = when {"):orch.find("return Outcome(", orch.find("finalReply = when {"))]
require(
    "previousFailed ->" in final_reply
    and final_reply.find("previousFailed ->") < final_reply.find("CloudNoActionReply.resolve("),
    "Failure state must override planner wording",
)
require('"Не удалось выполнить одно из действий"' in final_reply,
        "Failure path must return an explicit failure reply")
require('reply = ""' in orch and 'pendingConfirmation = action' in orch,
        "Confirmation-required path must not claim success before execution")
require('без подтверждённого завершения' in orch,
        "Maximum-step stop must not claim a successful completion")
require(
    "Never claim an Android action has succeeded until a Previous Android action result confirms it" in client,
    "Planner instructions must forbid premature success claims",
)
require(
    "Action.MediaPlayPause -> mediaPlayPause()" in
        (ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text(encoding="utf-8")
    and "Media play/pause was not confirmed" in
        (ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text(encoding="utf-8")
    and "transportControls.play()" in
        (ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text(encoding="utf-8")
    and "transportControls.pause()" in
        (ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text(encoding="utf-8"),
    "Media play/pause must verify the MediaSession state transition before reporting success",
)
require(
    "getStreamVolume(AudioManager.STREAM_MUSIC)" in engine
    and "Media volume change was not confirmed" in engine
    and "confirmed" in engine,
    "Media volume must be read back before reporting success",
)
require(
    accessibility.count("GestureResultCallback()") >= 2
    and accessibility.count("onCompleted(") >= 2
    and accessibility.count("onCancelled(") >= 2
    and "TAP_COMPLETION_TIMEOUT_MS" in accessibility
    and "MIN_GESTURE_DURATION_MS" in accessibility
    and "MAX_GESTURE_DURATION_MS" in accessibility
    and "GESTURE_COMPLETION_MARGIN_MS" in accessibility
    and "safeDurationMs + GESTURE_COMPLETION_MARGIN_MS" in accessibility,
    "Coordinate taps and swipes must wait for Android gesture completion before reporting success",
)

require(
    "Open request sent for $label" in engine
    and "Open request sent for notification access settings" in engine
    and "Open request sent for calendar" in engine
    and "Calendar event editor request sent for " in engine,
    "External screen intents must report dispatch instead of unverified opened state",
)
require('"Open request sent for "' in orch
        and '"SMS composer request sent for "' in orch
        and '"Calendar event editor request sent for "' in orch,
        "Dispatch-only settings/SMS/calendar results must override model success wording")
require("shouldContinue: () -> Boolean = { true }" in orch
        and "CANCELLED: command lifecycle ended before Android action" in orch,
        "Agent loop must support lifecycle cancellation before Android execution")
require("var hadActionFailure = false" in orch
        and "hadActionFailure = true" in orch
        and "hadActionFailure || previousFailed" in orch,
        "Final replies must preserve any earlier Android action failure across planner rounds")
if errors:
    print("AGENT TRUTHFULNESS CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("AGENT TRUTHFULNESS CONTRACT: PASS")
