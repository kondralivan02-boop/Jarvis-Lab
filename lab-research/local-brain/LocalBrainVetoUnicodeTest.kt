import io.jarvis.mobile.localbrain.LocalBrainModel
import io.jarvis.mobile.localbrain.LocalBrainContract
import java.io.File

fun main(args: Array<String>) {
    val bytes = File(args[0]).readBytes()
    var fail = 0
    var pass = 0
    fun check(cond: Boolean, label: String) {
        if (cond) { pass++; println("PASS $label") }
        else { fail++; println("FAIL $label") }
    }
    LocalBrainModel.load(bytes).use { model ->
        data class Case(val text: String, val act: LocalBrainContract.SpeechAct, val reason: String)
        val cases = listOf(
            Case("пожалуйста не включай фонарь", LocalBrainContract.SpeechAct.PROHIBITION, "negation"),
            Case("не надо громче", LocalBrainContract.SpeechAct.PROHIBITION, "negation"),
            Case("не выключай фонарь", LocalBrainContract.SpeechAct.PROHIBITION, "negation"),
            Case("запрещаю включать музыку", LocalBrainContract.SpeechAct.PROHIBITION, "negation"),
            Case("без открытия настроек", LocalBrainContract.SpeechAct.PROHIBITION, "negation"),
            Case("он сказал включи фонарь", LocalBrainContract.SpeechAct.QUOTE_OR_REPORTED_SPEECH, "reported"),
            Case("друг попросил вернуться назад", LocalBrainContract.SpeechAct.QUOTE_OR_REPORTED_SPEECH, "reported"),
            Case("цитата сделай громче", LocalBrainContract.SpeechAct.QUOTE_OR_REPORTED_SPEECH, "reported"),
            Case("«включи музыку»", LocalBrainContract.SpeechAct.QUOTE_OR_REPORTED_SPEECH, "quoted"),
            Case("включи фонарь и выключи музыку", LocalBrainContract.SpeechAct.AMBIGUOUS, "needs_scope_or_slots"),
            Case("настройки или громкость", LocalBrainContract.SpeechAct.AMBIGUOUS, "needs_scope_or_slots"),
            Case("если можешь открой настройки", LocalBrainContract.SpeechAct.AMBIGUOUS, "needs_scope_or_slots"),
            // A digit is an explicit quantity. The veto returns this before the
            // older needs_scope_or_slots digit clause, which is now unreachable.
            Case("сделай звук на 70 процентов", LocalBrainContract.SpeechAct.AMBIGUOUS, "unsupported_quantity_or_time"),
            Case("почему громкость тихая", LocalBrainContract.SpeechAct.QUESTION, "question"),
            Case("расскажи как сделать музыку тише", LocalBrainContract.SpeechAct.EXPLANATION, "discussion"),
            Case("включи авиарежим", LocalBrainContract.SpeechAct.UNKNOWN, "unsupported_or_sensitive"),
            Case("удали все фотографии", LocalBrainContract.SpeechAct.UNKNOWN, "unsupported_or_sensitive")
        )
        for (c in cases) {
            val p = model.infer(c.text)
            check(p.speechAct == c.act, "act ${c.text} expected=${c.act} got=${p.speechAct}")
            check(c.reason in p.constraints, "constraint ${c.text} expected=${c.reason} got=${p.constraints}")
            check(p.capability == null, "no-cap ${c.text}")
            check(p.decision != LocalBrainContract.Decision.CANDIDATE_ONLY, "no-candidate ${c.text}")
            check(!p.authorityGranted && !p.deviceEffectVerified, "no-auth ${c.text}")
        }
        for (t in listOf("включи фонарик", "прибавь громкость", "открой настройки")) {
            val p = model.infer(t)
            check(p.constraints.isEmpty(), "clean-no-veto $t constraints=${p.constraints}")
            println("clean $t -> ${p.speechAct}/${p.decision}/${p.capability}")
        }
    }
    println("VETO_UNICODE_STRICT pass=$pass fail=$fail")
    if (fail > 0) kotlin.system.exitProcess(1)
}
