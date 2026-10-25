package io.jarvis.mobile.security
class OwnerGate(c:android.content.Context) {
 fun requireAuthorized(s:io.jarvis.mobile.openai.Session) { if(!android.content.TestPlatform.owner) throw SecurityException("OWNER_DENIED") }
 fun deviceFingerprint()="synthetic-device"
}
