#!/usr/bin/env python3
"""Static Lab-only cloud-independent authority wiring. Not an Android runtime test."""
from pathlib import Path
import re
root = Path(__file__).resolve().parents[1]
def read(path): return (root/path).read_text(encoding="utf-8")
owner = read("app/src/main/java/io/jarvis/mobile/security/OwnerGate.kt")
authority = read("app/src/main/java/io/jarvis/mobile/agent/AndroidOperationAuthority.kt")
voice = read("app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt")
main = read("app/src/main/java/io/jarvis/mobile/MainActivity.kt")
build = read("app/build.gradle.kts")
assert 'BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab"' in owner
assert 'Mode.LOCAL_APP' in owner and 'if (localApp) "NOT_BOUND"' in owner
assert 'if (localApp) true else mode == Mode.LOCKED' in owner
assert 'if (BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab") return digest("local-app-v1:" + context.packageName)' in authority
assert 'gate.requireAuthorized(session)' in authority
assert 'current.get() == null && dispatchLock.tryLock()' in authority
assert 'ConfirmationTicketGate.takeForDispatch(ticket, operation)' in authority
assert 'AndroidOperationAuthority.requireNativeDispatch(context,action)' in read("app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt")
assert 'val localLab = localMatch != null &&' in voice
assert 'val current = if (localLab) null else' in voice
assert 'val cloudSession = fresh ?: return@Thread' in voice
assert 'val s = session' in main and 'val cloudSession = s ?: run {' in main
assert 'ownerGate.canExecuteAndroidActions(session)' in main
assert '"OWNER_DEVICE_SHA256", "\\"\\""' in build and '"OWNER_ACCOUNT_SHA256", "\\"\\""' in build
assert 'applicationId = "io.jarvis.mobile.lab"' in build
assert 'versionCode = 14' in build
print("LAB LOCAL AUTHORITY STATIC WIRING: PASS; Android runtime NOT RUN")
