package io.jarvis.mobile.agent

fun main() {
    val bank = "com.idamob.tinkoff.android"
    val gestures = listOf<Action>(
        Action.Tap(50f, 100f), Action.Swipe(0f, 0f, 50f, 50f),
        Action.ClickText("1"), Action.ClickViewId("pin_1"),
        Action.TypeText("1234"), Action.TypeViewId("pin", "1234"),
        Action.ScrollForward, Action.ScrollBackward,
        Action.SetClipboard("1234"), Action.ReadClipboard, Action.SystemScreenshot
    )
    gestures.forEach {
        check(SensitiveUiActionPolicy.blocks(it, bank, false))
        check(SensitiveUiActionPolicy.blocks(it, "org.example.login", true))
        check(!SensitiveUiActionPolicy.blocks(it, "org.example.music", false))
    }
    check(SensitiveUiActionPolicy.isSensitiveWindow(bank, false))
    check(SensitiveUiActionPolicy.isSensitiveWindow("COM.IDAMOB.TINKOFF.ANDROID", false))
    check(!SensitiveUiActionPolicy.isSensitiveWindow("com.example.com.idamob.tinkoff.android", false))
    check(!SensitiveUiActionPolicy.isSensitiveWindow(null, false))
    check(SensitiveUiActionPolicy.isSensitiveWindow(null, true))
    for (action in listOf<Action>(Action.Home, Action.Back, Action.OpenApp("Камера"), Action.SetFlashlight(true))) {
        check(!SensitiveUiActionPolicy.blocks(action, bank, true))
    }
    println("SensitiveUiActionPolicyTest PASS: 42 assertions")
}
