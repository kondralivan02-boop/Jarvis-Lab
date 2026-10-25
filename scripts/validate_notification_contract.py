#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

listener = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/notifications/JarvisNotificationListenerService.kt"
).read_text(encoding="utf-8")

client = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt"
).read_text(encoding="utf-8")

safety = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/ActionSafetyPolicy.kt"
).read_text(encoding="utf-8")

engine = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt"
).read_text(encoding="utf-8")

orchestrator = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt"
).read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require("|clearable=" in listener,
        "Notification summary must expose whether an item is clearable")
require("require(target.isClearable)" in listener,
        "Dismiss must reject non-clearable notifications")
require("cancelNotification(key)" in listener,
        "Dismiss must use NotificationListenerService cancellation")
require("!isActive(key)" in listener,
        "Dismiss must verify that the notification key disappeared")
require("Notification dismissal was not confirmed" in listener,
        "Unverified dismissal must fail truthfully")
require("Notification open request sent for" in listener,
        "Open action must not claim that the destination screen opened")
require("inspect CURRENT_ANDROID_SCREEN before claiming" in client,
        "Planner must verify the UI after notification content intent dispatch")
require("success is reported only after the notification key disappears" in client,
        "Planner instructions must preserve verified dismissal semantics")
require("is Action.DismissNotification" in safety,
        "Dismiss notification must remain confirmation-gated")
require("validateDismissTarget" in listener,
        "Dismiss target must support preflight validation before confirmation")
require("preflightConfirmation" in engine,
        "Action engine must preflight risky notification dismissals")
require("PREFLIGHT_ERROR:" in orchestrator,
        "Agent must stop before confirmation when dismissal preflight fails")
require("notificationOpenVerified" in orchestrator,
        "Notification open must have local observed-screen verification")
require("UNVERIFIED_NOTIFICATION_OPEN:" in orchestrator,
        "Unverified notification open must be explicit in diagnostics")
require("Accessibility недоступен" in orchestrator,
        "Open notification must not claim success when Accessibility evidence is unavailable")
require("queryTokens.all" in listener,
        "Notification matching must require every normalized query token")
require("EXTRA_SUB_TEXT" in listener and "EXTRA_BIG_TEXT" in listener,
        "Notification matching should include extended notification text")
require("normalizeForMatch" in listener,
        "Notification matching must normalize punctuation and case")
require("onNotificationRemoved" in listener,
        "Dismiss verification must observe NotificationListener removal callbacks")
require("removedAtMillis.containsKey(key)" in listener,
        "Dismiss verification must accept an observed removal event")
require("but the app reposted a matching notification" in listener,
        "Dismiss must distinguish a successful removal from an app repost")

require("pruneRemovedHistory" in listener
        and "MAX_REMOVED_HISTORY" in listener
        and "REMOVED_HISTORY_TTL_MS" in listener,
        "Notification removal history must be bounded and pruned")
if errors:
    print("NOTIFICATION CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("NOTIFICATION CONTRACT: PASS")
