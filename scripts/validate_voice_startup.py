#!/usr/bin/env python3
"""Passive startup readiness and microphone lifecycle source contracts."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
def source(path):
    return (root / "app/src/main/java/io/jarvis/mobile" / path).read_text()

main = source("MainActivity.kt")
service = source("voice/VoiceForegroundService.kt")
hearing = source("hearing/HearingEngine.kt")
pcm = source("hearing/AndroidPcmSource.kt")
trace = source("voice/VoiceStartupTrace.kt")
diagnostics = source("diagnostics/RuntimeDiagnostics.kt")
lab = (root / "app/src/lab/java/io/jarvis/mobile/hearing/LabHearingBackend.kt").read_text()
assert "VoiceStartupTrace.Stage.ASSETS_VERIFIED" in lab
assert "VoiceStartupTrace.Stage.VAD_READY" in lab
assert "VoiceStartupTrace.Stage.ASR_READY" in lab
assert lab.index("HearingModelIntegrity.verify") < lab.index("VoiceStartupTrace.Stage.ASSETS_VERIFIED")
assert lab.index("Vad(") < lab.index("VoiceStartupTrace.Stage.VAD_READY")
assert lab.index("OnlineRecognizer(") < lab.index("VoiceStartupTrace.Stage.ASR_READY")
assert trace.index("ASSETS_VERIFIED") < trace.index("VAD_READY") < trace.index("ASR_READY") < trace.index("MODEL_READY")

assert "VoiceStartupTrace.begin()" in main
assert "waitForVoiceModeStart(50)" in main
assert "VoiceStartupTrace.isListeningReady()" in main
assert "Микрофон ещё не готов" in main
start = service[service.index("ACTION_START -> {"):service.index("override fun onBind(")]
assert "scheduleListen(0L)" in start
assert "VoiceStartupTrace.Stage.FOREGROUND_READY" in start
assert "startAsForeground(" in start
assert "ensureRecognizer()" in service[service.index("private fun listenNow()"):service.index("private fun stopListening()")]
assert "private fun ensureRecognizer()" in service
assert "if (::recognizer.isInitialized)" in service
assert "VoiceStartupTrace.Stage.SERVICE_CREATED" in service
assert "VoiceStartupTrace.Stage.LISTEN_REQUESTED" in service
assert "VoiceStartupTrace.Stage.MODEL_READY" in service
assert "VoiceStartupTrace.Stage.MICROPHONE_STARTED" in service
assert "VoiceStartupTrace.Stage.FIRST_PCM" in service
assert "VoiceStartupTrace.Stage.SYSTEM_READY" in service
assert "onFirstPcmFrame = {" in service and "RuntimePresentation.listening()" in service
assert "onBackendReady: () -> Unit" in hearing
assert "onCaptureStarted: () -> Unit" in hearing
assert "onFirstPcmFrame: () -> Unit" in hearing
assert hearing.index("decoder.begin()") < hearing.index("notify(epoch, onBackendReady)") < hearing.index("s.start()")
assert hearing.index("s.start()") < hearing.index("notify(epoch, onCaptureStarted)") < hearing.index("val n=s.read(chunk)")
assert hearing.index("val n=s.read(chunk)") < hearing.index("notify(epoch, onFirstPcmFrame)")
assert "record.recordingState==AudioRecord.RECORDSTATE_RECORDING" in pcm
assert 'results += Result(' in diagnostics and '"Voice startup timing"' in diagnostics
assert "VoiceStartupTrace.diagnostic()" in diagnostics
assert "FIRST_PCM" in trace and "SYSTEM_READY" in trace
assert "tap_to_listening_ms=" in trace
for unsafe in ["FileOutputStream", "HttpURLConnection", "Log.d(", "Log.i(", "RuntimePermissions", "accessToken", "session.subject"]:
    assert unsafe not in trace, unsafe
assert "recognitionCooldownUntilMs - SystemClock.elapsedRealtime()" in service
warmup = source("hearing/HearingBackendWarmup.kt")
factory = source("hearing/LabHearingBackendFactory.kt")
assert "HearingBackendWarmup.prewarm" in main
assert "maybePrewarmLocalHearing()" in main
prewarm = main[main.index("private fun maybePrewarmLocalHearing()"):main.index("override fun onResume()")]
assert "if (!ownerGate.canExecuteAndroidActions(session)) return" in prewarm
assert prewarm.index("if (!ownerGate.canExecuteAndroidActions(session)) return") < prewarm.index("HearingBackendWarmup.prewarm")
assert "VoiceForegroundService.serviceRunning || voiceModeStartRequested || voiceModeStopPending" in main
assert "HearingBackendWarmup.releaseIdle()" in main
assert "HearingBackendWarmup.takeOrCreate(" in service
assert "PREWARM_REUSED" in service and "PREWARM_WAITED" in service
assert "PREWARM_REUSED" in trace and "PREWARM_WAITED" in trace
assert "LAB_PREWARM_DISCARDED" in warmup and "slot.claimed" in warmup
assert "IDLE_SECONDS = 20L" in warmup and "backend.close()" in warmup
assert 'APPLICATION_ID.endsWith(".lab")' in factory
assert "HearingModelIntegrity.verify" in lab
build_script = (root / "scripts/build_lab.sh").read_text()
assert build_script.count("bash scripts/test_hearing_warmup.sh") == 1
print("VOICE STARTUP SOURCE CONTRACT: PASS (static only)")
