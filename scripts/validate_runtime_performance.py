#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

main = read("app/src/main/java/io/jarvis/mobile/MainActivity.kt")
voice = read("app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt")
gate = read("app/src/main/java/io/jarvis/mobile/agent/AgentExecutionGate.kt")
action = read("app/src/main/java/io/jarvis/mobile/agent/Action.kt")
engine = read("app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt")
orch = read("app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt")
client = read("app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt")
accessibility = read("app/src/main/res/xml/accessibility_service_config.xml")

require("object AgentExecutionGate" in gate, "Shared AgentExecutionGate must exist")
require("serviceRunning" in voice, "VoiceForegroundService must expose whether persistent voice mode is active")
require("MAX_VISIBLE_MESSAGES" in main and "removeViewAt(0)" in main, "Conversation rendering must remain bounded")
require("AtomicBoolean" in gate and "compareAndSet(false, true)" in gate,
        "AgentExecutionGate must use an atomic single-flight guard")

for name, source in [("MainActivity", main), ("VoiceForegroundService", voice)]:
    require("AgentExecutionGate.tryAcquire()" in source,
            f"{name} must acquire the shared execution gate")
    require("AgentExecutionGate.release()" in source,
            f"{name} must release the shared execution gate")

require(
    'android:accessibilityEventTypes="typeWindowStateChanged"' in accessibility,
    "Accessibility event subscription must stay minimal",
)
for noisy in (
    "typeWindowContentChanged",
    "typeViewClicked",
    "typeViewFocused",
    "typeViewTextChanged",
):
    require(noisy not in accessibility, f"Unused noisy accessibility event returned: {noisy}")

require("data class MediaPlayApp" in action, "MediaPlayApp action is missing")
require('"media_play_app" -> Action.MediaPlayApp' in orch,
        "Planner parser must support media_play_app")
require('add("media_play_app", "app" to "string")' in client,
        "Strict schema must support media_play_app")
require("MediaSessionManager" in engine and "getActiveSessions" in engine,
        "Targeted media playback must use MediaSessionManager")
require("transportControls.play()" in engine,
        "Targeted media playback must request PLAY explicitly")
require("PlaybackState.STATE_PLAYING" in engine,
        "Targeted media playback must verify PLAYING state")
require("Playback was not confirmed" in engine,
        "Targeted media playback must fail when PLAYING cannot be verified")
require("appNameMatches" in engine,
        "Targeted media playback must normalize app labels")

if errors:
    print("RUNTIME PERFORMANCE CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("RUNTIME PERFORMANCE CONTRACT: PASS")
