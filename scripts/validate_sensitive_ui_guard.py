#!/usr/bin/env python3
from pathlib import Path

root = Path(__file__).resolve().parents[1]
service = (root / "app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt").read_text()
engine = (root / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt").read_text()
policy = (root / "app/src/main/java/io/jarvis/mobile/agent/SensitiveUiActionPolicy.kt").read_text()
checks = {
    "policy covers banking and password windows": (
        "com.idamob.tinkoff.android" in policy and "hasPasswordInput" in policy
    ),
    "Android action dispatch checks sensitive context": (
        "SensitiveUiActionPolicy.isUiAutomation(action)" in engine
        and "isSensitiveWindowActive() != false" in engine
    ),
    "cloud vision disabled on sensitive context": (
        engine.count("isSensitiveWindowActive() != false") >= 3
    ),
    "Accessibility observes protected package and password flag": (
        "SensitiveUiActionPolicy.isSensitiveWindow(pkg, hasPasswordField)" in service
        and "node.isPassword" in service
    ),
    "Accessibility refuses unknown/truncated UI": (
        "rootInActiveWindow ?: return true" in service
        and "truncated ||" in service
    ),
    "redacts screen summaries": (
        'return "SENSITIVE_WINDOW_REDACTED"' in service
    ),
    "blocks direct gesture at dispatch": (
        "fun tap(x: Float, y: Float): Boolean {\n        if (isSensitiveWindowActive()) return false" in service
        and "durationMs: Long): Boolean {\n        if (isSensitiveWindowActive()) return false" in service
    ),
    "blocks text and node-click operations": (
        service.count("if (isSensitiveWindowActive()) return false") >= 7
    ),
}
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " | " + name)
if not all(checks.values()):
    raise SystemExit(1)
print("Sensitive UI source wiring: PASS (static only; not Android build/device evidence)")
