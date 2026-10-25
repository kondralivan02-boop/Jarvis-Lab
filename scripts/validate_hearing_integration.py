#!/usr/bin/env python3
"""Static wiring/privacy regression only; JVM/native/device checks are separate."""
from pathlib import Path
r=Path(__file__).resolve().parents[1]
v=(r/'app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt').read_text()
e=(r/'app/src/main/java/io/jarvis/mobile/hearing/HearingEngine.kt').read_text()
b=(r/'app/src/lab/java/io/jarvis/mobile/hearing/LabHearingBackend.kt').read_text()
assert 'hearingEpoch != epoch' in v and 'deliveringLocalHearing = true' in v
assert 'onResults(android.os.Bundle().apply' in v
assert 'AgentCommandCancellation.isActive(commandEpoch)' in v
assert 'AgentCommandCancellation.isActive(hearingDeferredEpoch)' in v
controller=(r/'app/src/main/java/io/jarvis/mobile/voice/VoiceController.kt').read_text()
assert 'VoiceForegroundService.ACTION_SPEAK' in controller
assert 'PcmCapture.anyBusy()' in controller
final=v[v.index('override fun onResults'):v.index('private fun handleRecognizedText')]
assert final.index('VoiceStopPhrases.matches(text, selectedWakeName())') < final.index('processing.get()')
assert 'handleRecognizedText(recognizedText)' in final
assert 'val recognizedText = alternateWake ?: text' in final
assert final.index('VoiceStopPhrases.matches(text, selectedWakeName())') < final.index('val alternateWake =')
assert final.index('val alternateWake =') < final.index('if (recognizedText.isBlank())')
assert 'VoiceWakePhrase.wakeOnlyAlternative(' in final
assert 'pendingConfirmation == null && !processing.get()' in final
assert '!hearingPrefs.getBoolean("system_fallback", true)' in v
assert 'activeUtteranceId != null' in v[v.index('private fun listenNow'):v.index('private fun stopListening')]
assert e.index('PcmCapture.releaseMicrophone()') < e.index('.decode(segment')
assert 'if(cancelled || failed) text=""' in e and 'segment?.fill(0)' in e
assert 'worker.execute' in e and 'backend?.close()' in e
assert 'stream.release()' in b and 'vadContext.fill(0f)' in b
for s in (e,b):
    for forbidden in ('FileOutputStream','HttpURLConnection','upload','Log.d(', 'Log.i('):
        assert forbidden not in s, forbidden
print('HEARING INTEGRATION: PASS (static wiring/privacy only)')
