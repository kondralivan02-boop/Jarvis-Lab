#!/usr/bin/env python3
from pathlib import Path
import sys
import re

ROOT = Path(__file__).resolve().parents[1]
orch = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt"
).read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require("var previousAction: Action? = null" in orch,
        "Agent must track the previously executed action")
require("isRedundantOpenApp" in orch,
        "Agent must detect immediate duplicate app relaunches")
require("SKIPPED_DUPLICATE_OPEN_APP" in orch,
        "Duplicate app relaunch must be explicit in diagnostics")
require("previousAction = action" in orch,
        "Previous action must advance only after real execution")
require("executedActions += 1" in orch,
        "Real Android action budget accounting must remain present")

require("appLaunchVerified" in orch,
        "App launch must be verified against the observed Accessibility screen")
require("UNVERIFIED_APP_OPEN:" in orch,
        "Unverified app launch must be explicit in diagnostics")
require("screenSummary = screenSummary" in orch,
        "Duplicate open-app suppression must use the current observed screen")
require("pendingAppOpenVerification" in orch,
        "Agent must gate follow-up actions on verified app launch")
require("target package not observed before next action" in orch,
        "Unverified app launch must block the next Android action")
# Null-safe parsing and optional cognitive plans changed spelling, not the gate.
# Require real matches before comparing offsets: find() == -1 must never PASS.
parse = re.search(r"val\s+obj\s*=\s*actions\??\.optJSONObject\(0\)", orch)
multiple = re.search(r"if\s*\((?:actions\s*!=\s*null\s*&&\s*)?actions\.length\(\)\s*>\s*1\)", orch)
for gate, boundary, message in (
    ("pendingAppOpenVerification", parse, "App launch verification must precede parsing the next action"),
    ("pendingNotificationOpenVerification", multiple, "Notification verification must precede accepting follow-up actions"),
):
    position = orch.find("val " + gate)
    require(position >= 0 and boundary is not None and position < boundary.start(), message)
require(
    "SCREEN_SUMMARY_PACKAGE_PATTERN" in orch
    and "screenSummaryPackageNames(" in orch
    and 'screenSummary.contains(' not in orch,
    "App and notification verification must compare parsed package tokens, not substrings",
)
require(
    "observeScreenAfterTransition" in orch
    and "TRANSITION_VERIFY_TIMEOUT_MS" in orch
    and "TRANSITION_VERIFY_POLL_MS" in orch
    and "Thread.sleep(" in orch,
    "App/notification transitions must be polled for bounded Accessibility verification instead of relying on one fixed settle sample",
)
if errors:
    print("AGENT NAVIGATION CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("AGENT NAVIGATION CONTRACT: PASS")
