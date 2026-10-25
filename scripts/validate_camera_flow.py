#!/usr/bin/env python3
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]

engine = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt"
).read_text(encoding="utf-8")

safety = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/ActionSafetyPolicy.kt"
).read_text(encoding="utf-8")

orchestrator = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt"
).read_text(encoding="utf-8")

client = (
    ROOT
    / "app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt"
).read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require("cameraCaptureAuthorized" in safety,
        "Camera capture policy must receive explicit user authorization")
require('it == "фото" || it == "photo"' in safety
        and 'normalized.split(" | ")' in safety,
        "Standalone Фото/Photo accessibility button labels must require shutter confirmation")
require('"unlabeled Russian photo button"' in (ROOT / "scripts/tests/CameraSafetyPolicyJvmTest.kt").read_text(encoding="utf-8")
        and '"unlabeled English photo button"' in (ROOT / "scripts/tests/CameraSafetyPolicyJvmTest.kt").read_text(encoding="utf-8"),
        "JVM regression tests must cover short camera button labels")
require("captureDescriptor(action.text, targetDescriptor)" in safety
        and "captureDescriptor(action.viewId, targetDescriptor)" in safety,
        "Camera confirmation must inspect requested element identity AND accessibility description")
require("isCameraCaptureTarget(captureDescriptor(action.text, targetDescriptor))" in safety
        and "isCameraCaptureTarget(captureDescriptor(action.viewId, targetDescriptor))" in safety,
        "Camera action classification must not trust only an externally observed descriptor")
require('"shutter view ID with benign descriptor"' in (ROOT / "scripts/tests/CameraSafetyPolicyJvmTest.kt").read_text(encoding="utf-8"),
        "Camera test suite must prevent descriptor-only bypass")
require("isCameraCaptureTarget(label)" in safety,
        "Camera shutter/capture targets must have a dedicated safety gate")
require('"Подтвердить съёмку фотографии"' in safety,
        "Recognized camera shutter must have a separate confirmation prompt")
require(
    'if (isCameraCaptureTarget(label)) {\n            return "Подтвердить съёмку фотографии"' in safety
    and "return if (cameraCaptureAuthorized)" not in safety,
    "Explicit photo request must not bypass separate shutter confirmation",
)
require("explicitPhotoCapturesRemaining" in orchestrator
        and "explicitPhotoCapturesRemaining -= 1" in orchestrator
        and "engine.isCameraCaptureAction(action)" in orchestrator,
        "One explicit photo request must authorize at most one successful camera capture")
require("PHOTO_REQUEST_PATTERNS" in orchestrator,
        "Explicit photo requests must be recognized independently of the planner")
require("PHOTO_NEGATION_PATTERNS" in orchestrator
        and "PHOTO_NEGATION_LOOKBACK_CHARS" in orchestrator
        and "requestMatches.any" in orchestrator
        and "!PHOTO_NEGATION_PATTERNS.any" in orchestrator,
        "Photo authorization must accept only a locally non-negated explicit request")
require(r'Regex("""\b(сфотографируй|сфоткай|сними\s+фото|сделай\s+(мне\s+)?фото|сделай\s+снимок)\b""")' in orchestrator,
        "Russian explicit-photo regex must use Kotlin raw-string escapes correctly")
require(r'Regex("""\b(take|make|shoot)\s+(a\s+)?(photo|picture)\b""")' in orchestrator,
        "English explicit-photo regex must use Kotlin raw-string escapes correctly")
require("tapWithContext(action, cameraCaptureConfirmed)" in engine,
        "Tap execution must forward shutter authorization to the last-moment check")
tap_body = engine[
    engine.index("private fun tapWithContext("):
    engine.index("private fun readNotifications(")
]
require(
    "ActionSafetyPolicy.canDispatchObservedTap(action, target, cameraCaptureConfirmed)" in tap_body
    and tap_body.index("ActionSafetyPolicy.canDispatchObservedTap(") < tap_body.index(".tap(action.x, action.y)"),
    "Coordinate tap must recheck the freshly observed target BEFORE dispatching a gesture",
)
accessibility = (ROOT / "app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt").read_text()
require(
    "clickText(action.text, cameraCaptureConfirmed)" in engine
    and "clickViewId(action.viewId, cameraCaptureConfirmed)" in engine,
    "Text and view-ID clicks must forward shutter consent into accessibility dispatch",
)
require(
    "clickNodeOrParent(target, Action.ClickText(text)," in accessibility
    and "clickNodeOrParent(target, Action.ClickViewId(viewId)," in accessibility
    and accessibility.count("AndroidOperationAuthority.photoAuthorized()") >= 3,
    "Accessibility must validate the selected click target, not only the planner's previous observation",
)
click_body = accessibility[
    accessibility.index("private fun clickNodeOrParent("):
    accessibility.index("companion object {")
]
require(
    "ActionSafetyPolicy.canDispatch(action, actualTarget, cameraCaptureConfirmed)" in click_body
    and click_body.index("ActionSafetyPolicy.canDispatch(") < click_body.index("candidate.performAction("),
    "Each clickable accessibility target must pass the camera safety gate before ACTION_CLICK",
)
require(
    "fun canDispatchObservedTap(" in safety
    and "currentTargetDescriptor.isNotBlank()" in safety
    and "canDispatch(action, currentTargetDescriptor, cameraCaptureConfirmed)" in safety,
    "Unobserved coordinate targets must fail closed even with camera authorization",
)
require("ActionSafetyPolicy.canDispatch(action, actionTargetDescriptor(action), cameraCaptureConfirmed)" in engine,
        "Camera safety must re-evaluate the live target before Android dispatch")
