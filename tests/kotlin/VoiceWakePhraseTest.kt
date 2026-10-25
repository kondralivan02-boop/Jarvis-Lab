package io.jarvis.mobile.tests

import io.jarvis.mobile.voice.VoiceWakePhrase
import io.jarvis.mobile.voice.VoiceStopPhrases

fun main() {
    val accepted = mapOf(
        "Джарвис, включи фонарик" to "включи фонарик",
        "Дарвис, включи фонарик" to "включи фонарик",
        "дарвис" to "",
        "  джарвис: открой календарь! " to "открой календарь",
        "Jarvis open calendar" to "open calendar",
        "JARVIS, stop!" to "stop",
        "Эй, Джарвис, открой музыку" to "открой музыку",
        "Привет, Джарвис!" to "",
        "привет джарвис" to "",
        "hey Jarvis, play music" to "play music",
        "hello, jarvis. show apps" to "show apps",
        "Джарвис" to "",
        "Джарвис — фонарик" to "фонарик",
        "Джарвис? расскажи погоду" to "расскажи погоду"
    )
    val rejected = listOf(
        "суперджарвис включи фонарик",
        "супердарвис включи фонарик",
        "дарвисов включи фонарик",
        "я сказал дарвис включи фонарик",
        "superjarvis open settings",
        "Джарвисов открой календарь",
        "JarvisAI run command",
        "сейчас произнесу слово Джарвис включи фонарик",
        "слово Джарвис открой календарь",
        "приветики джарвис включи музыку",
        "я сказал привет, Джарвис, включи свет",
        "«Джарвис, сделай фото»",
        "'Jarvis, call a friend'",
        "говорит Джарвис, слушай",
        "открой календарь",
        "",
        "джарвискоманда",
        "эйджарвис включи",
        "hello hey Jarvis open maps"
    )
    accepted.forEach { (utterance, expected) ->
        check(VoiceWakePhrase.commandAfterWake(utterance) == expected) {
            "Accepted wake was parsed incorrectly: $utterance"
        }
    }
    rejected.forEach { utterance ->
        check(VoiceWakePhrase.commandAfterWake(utterance) == null) {
            "Invalid wake incorrectly accepted: $utterance"
        }
    }
    // Only a secondary wake-only transcript may open a follow-up window.
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("дорвис", "Джарвис")) == "Джарвис")
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("не понял", "Дарвис")) == "Дарвис")
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("", "Джарвис")) == "Джарвис")
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("", "Джарвис, включи свет")) == null)
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("", "не понял", "Джарвис")) == "Джарвис")
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("не понял", "Джарвис, включи фонарик")) == null)
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("Джарвис, включи фонарик", "Джарвис")) == null)
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("не понял", "я сказал Джарвис")) == null)
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("не понял", "Джарвис"), "Рико") == null)
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("не понял", "Рико"), "Рико") == "Рико")
    check(VoiceWakePhrase.wakeOnlyAlternative(listOf("не понял", "нет", "нет", "Джарвис")) == null)
    println("WAKE-ONLY ASR FALLBACK JVM: PASS; assertions=11")
    // Regression for the real foreground awaitingCommand branch.
    val followUpWindow = mapOf(
        "Джарвис, выключи фонарик" to "выключи фонарик",
        "Джарвис, погаси фонарик" to "погаси фонарик",
        "Джарвис, два раза включи и выключи фонарик" to "два раза включи и выключи фонарик",
        "Джарвис" to "",
        "Эй, Джарвис!" to "",
        "выключи фонарик" to "выключи фонарик",
        "погаси фонарик" to "погаси фонарик",
        "вернись на главный экран" to "вернись на главный экран"
    )
    followUpWindow.forEach { (utterance, expected) ->
        check(VoiceWakePhrase.commandWithinWakeWindow(utterance) == expected) {
            "Wake window must strip only valid direct address: $utterance"
        }
    }
    // After expiry VoiceForegroundService must instead require a fresh wake.
    check(VoiceWakePhrase.commandAfterWake("выключи фонарик") == null)
    // User-selected name replaces Jarvis without changing the assistant's permissions.
    check(VoiceWakePhrase.validateCustomName(" Рико ") == "Рико")
    check(VoiceWakePhrase.validateCustomName("AI") == "AI")
    check(VoiceWakePhrase.validateCustomName("а") == null)
    check(VoiceWakePhrase.validateCustomName("стоп") == null)
    check(VoiceWakePhrase.validateCustomName("привет") == null)
    check(VoiceWakePhrase.validateCustomName("Рико!") == null)
    check(VoiceWakePhrase.validateCustomName("два слова") == null)
    check(VoiceWakePhrase.commandAfterWake("Рико, включи фонарик", "Рико") == "включи фонарик")
    check(VoiceWakePhrase.commandAfterWake("Эй, Рико!", "Рико") == "")
    check(VoiceWakePhrase.commandAfterWake("Riko open calendar", "Riko") == "open calendar")
    check(VoiceWakePhrase.commandAfterWake("AI, stop", "AI") == "stop")
    check(VoiceWakePhrase.commandAfterWake("Рикошет включи фонарик", "Рико") == null)
    check(VoiceWakePhrase.commandAfterWake("я сказал Рико, включи фонарик", "Рико") == null)
    check(VoiceWakePhrase.commandAfterWake("Джарвис, включи фонарик", "Рико") == null)
    check(VoiceWakePhrase.commandAfterWake("Дарвис, включи фонарик", "Рико") == null)
    check(VoiceWakePhrase.commandAfterWake("Рико, включи фонарик") == null)
    check(VoiceWakePhrase.commandAfterWake("Jarvis open calendar", "Jarvis") == "open calendar")
    check(VoiceWakePhrase.commandWithinWakeWindow("Рико", "Рико") == "")
    check(VoiceWakePhrase.commandWithinWakeWindow("выключи фонарик", "Рико") == "выключи фонарик")
    check(VoiceStopPhrases.matches("Рико, стоп", "Рико"))
    check(VoiceStopPhrases.matches("Рико, отмена", "Рико"))
    check(VoiceStopPhrases.matches("стоп", "Рико"))
    check(!VoiceStopPhrases.matches("Рико, стоп музыку", "Рико"))
    check(!VoiceStopPhrases.matches("слово Рико стоп", "Рико"))
    println("CUSTOM WAKE JVM: PASS; assertions=23")
    // End punctuation must retain the question/command distinction for local routing.
    check(VoiceWakePhrase.commandAfterWake("Джарвис, включи фонарик?") == "включи фонарик?")
    check(VoiceWakePhrase.commandWithinWakeWindow("включи фонарик?") == "включи фонарик?")
    check(VoiceWakePhrase.commandAfterWake("Джарвис, открой настройки?!") == "открой настройки?")
    check(VoiceWakePhrase.commandAfterWake("Джарвис?") == "")
    check(VoiceWakePhrase.commandAfterWake("Джарвис? расскажи погоду") == "расскажи погоду")
    println("VOICE WAKE JVM: PASS; valid=${accepted.size}; invalid=${rejected.size}; window=${followUpWindow.size}")
    // Regression: "Jarvis, cancel" must cancel, not become a new cloud/local command.
    val stopAccepted = listOf(
        "Джарвис, отмена",
        "  джарвис... отмена  ",
        "Стоп, Джарвис",
        "Джарвис, стоп",
        "отмена",
        "cancel",
        "Эй, Джарвис, отмена",
        "Привет, Джарвис, стоп",
        "hey Jarvis, cancel",
        "hello, jarvis. stop",
        "Эй, Джарвис, прекрати"
    )
    val stopRejected = listOf(
        "я сказал отмена",
        "Джарвис, скажи слово стоп",
        "слово стоп произнесено",
        "отмените",
        "джарвис, стоп музыка",
        "эй джарвис стоп музыку",
        "я сказал эй джарвис отмена",
        "hey jarvis cancel my alarm",
        "«Эй, Джарвис, отмена»",
        "superjarvis stop"
    )
    stopAccepted.forEach { utterance ->
        check(VoiceStopPhrases.matches(utterance)) {
            "Stop phrase was not recognized: $utterance"
        }
    }
    stopRejected.forEach { utterance ->
        check(!VoiceStopPhrases.matches(utterance)) {
            "Non-stop phrase incorrectly cancelled work: $utterance"
        }
    }
    println("VOICE STOP JVM: PASS; valid=${stopAccepted.size}; invalid=${stopRejected.size}")
}
