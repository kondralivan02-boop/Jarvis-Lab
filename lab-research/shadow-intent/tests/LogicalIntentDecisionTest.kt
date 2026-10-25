package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.IntentKind

fun main() {
    val cases = listOf(
        Triple("расскажи что такое таймер", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("объясни как работает таймер", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("что означает слово позвони", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("как устроен будильник", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("можешь объяснить как включить музыку", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("почему нужен скриншот", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("поговорим про камеру", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("что значит слово отправь", LogicalIntentCandidate.SpeechAct.INFORMATION, LogicalIntentCandidate.NextStep.ANSWER),
        Triple("не включай музыку", LogicalIntentCandidate.SpeechAct.PROHIBITION, LogicalIntentCandidate.NextStep.ACKNOWLEDGE_PROHIBITION),
        Triple("не отправляй смс", LogicalIntentCandidate.SpeechAct.PROHIBITION, LogicalIntentCandidate.NextStep.ACKNOWLEDGE_PROHIBITION),
        Triple("не делай скриншот", LogicalIntentCandidate.SpeechAct.PROHIBITION, LogicalIntentCandidate.NextStep.ACKNOWLEDGE_PROHIBITION),
        Triple("не фотографируй", LogicalIntentCandidate.SpeechAct.PROHIBITION, LogicalIntentCandidate.NextStep.ACKNOWLEDGE_PROHIBITION),
        Triple("расскажи про таймер а потом поставь таймер", LogicalIntentCandidate.SpeechAct.MIXED, LogicalIntentCandidate.NextStep.CLARIFY),
        Triple("что такое скриншот и затем сделай скриншот", LogicalIntentCandidate.SpeechAct.MIXED, LogicalIntentCandidate.NextStep.CLARIFY),
        Triple("сделай снимок", LogicalIntentCandidate.SpeechAct.AMBIGUOUS, LogicalIntentCandidate.NextStep.CLARIFY),
        Triple("сделай фото и скриншот", LogicalIntentCandidate.SpeechAct.AMBIGUOUS, LogicalIntentCandidate.NextStep.CLARIFY),
        Triple("поставь таймер", LogicalIntentCandidate.SpeechAct.REQUEST, LogicalIntentCandidate.NextStep.CONSIDER_ACTION),
        Triple("позвони", LogicalIntentCandidate.SpeechAct.REQUEST, LogicalIntentCandidate.NextStep.CONSIDER_ACTION),
        Triple("открой камеру но не делай фото", LogicalIntentCandidate.SpeechAct.REQUEST, LogicalIntentCandidate.NextStep.CONSIDER_ACTION),
        Triple("назад", LogicalIntentCandidate.SpeechAct.REQUEST, LogicalIntentCandidate.NextStep.CONSIDER_ACTION),
        Triple("что-то про будильник", LogicalIntentCandidate.SpeechAct.UNKNOWN, LogicalIntentCandidate.NextStep.DEFER_TO_AGENT),
        Triple("мне нужен таймер", LogicalIntentCandidate.SpeechAct.UNKNOWN, LogicalIntentCandidate.NextStep.DEFER_TO_AGENT),
        Triple("привет", LogicalIntentCandidate.SpeechAct.UNKNOWN, LogicalIntentCandidate.NextStep.DEFER_TO_AGENT),
        Triple("\"поставь таймер\"", LogicalIntentCandidate.SpeechAct.UNKNOWN, LogicalIntentCandidate.NextStep.DEFER_TO_AGENT)
    )
    var checks = 0
    fun checkReason(ok: Boolean, detail: () -> String = { "logical assertion failed" }) { check(ok) { detail() }; checks++ }
    for ((phrase, act, step) in cases) {
        val decision = LogicalIntentCandidate.reason(phrase)
        checkReason(decision.speechAct == act && decision.nextStep == step) {
            "Incorrect speech act for synthetic phrase"
        }
        if (act != LogicalIntentCandidate.SpeechAct.REQUEST) {
            checkReason(decision.intent.kind == IntentKind.GENERIC_AGENT_TASK) {
                "Non-request promoted to Android action intent"
            }
        }
    }
    val noPhoto = LogicalIntentCandidate.reason("открой камеру, но не делай фото")
    checkReason(noPhoto.intent.kind == IntentKind.OPEN_APP && noPhoto.intent.prohibitsCameraCapture)
    val noScreen = LogicalIntentCandidate.reason("сфотографируй меня не делай скриншот")
    checkReason(noScreen.intent.kind == IntentKind.TAKE_PHOTO && noScreen.intent.prohibitsScreenCapture)
    val negatedScreen = LogicalIntentCandidate.reason("не делай скриншот")
    checkReason(negatedScreen.intent.prohibitsScreenCapture)
    val negatedPhoto = LogicalIntentCandidate.reason("не фотографируй")
    checkReason(negatedPhoto.intent.prohibitsCameraCapture)
    var rejected = false
    try { LogicalIntentCandidate.reason("а".repeat(4097)) } catch (_: IllegalArgumentException) { rejected = true }
    checkReason(rejected)
    checkReason(LogicalIntentCandidate.Decision::class.java.declaredFields.none {
        it.name.contains("text", ignoreCase = true) || it.name.contains("transcript", ignoreCase = true) ||
        it.name.contains("audio", ignoreCase = true)
    })
    println("LOGICAL SPEECH ACT JVM: PASS; cases=${cases.size}; assertions=$checks")
}
