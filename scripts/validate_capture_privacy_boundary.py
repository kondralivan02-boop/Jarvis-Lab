#!/usr/bin/env python3
"""Source wiring only; Android capture/lock transitions require a real device."""
from pathlib import Path
r = Path(__file__).resolve().parents[1]
s = (r / 'app/src/main/java/io/jarvis/mobile/vision/ScreenCaptureService.kt').read_text()
capture = s[s.index('fun captureJpegBase64('):s.index('private fun startProjection(')]
assert 'private fun isCaptureBlocked()' in s
assert 'BuildConfig.APPLICATION_ID.endsWith(".lab")' in s
assert 'isSensitiveWindowActive() != false' in s
assert capture.index('if (isCaptureBlocked()) return null') < capture.index('val reader = imageReader')
assert capture.count('if (isCaptureBlocked()) return null') >= 2
assert 'if (isCaptureBlocked()) null else {' in capture
assert '.takeUnless { isCaptureBlocked() }' in capture
assert 'image.use' in capture
print('CAPTURE PRIVACY BOUNDARY: PASS (static; Android runtime NOT RUN)')
