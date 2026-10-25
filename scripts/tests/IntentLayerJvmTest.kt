package io.jarvis.mobile.agent.intent

import io.jarvis.mobile.agent.Action

fun main() {
    var count = 0
    fun checkCase(value: Boolean, label: String) {
        if (!value) error("FAIL: $label")
        count++
    }
    // JVM regression tests complement the Android-runtime smoke test in RuntimeDiagnostics.
    checkCase(IntentClassifier.classify("привет").kind == IntentKind.GENERIC_AGENT_TASK, "plain chat initializes")
    checkCase(IntentClassifier.classify("привет").kind == IntentKind.GENERIC_AGENT_TASK, "repeated plain chat")
    checkCase(IntentClassifier.classify("привет, расскажи про проект").kind == IntentKind.GENERIC_AGENT_TASK, "extended chat")
    checkCase(IntentClassifier.classify("Не делай скриншот").prohibitsScreenCapture, "screen negation parsed")
    checkCase(IntentClassifier.classify("Не фотографируй").prohibitsCameraCapture, "camera negation parsed")
    val photo = listOf("Джарвис, сфотографируй меня", "Сделай фото", "Сделай фотографию", "Сфоткай меня", "Take a photo")
    checkCase(IntentClassifier.classify("открой камеру").kind == IntentKind.OPEN_APP, "reported camera opening phrase")
    checkCase(IntentClassifier.classify("сделай фото").kind == IntentKind.TAKE_PHOTO, "reported photo phrase")
    checkCase(IntentClassifier.classify("сфотографируй").kind == IntentKind.TAKE_PHOTO, "standalone Russian photo imperative")
    photo.forEach { checkCase(IntentClassifier.classify(it).kind == IntentKind.TAKE_PHOTO, "photo $it") }
    val screenshots = listOf("Сделай скриншот", "Сделай снимок экрана", "Сфотографируй экран", "Screenshot")
    screenshots.forEach { checkCase(IntentClassifier.classify(it).kind == IntentKind.TAKE_SCREENSHOT, "screen $it") }
    checkCase(IntentClassifier.classify("Сделай снимок").ambiguousCapture, "vague shot")
    checkCase(IntentClassifier.classify("Сделай фото и скриншот").ambiguousCapture, "mixed capture")
    checkCase(IntentClassifier.classify("Открой камеру, но не делай фото").kind == IntentKind.OPEN_APP, "camera only")
    checkCase(IntentClassifier.classify("Открой камеру, но не делай фото").prohibitsCameraCapture, "camera no photo")
    checkCase(IntentClassifier.classify("Не делай скриншот").prohibitsScreenCapture, "screen negation")
    checkCase(IntentClassifier.classify("Домой").kind == IntentKind.GO_HOME, "home")
    checkCase(IntentClassifier.classify("Назад").kind == IntentKind.GO_BACK, "back")
    checkCase(IntentClassifier.classify("Привет, представься").kind == IntentKind.GENERIC_AGENT_TASK, "chat generic")
    val takePhoto = IntentClassifier.classify("сфотографируй меня")
    val screen = IntentClassifier.classify("сделай скриншот")
    val openCamera = IntentClassifier.classify("Открой камеру, но не делай фото")
    checkCase(IntentActionGuard.mismatch(takePhoto, Action.SystemScreenshot, false) != null, "photo cannot screenshot")
    checkCase(IntentActionGuard.mismatch(takePhoto, Action.OpenApp("камера"), false) == null, "photo can open camera")
    checkCase(IntentActionGuard.mismatch(screen, Action.SystemScreenshot, false) == null, "screen can screenshot")
    checkCase(IntentActionGuard.mismatch(screen, Action.ClickText("Shutter"), true) != null, "screen cannot shutter")
    checkCase(IntentActionGuard.mismatch(openCamera, Action.ClickText("Capture"), true) != null, "open only cannot shutter")
    checkCase(IntentActionGuard.mismatch(openCamera, Action.SystemScreenshot, false) != null, "open only cannot screenshot")
    checkCase(IntentActionGuard.mismatch(IntentClassifier.classify("не делай скриншот"), Action.SystemScreenshot, false) != null, "screen negated")
    checkCase(IntentActionGuard.mismatch(IntentClassifier.classify("Сделай снимок"), Action.SystemScreenshot, false) != null, "ambiguous blocked")
    checkCase(IntentActionGuard.mismatch(IntentClassifier.classify("привет"), Action.Home, false) == null, "generic not overblocked")
    println("INTENT LAYER JVM: $count/$count PASS")
}
