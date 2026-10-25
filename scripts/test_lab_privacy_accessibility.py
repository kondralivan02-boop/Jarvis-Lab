#!/usr/bin/env python3
"""Host JVM tests of real pure policy sources plus basic Android integration contracts."""
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
main = (root / "app/src/main/java/io/jarvis/mobile/MainActivity.kt").read_text(encoding="utf-8")
service = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt").read_text(encoding="utf-8")
controller = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceController.kt").read_text(encoding="utf-8")
diag = (root / "app/src/main/java/io/jarvis/mobile/diagnostics/RuntimeDiagnostics.kt").read_text(encoding="utf-8")
status = (root / "app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityStatus.kt").read_text(encoding="utf-8")
checks = {
    "compact monochrome microphone icon beside Stop": 'ImageButton(this)' in main and "voiceRow.addView(toggle" in main,
    "microphone icon switches slash state": "R.drawable.ic_jarvis_microphone_off" in main and "R.drawable.ic_jarvis_microphone" in main,
    "no red oversized microphone control": 'button("МИК: ВКЛ")' not in main and 'root.addView(toggle)' not in main,
    "synchronous persisted lock": '.putBoolean(LabMicrophonePrivacyGate.MUTED_KEY, disable).commit()' in main,
    "mute does not stop Jarvis": 'stopCurrentCommand()' not in main[main.index("private fun toggleMicrophonePrivacy()"):main.index("private fun toggleVoiceMode()")],
    "mute keeps TTS intact": 'voice.stopMicrophoneCapture()' in main,
    "mute uses dedicated service action": 'ACTION_MICROPHONE_PRIVACY_CHANGED -> {' in service and 'ACTION_MICROPHONE_PRIVACY_CHANGED' in main,
    "late cloud speech result blocked": 'if (!recognitionActive || !running || microphoneMuted()) return' in service,
    "late local speech result blocked": 'microphoneMuted() || hearingEpoch != epoch' in service,
    "late one shot result blocked": 'if (!recognitionActive || destroyed || microphoneMuted()) return' in controller,
    "no duplicate accessibility button": 'accessibilitySetupButton' not in main,
    "voice foreground start guard": 'ACTION_START -> {\n                if (microphoneMuted())' in service,
    "voice listening guard": 'private fun listenNow() {\n        if (microphoneMuted())' in service,
    "voice retry guard": 'if (!running || microphoneMuted()) return' in service,
    "one-shot listener guard": 'if (microphoneMuted() || recognitionActive || destroyed) return' in controller,
    "saved opt-in cannot override mute": '|| microphoneMuted()) return' in main,
    "status distinguishes connection and Android enabled": "ENABLED_NOT_CONNECTED" in diag and "DISABLED" in diag,
    "user must visit Android settings": "Settings.ACTION_ACCESSIBILITY_SETTINGS" in main,
    "read-only accessibility state": "getEnabledAccessibilityServiceList" in status,
    "no hidden system permission writes": "Settings.Secure.putString" not in status and "WRITE_SECURE_SETTINGS" not in status,
}
for label, passed in checks.items():
    assert passed, label
print(f"LAB PRIVACY AND ACCESSIBILITY SOURCE CONTRACTS: {len(checks)}/{len(checks)} PASS")
compiler = shutil.which("kotlinc")
runtime = shutil.which("java")
if not compiler or not runtime:
    raise SystemExit("BLOCKED: kotlinc/java required for mandatory host policy tests")
with tempfile.TemporaryDirectory(prefix="jarvis-lab-privacy-") as tmp:
    suite = [
        ("voice/LabMicrophonePrivacyGate.kt", "tests/kotlin/LabMicrophonePrivacyGateTest.kt"),
        ("accessibility/AccessibilityConnectionPolicy.kt", "tests/kotlin/AccessibilityConnectionPolicyTest.kt"),
    ]
    for component, test in suite:
        source = root / "app/src/main/java/io/jarvis/mobile" / component
        jar = Path(tmp) / (source.stem + ".jar")
        subprocess.run([compiler, str(source), str(root / test), "-include-runtime", "-d", str(jar)], check=True)
        subprocess.run([runtime, "-jar", str(jar)], check=True)
