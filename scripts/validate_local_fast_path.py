#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

router = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/LocalCommandRouter.kt").read_text(encoding="utf-8")
main = (ROOT / "app/src/main/java/io/jarvis/mobile/MainActivity.kt").read_text(encoding="utf-8")
voice = (ROOT / "app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt").read_text(encoding="utf-8")
runtime = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt").read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require("object LocalCommandRouter" in router, "LocalCommandRouter must exist")
require("Action.SetFlashlight(true)" in router, "Local fast path must support flashlight on")
require("Action.SetFlashlight(false)" in router, "Local fast path must support flashlight off")
require("Action.Home" in router, "Local fast path must support Home")
require("Action.Back" in router, "Local fast path must support Back")
require("Action.Recents" in router, "Local fast path must support Recents")
require("Action.Notifications" in router, "Local fast path must support Notifications")
require("OpenAiClient" not in router, "LocalCommandRouter must not depend on OpenAI")

for name, source in [("MainActivity", main), ("VoiceForegroundService", voice)]:
    require("AgentRuntime.matchLocal(" in source and "LocalCommandRouter.match(command)" in runtime,
            f"{name} must consult LocalCommandRouter")
    require("AgentRuntime.executeLocal(" in source and "orchestrator.executeConfirmed(" in runtime,
            f"{name} local path must execute through the guarded ActionEngine path")
    require("ownerGate.canExecuteAndroidActions" in source,
            f"{name} local path must preserve OwnerGate authorization")

main_local = main.find("AgentRuntime.matchLocal(")
main_model = main.find("val model = selectedModel")
require(main_local >= 0 and main_model >= 0 and main_local < main_model,
        "MainActivity local fast path must run before model selection")

voice_local = voice.find("AgentRuntime.matchLocal(")
voice_model = voice.find("val model = selectedModel ?: loadModelBlocking")
require(voice_local >= 0 and voice_model >= 0 and voice_local < voice_model,
        "Voice local fast path must run before model selection")

if errors:
    print("LOCAL FAST PATH CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("LOCAL FAST PATH CONTRACT: PASS")
