package io.jarvis.mobile.agent

import java.util.Locale

object LocalCommandRouter {
    data class Match(
        val action: Action,
        val successReply: String,
        val cognitiveGeneration: Long? = null
    )

    fun match(raw: String): Match? {
        // A question is not permission to execute an Android action.
        if ('?' in raw || '？' in raw) return null
        val command = normalize(raw)

        return when (command) {
            "включи фонарик",
            "фонарик включи",
            "зажги фонарик" ->
                Match(
                    action = Action.SetFlashlight(true),
                    successReply = "Фонарик включён."
                )

            "выключи фонарик",
            "фонарик выключи",
            "погаси фонарик" ->
                Match(
                    action = Action.SetFlashlight(false),
                    successReply = "Фонарик выключен."
                )

            "домой",
            "на главный экран",
            "вернись на главный экран",
            "открой главный экран" ->
                Match(
                    action = Action.Home,
                    successReply = "Главный экран открыт."
                )

            "назад",
            "вернись назад" ->
                Match(
                    action = Action.Back,
                    successReply = "Вернулся назад."
                )

            "последние приложения",
            "открой последние приложения",
            "покажи последние приложения" ->
                Match(
                    action = Action.Recents,
                    successReply = "Последние приложения открыты."
                )

            "покажи уведомления",
            "покажи мои уведомления",
            "открой уведомления",
            "открой панель уведомлений" ->
                Match(
                    action = Action.Notifications,
                    successReply = "Уведомления открыты."
                )

            "настройки",
            "открой настройки",
            "зайди в настройки",
            "открой настройки телефона" ->
                Match(Action.OpenApp("Настройки"), "Запрос на открытие настроек отправлен.")

            "настройки подключения",
            "открой настройки подключения",
            "зайди в настройки подключения",
            "настройки интернета",
            "открой настройки интернета",
            "открой настройки сети" ->
                Match(Action.InternetSettings, "Запрос на открытие настроек интернета отправлен.")

            "настройки блютуз",
            "открой настройки блютуз",
            "открой настройки bluetooth" ->
                Match(Action.BluetoothSettings, "Запрос на открытие Bluetooth отправлен.")

            "настройки экрана",
            "открой настройки экрана" ->
                Match(Action.DisplaySettings, "Запрос на открытие настроек экрана отправлен.")

            "настройки звука",
            "открой настройки звука" ->
                Match(Action.SoundSettings, "Запрос на открытие настроек звука отправлен.")

            else -> null
        }
    }

    private fun normalize(raw: String): String =
        raw
            .lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(Regex("[!?.,:;]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
