#!/usr/bin/env python3
"""Structural checks only: do not claim Android lock-screen runtime verification."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
service = (root / "app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt").read_text()
engine = (root / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text()
policy = (root / "app/src/main/java/io/jarvis/mobile/agent/DeviceLockActionPolicy.kt").read_text()
checks = {
    "checks Android device lock and visible keyguard": (
        "keyguard.isDeviceLocked" in service and "keyguard.isKeyguardLocked" in service
    ),
    "Android query fail closed": (
        "getSystemService(Context.KEYGUARD_SERVICE)" in service
        and "}.getOrDefault(true)" in service
    ),
    "unknown lock states denied by pure policy": (
        "deviceLocked != false || keyguardShowing != false" in policy
    ),
    "sensitive-screen gate checks OS lock first": (
        "private fun sensitiveWindowActive(): Boolean {\n        if (isSystemLockActiveOrUnknown()) return true" in service
        and 'if (!io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) return false' in service
    ),
    "guard still applied at gesture dispatch": (
        "fun tap(x: Float, y: Float): Boolean {\n        if (isSensitiveWindowActive()) return false" in service
        and "if (labSecurityEnabled && SensitiveUiActionPolicy.isUiAutomation(action)" in engine
    ),
    "screen observation redacts sensitive context": (
        'if (isSensitiveWindowActive()) return "SENSITIVE_WINDOW_REDACTED"' in service
    ),
    "vision request denied for sensitive context": (
        engine.count("isSensitiveWindowActive() != false") >= 3
    ),
}
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " | " + name)
if not all(checks.values()):
    raise SystemExit(1)
print("Device lock preflight static PASS; Android build/device tests still required")
