import android.content.Context
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.voice.*

fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS: $name") }
    val context = Context()
    test("default is Jarvis") { check(VoiceWakeNameStore.displayName(context) == "Джарвис") }
    test("Cyrillic save reaches wake parser") {
        check(VoiceWakeNameStore.save(context, " Рико "))
        check(VoiceWakePhrase.commandAfterWake("Рико, включи фонарик", VoiceWakeNameStore.selectedName(context)) == "включи фонарик")
    }
    test("wake-only and repeated wake") {
        val name = VoiceWakeNameStore.selectedName(context)
        check(VoiceWakePhrase.commandAfterWake("Рико", name) == "")
        check(VoiceWakePhrase.commandWithinWakeWindow("Рико", name) == "")
        check(VoiceWakePhrase.commandWithinWakeWindow("выключи фонарик", name) == "выключи фонарик")
    }
    test("preference survives new Context fixture") {
        check(VoiceWakeNameStore.displayName(Context(context.disk)) == "Рико")
    }
    test("active caller reads changed name without cached matcher") {
        check(VoiceWakeNameStore.save(context, "AI"))
        check(VoiceWakePhrase.commandAfterWake("Рико, фонарик", VoiceWakeNameStore.selectedName(context)) == null)
        check(VoiceWakePhrase.commandAfterWake("AI, фонарик", VoiceWakeNameStore.selectedName(context)) == "фонарик")
    }
    test("custom and bare STOP; not incidental or extended speech") {
        val name = VoiceWakeNameStore.selectedName(context)
        check(VoiceStopPhrases.matches("AI, стоп", name))
        check(VoiceStopPhrases.matches("стоп", name))
        check(!VoiceStopPhrases.matches("AI, стоп музыку", name))
        check(!VoiceStopPhrases.matches("он сказал AI стоп", name))
    }
    test("invalid short/reserved/regex/multiword preserve saved choice") {
        for (invalid in listOf("а", "стоп", "отмена", "A.*", "два слова", "abcdefghijklmnopq"))
            check(!VoiceWakeNameStore.save(context, invalid))
        check(VoiceWakeNameStore.displayName(context) == "AI")
    }
    test("failed commit and failed reset do not report success") {
        context.commitSucceeds = false
        check(!VoiceWakeNameStore.save(context, "Луна"))
        check(!VoiceWakeNameStore.reset(context))
        check(VoiceWakeNameStore.displayName(context) == "AI")
        context.commitSucceeds = true
    }
    test("reset restores original aliases") {
        check(VoiceWakeNameStore.reset(context))
        check(VoiceWakeNameStore.selectedName(context) == null)
        check(VoiceWakePhrase.commandAfterWake("Jarvis, фонарик", VoiceWakeNameStore.selectedName(context)) == "фонарик")
    }
    test("non-Lab ignores stored preference and cannot modify it") {
        check(VoiceWakeNameStore.save(context, "Луна"))
        BuildConfig.APPLICATION_ID = "io.jarvis.mobile"
        val n = context.reads
        check(VoiceWakeNameStore.selectedName(context) == null)
        check(!VoiceWakeNameStore.save(context, "Рико") && !VoiceWakeNameStore.reset(context))
        check(context.reads == n && context.disk["chosen_name"] == "Луна")
    }
    println("WAKE NAME STORE: $passed/10 PASS (Android stubs; device NOT RUN)")
}
