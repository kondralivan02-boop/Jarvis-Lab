#!/usr/bin/env python3
"""Static voice-cancellation integration contracts plus optional real Kotlin/JVM tests.

The static pass is NOT an Android device or Gradle build result.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[1]
voice = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt").read_text()
ui = (root / "app/src/main/java/io/jarvis/mobile/MainActivity.kt").read_text()
gate = (root / "app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt").read_text()
phrases = (root / "app/src/main/java/io/jarvis/mobile/voice/VoiceStopPhrases.kt").read_text()
problems = []


def require(ok, message):
    if not ok:
        problems.append(message)


def section(source, beginning, ending):
    first = source.find(beginning)
    last = source.find(ending, first + len(beginning))
    if first == -1 or last == -1:
        problems.append("Missing source boundary: " + beginning)
        return ""
    return source[first:last]


results = section(voice, "override fun onResults(", "private fun handleRecognizedText(")
listen = section(voice, "private fun listenNow()", "private fun stopListening()")
cancel = section(voice, "private fun cancelCurrentCommand()", "private fun executeCommand(")
confirmed = section(voice, "if (pending != null && normalized in CONFIRM_WORDS)", "if (pending != null && normalized in CANCEL_WORDS)")
send = section(ui, "private fun send(text: String)", "private fun append(line: String)")

require("AgentCommandCancellation.cancel()" in cancel,
        "Voice cancellation must invalidate the shared epoch")
require("commandGeneration.incrementAndGet()" in cancel,
        "Voice cancellation must invalidate the local command generation")
voice_stop = "VoiceStopPhrases.matches(text, selectedWakeName())"
ui_stop = "VoiceStopPhrases.matches(command, VoiceWakeNameStore.selectedName(this))"
require(voice_stop in results,
        "Stop phrase must be recognized from final speech results")
require(0 <= results.find(voice_stop) < results.find("processing.get()"),
        "Stop phrase must be handled before busy results are ignored")
require("processing.get()" not in listen.split("if (!running", 1)[-1].split("return", 1)[0],
        "Recognizer must be startable during processing")
require("scheduleListen(150L)" in confirmed and "stopListening()" in confirmed,
        "Confirmed action must listen for interruption too")
require("speakIfActive(" in confirmed and "speakIfActive(" in voice,
        "Stale voice worker TTS must be suppressed")
require("AgentCommandCancellation.isActive(cancellationEpoch)" in voice and
        voice.count("AgentCommandCancellation.isActive(cancellationEpoch)") >= 2,
        "Both voice worker paths must check shared cancellation epoch")
require("AgentCommandCancellation.isActive(cancellationEpoch)" in send and
        send.count("AgentCommandCancellation.isActive(cancellationEpoch)") == 3,
        "All three UI worker paths must check shared cancellation epoch")
require(0 <= send.find(ui_stop) < send.find("val s = session"),
        "UI cancellation must not wait for login")
require(0 <= send.find(ui_stop) < send.find("AgentExecutionGate.tryAcquire()"),
        "UI cancellation must bypass the busy execution gate")
require("VoiceForegroundService.ACTION_CANCEL_COMMAND" in send,
        "UI cancellation must reach running voice mode")
require(send.count("if (!commandIsActive()) return@runOnUiThread") >= 4,
        "UI callbacks must recheck cancellation before publishing")
require("ACTION_CANCEL_COMMAND" in voice and "ACTION_STOP" in voice,
        "Stop current command and stop voice service must remain separate actions")
require("AtomicLong" in gate and "fun snapshot()" in gate and "fun cancel()" in gate,
        "Cancellation epoch must be atomic")
require("fun matches(raw: String, customName: String? = null)" in phrases,
        "Shared exact stop phrase matcher must exist")
require(phrases.rstrip().endswith("}\n}"),
        "VoiceStopPhrases object must be closed: regression from unbuilt code")

if problems:
    print("VOICE CANCELLATION CONTRACT: FAIL\n" + "\n".join(problems))
    sys.exit(1)

print("VOICE CANCELLATION CONTRACT: PASS (static integration checks)")

compiler = shutil.which("kotlinc")
if compiler is None:
    print("VOICE CANCELLATION JVM: SKIPPED (kotlinc unavailable; requires Android Gradle compile)")
    sys.exit(0)

sources = [
    root / "app/src/main/java/io/jarvis/mobile/agent/Action.kt",
    root / "app/src/main/java/io/jarvis/mobile/agent/ConfirmationTicketGate.kt",
    root / "app/src/main/java/io/jarvis/mobile/agent/AgentCommandCancellation.kt",
    root / "app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt",
    root / "app/src/main/java/io/jarvis/mobile/voice/VoiceStopPhrases.kt",
    root / "scripts/tests/VoiceCancellationJvmTest.kt",
]
with tempfile.TemporaryDirectory(prefix="jarvis-voice-test-") as temporary:
    jar = Path(temporary) / "voice-cancellation.jar"
    subprocess.run([compiler, *map(str, sources), "-include-runtime", "-d", str(jar)], check=True)
    subprocess.run(["java", "-jar", str(jar)], check=True)
