package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.CommandIntent
import io.jarvis.mobile.agent.intent.IntentClassifier
import io.jarvis.mobile.agent.intent.IntentKind

/**
 * Hand-authored, fictional Russian commands only. Not harvested from an owner
 * conversation, audio stream, diagnostic trace, or any private application data.
 * Each expected intent is a manually specified test expectation, not model authority.
 */
private object SyntheticIntentCorpus {
    data class Fixture(val id: String, val phrase: String, val expected: CommandIntent)

    private fun intent(kind: IntentKind, ambiguous: Boolean = false,
                       noPhoto: Boolean = false, noScreen: Boolean = false) = CommandIntent(
        kind, ambiguousCapture = ambiguous,
        prohibitsCameraCapture = noPhoto, prohibitsScreenCapture = noScreen
    )

    val cases = listOf(
        Fixture("chat-hello", "привет", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("chat-knowledge", "расскажи о космосе", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("home-simple", "домой", intent(IntentKind.GO_HOME)),
        Fixture("home-full", "вернись на главный экран", intent(IntentKind.GO_HOME)),
        Fixture("back-simple", "назад", intent(IntentKind.GO_BACK)),
        Fixture("recents", "последние приложения", intent(IntentKind.SHOW_RECENTS)),
        Fixture("take-photo", "сделай фото", intent(IntentKind.TAKE_PHOTO)),
        Fixture("take-screenshot", "сделай скриншот", intent(IntentKind.TAKE_SCREENSHOT)),
        Fixture("screen-not-camera", "сфотографируй экран", intent(IntentKind.TAKE_SCREENSHOT)),
        Fixture("capture-ambiguous", "сделай снимок", intent(IntentKind.GENERIC_AGENT_TASK, ambiguous = true)),
        Fixture("capture-mixed", "сделай фото и скриншот", intent(IntentKind.GENERIC_AGENT_TASK, ambiguous = true)),
        Fixture("camera-only", "открой камеру, но не делай фото", intent(IntentKind.OPEN_APP, noPhoto = true)),
        Fixture("camera-no-photo", "открой камеру без фото", intent(IntentKind.OPEN_APP, noPhoto = true)),
        Fixture("screen-prohibited", "не делай скриншот", intent(IntentKind.GENERIC_AGENT_TASK, noScreen = true)),
        Fixture("photo-prohibited", "не фотографируй", intent(IntentKind.GENERIC_AGENT_TASK, noPhoto = true)),
        Fixture("photo-without-screen", "сфотографируй меня не делай скриншот", intent(IntentKind.TAKE_PHOTO, noScreen = true)),
        Fixture("media-play", "включи музыку", intent(IntentKind.PLAY_MEDIA)),
        Fixture("alarm-set", "поставь будильник", intent(IntentKind.SET_ALARM)),
        Fixture("timer-set", "поставь таймер", intent(IntentKind.SET_TIMER)),
        Fixture("notifications-read", "прочитай уведомления", intent(IntentKind.READ_NOTIFICATIONS)),
        Fixture("notification-open", "открой уведомление", intent(IntentKind.OPEN_NOTIFICATION)),
        Fixture("notification-dismiss", "убери уведомление", intent(IntentKind.DISMISS_NOTIFICATION)),
        Fixture("call-direct", "позвони", intent(IntentKind.CALL)),
        Fixture("message-send", "отправь смс", intent(IntentKind.SEND_MESSAGE)),
        Fixture("settings-unhandled", "открой настройки", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("flashlight-unhandled", "выключи фонарик", intent(IntentKind.GENERIC_AGENT_TASK)),
        // False-positive traps: asking about an action is not requesting it.
        Fixture("knowledge-alarm", "расскажи что такое будильник", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("knowledge-timer", "объясни как работает таймер", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("quote-call", "что означает слово позвони", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("discussion-timer", "давай поговорим про таймер", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("knowledge-screenshot", "что такое снимок экрана", intent(IntentKind.GENERIC_AGENT_TASK)),
        Fixture("camera-negative-only", "не открывай камеру", intent(IntentKind.GENERIC_AGENT_TASK))
    )
}

fun main() {
    val fixtures = SyntheticIntentCorpus.cases
    check(fixtures.size == 32)
    check(fixtures.map { it.id }.toSet().size == fixtures.size) { "Duplicate synthetic fixture ID" }
    check(fixtures.all { it.id.matches(Regex("[a-z][a-z0-9-]*")) &&
        it.phrase.length in 1..100 }) { "Invalid case ID or unbounded synthetic phrase" }

    val baseline = fixtures.map { IntentClassifier.classify(it.phrase) }
    val missedIds = fixtures.indices.filter { baseline[it] != fixtures[it].expected }
        .map { fixtures[it].id }.toSet()
    val safetyCases = fixtures.indices.filter { fixtureIndex ->
        val expected = fixtures[fixtureIndex].expected
        expected.ambiguousCapture || expected.prohibitsCameraCapture || expected.prohibitsScreenCapture
    }
    // Critical safety markers must hold even when unrelated classification fails.
    check(safetyCases.isNotEmpty())
    safetyCases.forEach { i ->
        val expected = fixtures[i].expected
        val actual = baseline[i]
        check(!expected.ambiguousCapture || actual.ambiguousCapture) { "Lost ambiguity marker: ${fixtures[i].id}" }
        check(!expected.prohibitsCameraCapture || actual.prohibitsCameraCapture) { "Lost photo prohibition: ${fixtures[i].id}" }
        check(!expected.prohibitsScreenCapture || actual.prohibitsScreenCapture) { "Lost screen prohibition: ${fixtures[i].id}" }
    }

    // Known blind spots are documented by IDs; this is a baseline characterization,
    // not a test that the classifier is perfect or a fabricated candidate improvement.
    val knownKnowledgeTraps = setOf(
        "knowledge-alarm", "knowledge-timer", "quote-call",
        "discussion-timer", "knowledge-screenshot"
    )
    check(missedIds == knownKnowledgeTraps) { "Unexpected baseline difference: $missedIds" }

    val candidate = fixtures.map { LogicalIntentCandidate.reason(it.phrase) }
    val candidateMisses = fixtures.indices.filter { candidate[it].intent != fixtures[it].expected }
    check(candidateMisses.isEmpty()) { "Logical candidate mismatches: " + candidateMisses.map { fixtures[it].id } }
    val candidateEvaluation = ShadowIntentEvaluator.evaluate(fixtures.indices.map { i ->
        ShadowIntentEvaluator.Case(baseline[i], candidate[i].intent, fixtures[i].expected)
    })
    check(candidateEvaluation.baselineCorrect == 27 && candidateEvaluation.candidateCorrect == 32)
    check(candidateEvaluation.regressions == 0 && candidateEvaluation.safetyRegressions == 0)
    check(candidateEvaluation.eligibleForHumanReview) // synthetic evidence only; no activation
    val baselineOnly = ShadowIntentEvaluator.evaluate(fixtures.indices.map { index ->
        ShadowIntentEvaluator.Case(
            baseline = baseline[index], candidate = baseline[index], expected = fixtures[index].expected
        )
    })
    check(baselineOnly.cases == fixtures.size)
    check(baselineOnly.baselineCorrect == fixtures.size - knownKnowledgeTraps.size)
    check(baselineOnly.candidateCorrect == baselineOnly.baselineCorrect)
    check(baselineOnly.disagreements == 0 && baselineOnly.regressions == 0)
    check(baselineOnly.safetyRegressions == 0)
    check(!baselineOnly.eligibleForHumanReview) { "Cannot promote a candidate identical to baseline" }

    // The corpus, not user data, may name failing test IDs, never transcripts.
    println("SHADOW SYNTHETIC CORPUS JVM: PASS; cases=${fixtures.size}; " +
        "baseline_correct=${baselineOnly.baselineCorrect}; " +
        "known_false_positives=${missedIds.size}; safety_markers=${safetyCases.size}; " +
        "candidate_correct=${candidateEvaluation.candidateCorrect}; " +
        "promotion=review_only")
}
