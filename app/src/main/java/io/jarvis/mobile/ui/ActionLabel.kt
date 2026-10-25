package io.jarvis.mobile.ui

import io.jarvis.mobile.agent.Action

/** User-facing names of the actual dispatched action; no planner guesses. */
object ActionLabel {
    fun describe(action: Action): String = when (action) {
        is Action.OpenApp -> "Открытие ${action.appName.take(80)}"
        Action.Home -> "Главный экран"
        Action.Back -> "Назад"
        Action.Recents -> "Недавние приложения"
        Action.Notifications -> "Открытие уведомлений"
        Action.ReadNotifications -> "Чтение уведомлений"
        is Action.OpenNotification -> "Открытие уведомления"
        is Action.DismissNotification -> "Удаление уведомления"
        Action.NotificationAccessSettings -> "Доступ к уведомлениям"
        Action.QuickSettings -> "Быстрые настройки"
        Action.LockScreen -> "Блокировка экрана"
        Action.PowerDialog -> "Меню питания"
        Action.SystemScreenshot -> "Снимок экрана"
        Action.InternetSettings -> "Настройки интернета"
        Action.BluetoothSettings -> "Настройки Bluetooth"
        Action.DisplaySettings -> "Настройки экрана"
        Action.SoundSettings -> "Настройки звука"
        is Action.Tap -> "Касание экрана"
        is Action.Swipe -> "Жест прокрутки"
        is Action.ClickText -> "Нажатие «${action.text.take(80)}»"
        is Action.ClickViewId -> "Нажатие элемента"
        is Action.TypeText, is Action.TypeViewId -> "Ввод текста"
        Action.ScrollForward -> "Прокрутка вперёд"
        Action.ScrollBackward -> "Прокрутка назад"
        Action.ReadClipboard -> "Чтение буфера обмена"
        is Action.SetClipboard -> "Запись в буфер обмена"
        is Action.SetVolume -> "Громкость ${action.percent}%"
        is Action.SetFlashlight -> if (action.enabled) "Включение фонарика" else "Выключение фонарика"
        is Action.SetAlarm -> "Создание будильника"
        is Action.SetTimer -> "Запуск таймера"
        Action.ShowAlarms -> "Открытие будильников"
        Action.ShowTimers -> "Открытие таймеров"
        Action.OpenCalendar -> "Открытие календаря"
        is Action.CreateCalendarEvent -> "Создание события"
        is Action.MediaPlayApp -> "Музыка в ${action.appName.take(80)}"
        Action.MediaPlayPause -> "Воспроизведение / пауза"
        Action.MediaNext -> "Следующий трек"
        Action.MediaPrevious -> "Предыдущий трек"
        is Action.ComposeSmsContact, is Action.ComposeSmsNumber -> "Подготовка SMS"
        is Action.CallContact, is Action.CallNumber -> "Звонок"
    }
}
