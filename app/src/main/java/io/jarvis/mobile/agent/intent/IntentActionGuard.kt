package io.jarvis.mobile.agent.intent

import io.jarvis.mobile.agent.Action

/** Local semantics gate. Never let an LLM silently substitute screen capture for a camera photo. */
object IntentActionGuard {
    fun mismatch(intent: CommandIntent, proposed: Action, isCameraCapture: Boolean): String? {
        if (intent.ambiguousCapture) return "capture request needs clarification"
        if (proposed is Action.SystemScreenshot) {
            if (intent.prohibitsScreenCapture) return "screen capture expressly forbidden"
            if (intent.kind == IntentKind.TAKE_PHOTO) return "TAKE_PHOTO is not a screenshot"
            if (intent.kind == IntentKind.OPEN_APP) return "OPEN_APP is not a screenshot"
        }
        if (isCameraCapture) {
            if (intent.prohibitsCameraCapture) return "camera shutter expressly forbidden"
            if (intent.kind == IntentKind.TAKE_SCREENSHOT) return "TAKE_SCREENSHOT is not a camera photo"
        }
        return null
    }
}