require('throw SecurityException("Camera shutter requires separate confirmation")' in engine,
        "Unconfirmed shutter detected at dispatch must be blocked")
require("cameraCaptureConfirmed: Boolean = false" in engine
        and "cameraCaptureConfirmed: Boolean = false" in orchestrator,
        "Unconfirmed planner actions must not inherit camera approval")
require("engine.execute(action, cameraCaptureConfirmed, confirmationTicket, expectedEpoch)" in orchestrator,
        "Confirmed dispatch must forward camera authorization explicitly")
require("executeConfirmed(action, allowAndroidActions = allowAndroidActions, expectedEpoch=presentationEpoch)" in orchestrator,
        "Ordinary planner actions must use the default unconfirmed camera policy")
require("executeConfirmed(action, allowAndroidActions = allowAndroidActions, cameraCaptureConfirmed = true)" not in orchestrator,
        "Planner must not silently grant camera shutter authorization")
runtime_source = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt").read_text()
confirm_source = runtime_source[runtime_source.index("fun confirm("):runtime_source.index("fun executeLocal(")]
local_source = runtime_source[runtime_source.index("fun executeLocal("):runtime_source.index("fun plan(")]
require("cameraCaptureConfirmed = confirmationTicket.cameraCaptureAuthorized" in confirm_source,
        "Confirmed execution must use the consumed ticket's shutter-specific privilege")
require("cameraCaptureConfirmed = true" not in runtime_source,
        "No confirmation path may grant blanket camera authorization")
require("cameraCaptureConfirmed = confirmationTicket.cameraCaptureAuthorized" not in local_source,
        "Local commands cannot inherit user-confirmed shutter privileges")
require('"stale harmless target becoming shutter is blocked at dispatch"' in (ROOT / "scripts/tests/CameraSafetyPolicyJvmTest.kt").read_text(),
        "JVM regression for a changed shutter target is missing")
jvm_camera_tests = (ROOT / "scripts/tests/CameraSafetyPolicyJvmTest.kt").read_text()
require(
    all(name in jvm_camera_tests for name in (
        "fresh shutter observation blocks text click after benign preflight",
        "fresh shutter observation blocks view ID click after benign preflight",
        "generic confirmation does not authorize shutter on text click",
        "shutter-specific confirmation allows intended selected text click",
    )),
    "Camera JVM regressions must cover dynamic ClickText/ClickViewId dispatch and explicit authorization",
)
require("Tap OK | target=" in engine,
        "Tap results must expose the observed target descriptor")
require("camera shutter" in client and "take-photo" in client,
        "Planner must understand successful camera shutter taps")
require("do not request another tap" in client,
        "Planner must stop after a successful single-photo shutter tap")
require("do not request open_app for the same app again" in client.lower(),
        "Planner must avoid immediate duplicate app relaunches")

if errors:
    print("CAMERA FLOW CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("CAMERA FLOW CONTRACT: PASS (static source checks)")

compiler = shutil.which("kotlinc")
if compiler is None:
    print("CAMERA SAFETY JVM: SKIPPED (kotlinc unavailable; Android Gradle build still required)")
    sys.exit(0)

with tempfile.TemporaryDirectory(prefix="jarvis-camera-safety-") as temporary:
    jar = Path(temporary) / "camera-safety.jar"
    sources = [
        ROOT / "app/src/main/java/io/jarvis/mobile/agent/Action.kt",
        ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionSafetyPolicy.kt",
        ROOT / "scripts/tests/CameraSafetyPolicyJvmTest.kt",
    ]
    subprocess.run(
        [compiler, *map(str, sources), "-include-runtime", "-d", str(jar)],
        check=True,
    )
    subprocess.run(["java", "-jar", str(jar)], check=True)
