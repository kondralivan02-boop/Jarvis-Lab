#!/usr/bin/env python3
"""Static integration checks and executed JVM visibility-policy test. Not a device test."""
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
def read(path):
    return (root / path).read_text(encoding="utf-8")

service = read("app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt")
controller = read("app/src/main/java/io/jarvis/mobile/accessibility/JarvisOutsideActionOverlay.kt")
policy = read("app/src/main/java/io/jarvis/mobile/accessibility/JarvisOutsideActionIndicatorPolicy.kt")
presentation = read("app/src/main/java/io/jarvis/mobile/ui/RuntimePresentation.kt")
main = read("app/src/main/java/io/jarvis/mobile/MainActivity.kt")
manifest = read("app/src/main/AndroidManifest.xml")
on = read("app/src/main/res/drawable/ic_jarvis_microphone.xml")
off = read("app/src/main/res/drawable/ic_jarvis_microphone_off.xml")

checks = {
    "tiny touchable mic icon near Stop": "voiceRow.addView(toggle, LinearLayout.LayoutParams(dp(44), dp(44))" in main,
    "icon is ImageButton not text": "val toggle = ImageButton(this)" in main,
    "crossed-off icon resource": "R.drawable.ic_jarvis_microphone_off" in main and "M3,3L21,21" in off,
    "normal icon resource": "R.drawable.ic_jarvis_microphone" in main and "viewportWidth" in on,
    "mute preserves Jarvis": "voice.stopMicrophoneCapture()" in main and "ACTION_MICROPHONE_PRIVACY_CHANGED" in main,
    "observer notices real phase changes": "activityChanged()" in presentation and "observeActivity" in presentation,
    "observer removed with service": service.count("stopObservingActivity(presentationObserver)") == 2,
    "overlay drawn only from active Accessibility": "TYPE_ACCESSIBILITY_OVERLAY" in controller,
    "overlay does not intercept touches": "FLAG_NOT_TOUCHABLE" in controller and "FLAG_NOT_FOCUSABLE" in controller,
    "overlay does not require new window permission": "SYSTEM_ALERT_WINDOW" not in manifest,
    "overlay does not record screen": "MediaProjection" not in controller and "ImageReader" not in controller,
    "screen-off guard": "isInteractive" in controller,
    "keyguard guard": "isDeviceLocked" in controller and "isKeyguardLocked" in controller,
    "external foreground package guard": "rootInActiveWindow?.packageName" in controller and "foregroundPackage != ownPackage" in policy,
    "only planning/action phases cause badge": "Phase.THINKING" in controller and "Phase.EXECUTING" in controller,
    "no claimed action success": "JARVIS · ДЕЙСТВИЕ" in policy and "ЗАВЕРШЕНО" not in controller,
    "overlay cleanup": "outsideActionOverlay.detach()" in service and "removeView(overlay)" in controller,
    "no new privilege": "WRITE_SECURE_SETTINGS" not in controller and "ACTION_ACCESSIBILITY_SETTINGS" not in controller,
}
for name, passed in checks.items():
    assert passed, name
print(f"LAB OUTSIDE ACTIVITY OVERLAY CONTRACTS: {len(checks)}/{len(checks)} PASS")

compiler = shutil.which("kotlinc")
java = shutil.which("java")
if not compiler or not java:
    raise SystemExit("BLOCKED: mandatory Kotlin host test requires kotlinc and java")
with tempfile.TemporaryDirectory(prefix="jarvis-outside-overlay-") as tmp:
    jar = Path(tmp) / "policy.jar"
    subprocess.run([
        compiler,
        str(root / "app/src/main/java/io/jarvis/mobile/accessibility/JarvisOutsideActionIndicatorPolicy.kt"),
        str(root / "tests/kotlin/JarvisOutsideActionIndicatorPolicyTest.kt"),
        "-include-runtime", "-d", str(jar)
    ], check=True)
    subprocess.run([java, "-jar", str(jar)], check=True)
