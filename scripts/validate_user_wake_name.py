#!/usr/bin/env python3
from pathlib import Path

root = Path(__file__).resolve().parents[1]
wake = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt").read_text()
stop = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceStopPhrases.kt").read_text()
prefs = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceWakeNameStore.kt").read_text()
foreground = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt").read_text()
activity = (root / "app/src/main/java/io/jarvis/mobile/MainActivity.kt").read_text()

checks = {
    "strict bounded user name validation": "fun validateCustomName(raw: String): String?" in wake
        and "name.length !in 2..16" in wake and "name.all { it.isLetter() }" in wake,
    "custom name replaces default wake": "val name = customName?.let(::validateCustomName)" in wake
        and "Regex.escape(name)" in wake,
    "foreground recognizes user name": foreground.count("selectedWakeName()") >= 4,
    "voice stop uses user name": "VoiceStopPhrases.matches(text, selectedWakeName())" in foreground
        and "commandAfterWake(raw, customName)" in stop,
    "Lab-only persistent setting": "BuildConfig.APPLICATION_ID.endsWith(\".lab\")" in prefs
        and 'private const val PREFS = "voice_wake_name"' in prefs,
    "save and reset visible in settings": 'text = "Как ко мне обращаться?"' in activity
        and "VoiceWakeNameStore.save(this," in activity
        and "VoiceWakeNameStore.reset(this)" in activity,
    "no voice name authority": "OwnerGate" not in prefs and "CELL" not in wake
}
checks["one-shot and typed cancellation use selected name"] = (
    "VoiceStopPhrases.matches(command, VoiceWakeNameStore.selectedName(this))" in activity
)
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " | " + name)
if not all(checks.values()):
    raise SystemExit(1)
print("CUSTOM WAKE WIRING: PASS (static only; Android build is separate)")
