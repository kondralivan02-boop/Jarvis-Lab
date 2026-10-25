package io.jarvis.mobile.agent

import java.util.Locale

object ActionSafetyPolicy {

    /**
     * Re-check the target immediately before Android dispatch. A model may
     * observe a harmless button, then the active screen can change to a shutter.
     * Only a separately approved confirmation path can bypass this check.
     */
    fun canDispatch(action: Action, currentTargetDescriptor: String, cameraCaptureConfirmed: Boolean = false): Boolean =
        cameraCaptureConfirmed || !isCameraCaptureAction(action, currentTargetDescriptor)

    /**
     * Coordinate gestures must fail closed when Accessibility cannot identify
     * the currently selected target. An unknown target cannot be declared safe
     * by a previous screen observation or by a camera confirmation.
     */
    fun canDispatchObservedTap(
        action: Action.Tap,
        currentTargetDescriptor: String,
        cameraCaptureConfirmed: Boolean = false
    ): Boolean = currentTargetDescriptor.isNotBlank() &&
        canDispatch(action, currentTargetDescriptor, cameraCaptureConfirmed)

    fun confirmationText(
        action: Action,
        targetDescriptor: String = "",
        cameraCaptureAuthorized: Boolean = false
    ): String? {
        return when (action) {
            is Action.CallContact ->
                "Позвонить контакту " + action.name

            is Action.CallNumber ->
                "Позвонить по номеру " + action.number

            is Action.DismissNotification ->
                "Удалить уведомление: " + action.query

            is Action.ClickText ->
                clickConfirmation(
                    captureDescriptor(action.text, targetDescriptor),
                    cameraCaptureAuthorized
                )

            is Action.ClickViewId ->
                clickConfirmation(
                    captureDescriptor(action.viewId, targetDescriptor),
                    cameraCaptureAuthorized
                )

            is Action.Tap ->
                if (targetDescriptor.isBlank()) {
                    "Подтвердить нажатие по координатам на нераспознанную область"
                } else {
                    clickConfirmation(targetDescriptor, cameraCaptureAuthorized)
                }

            is Action.Swipe -> {
                val dx = kotlin.math.abs(action.toX - action.fromX)
                val dy = kotlin.math.abs(action.toY - action.fromY)
                if (dx > dy) {
                    "Подтвердить горизонтальный жест по координатам"
                } else {
                    null
                }
            }

            else -> null
        }
    }

    fun isCameraCaptureAction(
        action: Action,
        targetDescriptor: String = ""
    ): Boolean =
        when (action) {
            is Action.ClickText ->
                isCameraCaptureTarget(captureDescriptor(action.text, targetDescriptor))
            is Action.ClickViewId ->
                isCameraCaptureTarget(captureDescriptor(action.viewId, targetDescriptor))
            is Action.Tap -> isCameraCaptureTarget(targetDescriptor)
            else -> false
        }

    private fun captureDescriptor(identifier: String, observed: String): String =
        if (observed.isBlank()) identifier else "$identifier | $observed"

    // An explicit photo request is not the separate confirmation to press
    // the shutter. Keep the parameter for existing callers until the next
    // build-verified API cleanup, but never let it bypass this safety gate.
    @Suppress("UNUSED_PARAMETER")
    private fun clickConfirmation(
        label: String,
        cameraCaptureAuthorized: Boolean
    ): String? {
        if (isCameraCaptureTarget(label)) {
            return "Подтвердить съёмку фотографии"
        }
        return riskyClickDescription(label)
    }

    private fun isCameraCaptureTarget(label: String): Boolean {
        val normalized = label
            .lowercase(Locale.ROOT)
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()

        // Accessibility often exposes only a short button label. Treat a
        // standalone "Фото"/"Photo" label as a possible shutter and require
        // consent even if the model requested the picture explicitly.
        // Segments are separated by the descriptor chain's " | " delimiter;
        // do not match words such as "фотоальбом" or "photography".
        val buttonLabel = normalized.split(" | ").any {
            it == "фото" || it == "photo"
        }
        return buttonLabel || CAMERA_CAPTURE_TERMS.any { normalized.contains(it) }
    }

    private fun riskyClickDescription(label: String): String? {
        val normalized = label
            .lowercase(Locale.ROOT)
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()

        if (normalized.isBlank()) return null

        val risky = RISKY_TERMS.firstOrNull { normalized.contains(it) }
            ?: return null

        return "Подтвердить потенциально необратимое нажатие: " +
            label.take(180) +
            " (" + risky + ")"
    }

    private val RISKY_TERMS = listOf(
        "отправ",
        "send",
        "submit",
        "оплат",
        "pay",
        "payment",
        "купить",
        "покуп",
        "purchase",
        "buy",
        "перевод",
        "transfer",
        "удал",
        "delete",
        "erase",
        "remove account",
        "установ",
        "install",
        "uninstall",
        "подпис",
        "subscribe",
        "заказать",
        "order",
        "опубликов",
        "publish",
        "post"
    )

    private val CAMERA_CAPTURE_TERMS = listOf(
        "camera shutter",
        "shutter",
        "capture",
        "take photo",
        "take picture",
        "снять фото",
        "сделать фото",
        "сфотограф",
        "сним",
        "съём",
        "съем",
        "спуск",
        "затвор"
    )
}
