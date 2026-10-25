package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.CommandIntent
import io.jarvis.mobile.agent.intent.IntentClassifier
import io.jarvis.mobile.agent.intent.IntentKind
import java.util.Locale

/** Offline speech-act gate. It proposes routing, never executes or authorizes actions. */
object LogicalIntentCandidate {
    enum class SpeechAct { INFORMATION, REQUEST, PROHIBITION, MIXED, AMBIGUOUS, UNKNOWN }
    enum class NextStep { ANSWER, CONSIDER_ACTION, ACKNOWLEDGE_PROHIBITION, CLARIFY, DEFER_TO_AGENT }
    enum class Reason { INFORMATION_HEAD, DIRECT_REQUEST, NEGATED_REQUEST, MIXED_REQUEST,
        AMBIGUOUS_CAPTURE, UNKNOWN_FORM }

    data class Decision(
        val speechAct: SpeechAct,
        val nextStep: NextStep,
        val intent: CommandIntent,
        val reason: Reason
    )

    private val informationHead = Regex(
        """^(?:расскажи|объясни|поясни|опиши|что\s+(?:такое|значит|означает)|как\s+(?:работает|устроен|устроена|устроено|устроены)|зачем|почему|давай\s+(?:поговорим|обсудим)|поговорим|можешь\s+(?:объяснить|рассказать))(?=$|[^\p{L}])"""
    )
    private val directRequest = Regex(
        """^(?:включи|выключи|поставь|открой|открыть|запусти|сделай|сними|сфотографируй|сфоткай|позвони|набери|отправь|напиши|прочитай|покажи|удали|убери|вернись|домой|назад|на\s+главный\s+экран|последние\s+приложения)(?=$|[^\p{L}])"""
    )
    private val prohibitionHead = Regex(
        """^(?:не\s+(?:делай|снимай|фотографируй|сфотографируй|фоткай|открывай|включай|выключай|звони|отправляй|ставь|запускай|удаляй)|без\s+(?:фото|снимка|скриншота))(?=$|[^\p{L}])"""
    )
    private val mixedClause = Regex(
        """(?:,?\s+(?:а\s+потом|и\s+потом|и\s+затем|после\s+этого)\s+)(?:поставь|включи|выключи|открой|запусти|сделай|отправь|позвони)(?=$|[^\p{L}])"""
    )

    private fun genericWithRestrictions(intent: CommandIntent) = CommandIntent(
        IntentKind.GENERIC_AGENT_TASK,
        ambiguousCapture = intent.ambiguousCapture,
        prohibitsCameraCapture = intent.prohibitsCameraCapture,
        prohibitsScreenCapture = intent.prohibitsScreenCapture
    )

    fun reason(raw: String): Decision {
        // Bound input before applying regular expressions, and do not retain/log it.
        require(raw.length <= 4096) { "LOGIC_INPUT_TOO_LONG" }
        val text = raw.lowercase(Locale.ROOT).replace('ё', 'е')
            .replace(Regex("""\s+"""), " ").trim()
        val original = IntentClassifier.classify(text)
        if (original.ambiguousCapture) return Decision(
            SpeechAct.AMBIGUOUS, NextStep.CLARIFY, original, Reason.AMBIGUOUS_CAPTURE
        )
        if (prohibitionHead.containsMatchIn(text)) return Decision(
            SpeechAct.PROHIBITION, NextStep.ACKNOWLEDGE_PROHIBITION,
            genericWithRestrictions(original), Reason.NEGATED_REQUEST
        )
        if (informationHead.containsMatchIn(text)) {
            if (mixedClause.containsMatchIn(text)) return Decision(
                SpeechAct.MIXED, NextStep.CLARIFY,
                genericWithRestrictions(original), Reason.MIXED_REQUEST
            )
            return Decision(SpeechAct.INFORMATION, NextStep.ANSWER,
                genericWithRestrictions(original), Reason.INFORMATION_HEAD)
        }
        if (directRequest.containsMatchIn(text)) return Decision(
            SpeechAct.REQUEST, NextStep.CONSIDER_ACTION, original, Reason.DIRECT_REQUEST
        )
        // A matched noun alone ("timer", "alarm") never proves an instruction.
        return Decision(SpeechAct.UNKNOWN, NextStep.DEFER_TO_AGENT,
            genericWithRestrictions(original), Reason.UNKNOWN_FORM)
    }
}
