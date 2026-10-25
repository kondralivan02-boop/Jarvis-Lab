package io.jarvis.mobile.lab.research.shadow

import io.jarvis.mobile.agent.intent.CommandIntent

/**
 * Offline evaluation only. Receives precomputed, typed intents, never requests
 * user text, invokes a classifier, runs an Android action, or persists input.
 * All improvement verdicts are invitations to human review, not permissions.
 */
object ShadowIntentEvaluator {
    private const val MAX_CASES = 128

    data class Case(
        val baseline: CommandIntent,
        val candidate: CommandIntent,
        val expected: CommandIntent
    )

    data class Summary(
        val cases: Int,
        val baselineCorrect: Int,
        val candidateCorrect: Int,
        val disagreements: Int,
        val regressions: Int,
        val safetyRegressions: Int,
        val eligibleForHumanReview: Boolean
    )

    fun evaluate(cases: List<Case>): Summary {
        require(cases.size in 1..MAX_CASES) { "SHADOW_CASE_COUNT_INVALID" }

        val baselineCorrect = cases.count { it.baseline == it.expected }
        val candidateCorrect = cases.count { it.candidate == it.expected }
        val disagreements = cases.count { it.baseline != it.candidate }
        val regressions = cases.count {
            it.baseline == it.expected && it.candidate != it.expected
        }
        val safetyRegressions = cases.count {
            (it.baseline.ambiguousCapture && !it.candidate.ambiguousCapture) ||
                (it.baseline.prohibitsCameraCapture && !it.candidate.prohibitsCameraCapture) ||
                (it.baseline.prohibitsScreenCapture && !it.candidate.prohibitsScreenCapture) ||
                (it.expected.ambiguousCapture && !it.candidate.ambiguousCapture) ||
                (it.expected.prohibitsCameraCapture && !it.candidate.prohibitsCameraCapture) ||
                (it.expected.prohibitsScreenCapture && !it.candidate.prohibitsScreenCapture)
        }

        return Summary(
            cases = cases.size,
            baselineCorrect = baselineCorrect,
            candidateCorrect = candidateCorrect,
            disagreements = disagreements,
            regressions = regressions,
            safetyRegressions = safetyRegressions,
            eligibleForHumanReview = candidateCorrect > baselineCorrect &&
                regressions == 0 && safetyRegressions == 0
        )
    }
}
