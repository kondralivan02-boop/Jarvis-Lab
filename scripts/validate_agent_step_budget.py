#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
orch = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt").read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require("MAX_ANDROID_ACTIONS = 4" in orch,
        "Android action budget must stay capped at four actions")
require("MAX_PLANNER_ROUNDS" in orch and "MAX_ANDROID_ACTIONS + 1" in orch,
        "Planner must reserve one extra round for final completion verification")
require("var executedActions = 0" in orch,
        "Agent must track executed Android actions separately from planner rounds")
require("executedActions += 1" in orch,
        "Executed action counter must advance only after execution")
require("executedActions >= maxActions" in orch and
        "else MAX_ANDROID_ACTIONS" in orch and "else MAX_PLANNER_ROUNDS" in orch,
        "Agent must hard-stop under policy limits; stable must retain 4/5")
policy = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/AgentExecutionPolicy.kt").read_text()
require('packageId != "io.jarvis.mobile.lab" || !optedIn' in policy and
        'AgentExecutionPolicy(false, 4, 5,' in policy and
        '"CLOUD_BUDGET"' in policy and '"DEADLINE"' in policy and '"REPEATED_STEP"' in policy,
        "Expanded budget requires exact Lab opt-in, bounded time/HTTP and repeat checks")
require("maximum Android actions reached" in orch,
        "Hard action-budget stop must be explicit in diagnostics")
require("No more Android actions may be executed for this command" in orch,
        "Final planner round must be completion-only after the action budget is exhausted")
require("maximum planner rounds reached" in orch,
        "Planner round fallback must remain bounded")

require(
    "val actionHistory = mutableListOf<String>()" in orch
    and "Executed Android action history:" in orch
    and "Do not repeat an already completed step" in orch
    and "actionHistory +=" in orch,
    "Planner follow-up rounds must include executed Android action history to avoid repeating completed steps",
)

if errors:
    print("AGENT STEP BUDGET CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("AGENT STEP BUDGET CONTRACT: PASS")
