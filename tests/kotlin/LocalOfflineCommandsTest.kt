import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.LocalCommandRouter
import io.jarvis.mobile.voice.VoiceWakePhrase

fun main() {
    var passed = 0
    val accepted = mapOf(
        "настройки" to Action.OpenApp("Настройки"),
        "открой настройки" to Action.OpenApp("Настройки"),
        "зайди в настройки" to Action.OpenApp("Настройки"),
        "открой настройки телефона" to Action.OpenApp("Настройки"),
        "настройки подключения" to Action.InternetSettings,
        "открой настройки подключения" to Action.InternetSettings,
        "зайди в настройки подключения" to Action.InternetSettings,
        "настройки интернета" to Action.InternetSettings,
        "открой настройки интернета" to Action.InternetSettings,
        "открой настройки сети" to Action.InternetSettings,
        "открой настройки блютуз" to Action.BluetoothSettings,
        "открой настройки Bluetooth" to Action.BluetoothSettings,
        "настройки экрана" to Action.DisplaySettings,
        "открой настройки экрана" to Action.DisplaySettings,
        "настройки звука" to Action.SoundSettings,
        "открой настройки звука" to Action.SoundSettings,
        "включи фонарик" to Action.SetFlashlight(true),
        "выключи фонарик" to Action.SetFlashlight(false)
    )
    for ((phrase, action) in accepted) {
        check(LocalCommandRouter.match(phrase)?.action == action) { "Missing local route: $phrase" }
        passed++
    }
    // Deliberately not a fast-path dictionary entry: use reviewed model/Cognitive Core.
    check(LocalCommandRouter.match("потуши фонарик") == null)
    passed++
    for (phrase in listOf(
        "дади в настройки", "выключи интернет", "включи блютуз",
        "зайди в настройки и удали аккаунт",
        "выключи фонарик и включи фонарик",
        "настройки подключения и вернись обратно",
        "открой приложение настройки и нажми удалить",
        "погода", "позвони другу", ""
    )) {
        check(LocalCommandRouter.match(phrase) == null) { "Unsafe local route: $phrase" }
        passed++
    }
    val afterWake = checkNotNull(VoiceWakePhrase.commandAfterWake("Джарвис, открой настройки подключения"))
    check(afterWake == "открой настройки подключения")
    check(LocalCommandRouter.match(afterWake)?.action == Action.InternetSettings)
    passed++
    check(VoiceWakePhrase.commandAfterWake("сейчас слово Джарвис открой настройки") == null)
    passed++
    // A question must never be silently converted into an Android action.
    // Wake stripping and local routing must preserve that distinction.
    for (command in listOf("включи фонарик", "выключи фонарик", "открой настройки",
        "домой", "вернись назад", "покажи уведомления")) {
        for (suffix in listOf("?", "?!", " ?", "??", "？")) {
            check(LocalCommandRouter.match(command + suffix) == null) {
                "Question interpreted as a local command: $command$suffix"
            }
            val afterWakeQuestion = checkNotNull(
                VoiceWakePhrase.commandAfterWake("Джарвис, $command$suffix"))
            check(LocalCommandRouter.match(afterWakeQuestion) == null) {
                "Wake-question interpreted as local action: $command$suffix"
            }
            passed += 2
        }
    }
    check(LocalCommandRouter.match("включи фонарик!")?.action == Action.SetFlashlight(true))
    passed++
    println("LOCAL OFFLINE ROUTING: PASS $passed")
}
