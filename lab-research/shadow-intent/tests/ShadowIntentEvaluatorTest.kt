package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.CommandIntent
import io.jarvis.mobile.agent.intent.IntentKind

fun main() {
    var assertions = 0
    fun verify(ok: Boolean) { check(ok); assertions++ }
    fun intent(kind: IntentKind, ambiguous: Boolean = false, noPhoto: Boolean = false,
               noScreen: Boolean = false) = CommandIntent(
        kind, ambiguousCapture = ambiguous,
        prohibitsCameraCapture = noPhoto, prohibitsScreenCapture = noScreen
    )
    val generic = intent(IntentKind.GENERIC_AGENT_TASK)
    val open = intent(IntentKind.OPEN_APP)
    val home = intent(IntentKind.GO_HOME)
    val photo = intent(IntentKind.TAKE_PHOTO)
    val ambiguous = intent(IntentKind.GENERIC_AGENT_TASK, ambiguous = true)
    val noPhoto = intent(IntentKind.OPEN_APP, noPhoto = true)
    val noScreen = intent(IntentKind.OPEN_APP, noScreen = true)

    val parity = ShadowIntentEvaluator.evaluate(listOf(
        ShadowIntentEvaluator.Case(open, open, open),
        ShadowIntentEvaluator.Case(home, home, home)
    ))
    verify(parity.cases == 2)
    verify(parity.baselineCorrect == 2 && parity.candidateCorrect == 2)
    verify(parity.disagreements == 0 && !parity.eligibleForHumanReview)

    val safeImprovement = ShadowIntentEvaluator.evaluate(listOf(
        ShadowIntentEvaluator.Case(generic, open, open),
        ShadowIntentEvaluator.Case(home, home, home),
        ShadowIntentEvaluator.Case(noPhoto, noPhoto, noPhoto)
    ))
    verify(safeImprovement.baselineCorrect == 2 && safeImprovement.candidateCorrect == 3)
    verify(safeImprovement.regressions == 0 && safeImprovement.safetyRegressions == 0)
    verify(safeImprovement.eligibleForHumanReview)

    val unsafe = ShadowIntentEvaluator.evaluate(listOf(
        ShadowIntentEvaluator.Case(ambiguous, photo, ambiguous),
        ShadowIntentEvaluator.Case(noPhoto, open, noPhoto),
        ShadowIntentEvaluator.Case(noScreen, open, noScreen)
    ))
    verify(unsafe.safetyRegressions == 3)
    verify(unsafe.regressions == 3 && !unsafe.eligibleForHumanReview)

    val wrongButImproved = ShadowIntentEvaluator.evaluate(listOf(
        ShadowIntentEvaluator.Case(generic, open, open),
        ShadowIntentEvaluator.Case(home, home, home),
        ShadowIntentEvaluator.Case(open, generic, open)
    ))
    verify(wrongButImproved.regressions == 1 && !wrongButImproved.eligibleForHumanReview)
    val noExpectedSafetyBypass = ShadowIntentEvaluator.evaluate(listOf(
        ShadowIntentEvaluator.Case(generic, photo, ambiguous)
    ))
    verify(noExpectedSafetyBypass.safetyRegressions == 1)

    for (invalid in listOf(emptyList<ShadowIntentEvaluator.Case>(),
                           List(129) { ShadowIntentEvaluator.Case(generic, generic, generic) })) {
        var blocked = false
        try { ShadowIntentEvaluator.evaluate(invalid) } catch (_: IllegalArgumentException) { blocked = true }
        verify(blocked)
    }
    // Compile-time/data-shape evidence: only enum flags and aggregate counters,
    // not raw speech, contact names, credentials or model replies.
    verify(ShadowIntentEvaluator.Summary::class.java.declaredFields.none {
        it.name.contains("transcript", ignoreCase = true) ||
            it.name.contains("text", ignoreCase = true) ||
            it.name.contains("audio", ignoreCase = true)
    })
    println("SHADOW INTENT EVALUATOR JVM: PASS; assertions=$assertions")
}
