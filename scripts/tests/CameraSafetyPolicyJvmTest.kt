import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.ActionSafetyPolicy

fun main() {
    var passed = 0

    fun test(name: String, condition: () -> Boolean) {
        check(condition()) { "FAIL: $name" }
        passed += 1
        println("PASS: $name")
    }

    val shutterCases: List<Pair<String, Pair<Action, String>>> = listOf(
        "English shutter click" to (Action.ClickText("shutter") to ""),
        "Russian take photo" to (Action.ClickText("Сделать фото") to ""),
        "Russian take snapshot" to (Action.ClickText("Сделать снимок") to ""),
        "camera shutter view id" to (Action.ClickViewId("camera:id/shutter_button") to ""),
        "recognized shutter tap" to (Action.Tap(10f, 20f) to "Camera shutter"),
        "recognized capture tap" to (Action.Tap(10f, 20f) to "capture"),
        "Russian shutter label" to (Action.Tap(10f, 20f) to "затвор"),
        "Russian photo mode label" to (Action.Tap(10f, 20f) to "Съёмка"),
        "Russian alternate spelling" to (Action.Tap(10f, 20f) to "Съемка"),
        "unlabeled Russian photo button" to (Action.ClickText("Фото") to ""),
        "unlabeled English photo button" to (Action.ClickText("Photo") to ""),
        "Russian photo descriptor chain" to (Action.ClickText("Фото") to "Фото | android:id/action_button"),
        "Russian photo view id with label" to (Action.ClickViewId("app:id/button") to "Фото | camera control"),
        "English photo tap descriptor" to (Action.Tap(10f, 20f) to "Photo | camera:id/action_button"),
        "Russian shutter command with benign descriptor" to (Action.ClickText("Фото") to "android.widget.ImageButton"),
        "English shutter command with benign descriptor" to (Action.ClickText("Photo") to "android.widget.ImageButton"),
        "shutter view ID with benign descriptor" to (Action.ClickViewId("camera:id/shutter_button") to "android.widget.ImageButton"),
        "unidentified coordinate tap" to (Action.Tap(10f, 20f) to "")
    )

    for ((name, actionAndTarget) in shutterCases) {
        val (action, target) = actionAndTarget
        for (explicitPhotoRequest in listOf(false, true)) {
            test("$name (explicit photo request=$explicitPhotoRequest)") {
                val prompt = ActionSafetyPolicy.confirmationText(
                    action = action,
                    targetDescriptor = target,
                    cameraCaptureAuthorized = explicitPhotoRequest
                )
                if (name == "unidentified coordinate tap") {
                    !prompt.isNullOrBlank()
                } else {
                    prompt == "Подтвердить съёмку фотографии"
                }
            }
        }
    }

    test("fresh shutter observation overrides benign preliminary tap target") {
        val tap = Action.Tap(10f, 20f)
        ActionSafetyPolicy.canDispatch(tap, "Настройки", cameraCaptureConfirmed = false) &&
            !ActionSafetyPolicy.canDispatch(tap, "Фото", cameraCaptureConfirmed = false)
    }
    test("fresh shutter observation blocks text click after benign preflight") {
        val click = Action.ClickText("Продолжить")
        ActionSafetyPolicy.canDispatch(click, "Открыть меню", cameraCaptureConfirmed = false) &&
            !ActionSafetyPolicy.canDispatch(click, "Фото | android.widget.ImageButton", cameraCaptureConfirmed = false)
    }
    test("fresh shutter observation blocks view ID click after benign preflight") {
        val click = Action.ClickViewId("app:id/action_button")
        ActionSafetyPolicy.canDispatch(click, "Открыть меню", cameraCaptureConfirmed = false) &&
            !ActionSafetyPolicy.canDispatch(click, "Camera shutter | android.widget.ImageButton", cameraCaptureConfirmed = false)
    }
    test("generic confirmation does not authorize shutter on text click") {
        !ActionSafetyPolicy.canDispatch(
            Action.ClickText("Продолжить"), "Фото", cameraCaptureConfirmed = false
        )
    }
    test("shutter-specific confirmation allows intended selected text click") {
        ActionSafetyPolicy.canDispatch(
            Action.ClickText("Фото"), "Фото", cameraCaptureConfirmed = true
        )
    }
    test("stale harmless target becoming shutter is blocked at dispatch") {
        !ActionSafetyPolicy.canDispatch(Action.Tap(10f, 20f), "Фото", cameraCaptureConfirmed = false)
    }
    test("unconfirmed shutter text is blocked at dispatch") {
        !ActionSafetyPolicy.canDispatch(Action.ClickText("Photo"), "android.widget.ImageButton")
    }
    test("unconfirmed shutter view ID is blocked at dispatch") {
        !ActionSafetyPolicy.canDispatch(Action.ClickViewId("camera:id/shutter_button"), "")
    }
    test("confirmed shutter can be dispatched") {
        ActionSafetyPolicy.canDispatch(Action.Tap(10f, 20f), "Фото", cameraCaptureConfirmed = true)
    }
    test("benign target remains executable without camera confirmation") {
        ActionSafetyPolicy.canDispatch(Action.Tap(10f, 20f), "Настройки", cameraCaptureConfirmed = false)
    }
    test("unlabeled tap still requires regular coordinate confirmation") {
        !ActionSafetyPolicy.confirmationText(Action.Tap(10f, 20f), "").isNullOrBlank()
    }

    test("photo gallery compound label is not mistaken for a shutter") {
        ActionSafetyPolicy.confirmationText(Action.ClickText("Фотоальбом")) == null
    }
    test("photo library longer English label stays navigable") {
        ActionSafetyPolicy.confirmationText(Action.ClickText("Photography gallery")) == null
    }

    test("capture detection does not rely exclusively on descriptor") {
        ActionSafetyPolicy.isCameraCaptureAction(
            Action.ClickText("Фото"), "android.widget.ImageButton"
        )
    }
    test("standalone photo label is classified even without descriptor") {
        ActionSafetyPolicy.isCameraCaptureAction(Action.ClickText("Фото"))
    }
    test("standalone English photo label is classified without descriptor") {
        ActionSafetyPolicy.isCameraCaptureAction(Action.ClickText("Photo"))
    }
    test("camera view ID remains capture when observed text is generic") {
        ActionSafetyPolicy.isCameraCaptureAction(
            Action.ClickViewId("camera:id/shutter_button"), "android.widget.ImageButton"
        )
    }
    test("shutter view ID is detected without description") {
        ActionSafetyPolicy.isCameraCaptureAction(
            Action.ClickViewId("camera:id/shutter_button")
        )
    }
    test("benign click with unrelated descriptor stays safe") {
        ActionSafetyPolicy.confirmationText(
            Action.ClickText("Настройки"), "android.widget.Button"
        ) == null
    }
    test("benign click does not require confirmation") {
        ActionSafetyPolicy.confirmationText(Action.ClickText("Открыть настройки")) == null
    }
    test("call still requires confirmation") {
        !ActionSafetyPolicy.confirmationText(Action.CallContact("Тест")).isNullOrBlank()
    }
    test("risky payment still requires confirmation") {
        !ActionSafetyPolicy.confirmationText(Action.ClickText("Оплатить")).isNullOrBlank()
    }
    test("observed payment label on generic text still requires confirmation") {
        !ActionSafetyPolicy.confirmationText(Action.ClickText("Продолжить"), "Оплатить").isNullOrBlank()
    }
    test("observed deletion label on generic view ID still requires confirmation") {
        !ActionSafetyPolicy.confirmationText(Action.ClickViewId("app:id/button"), "Удалить").isNullOrBlank()
    }
    test("recognized camera label classified as shutter") {
        ActionSafetyPolicy.isCameraCaptureAction(
            Action.Tap(10f, 20f), "Съёмка"
        )
    }

    println("CAMERA SAFETY JVM: $passed PASS")
}
