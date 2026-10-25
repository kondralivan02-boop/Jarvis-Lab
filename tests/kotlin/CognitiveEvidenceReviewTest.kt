import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.runtime.CompletionVerifier
import io.jarvis.mobile.agent.runtime.TaskEvidenceLedger as Ledger
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveEvidenceReview as Review
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.diagnostics.VoiceTaskTrace

object CognitiveEvidenceReviewTest {
    private var passed = 0
    private fun case(name: String, action: () -> Unit) {
        try { action(); passed++ } catch (t: Throwable) { throw AssertionError("FAIL: $name", t) }
    }
    private val key = "device.flashlight.enabled"
    private val off = Core.Fact(key, "false")
    private val on = Core.Fact(key, "true")
    private val goal = Core.Goal(setOf(on))
    private val capability = Core.Capability("device.flashlight.set", setOf(off), setOf(on), setOf(key))
    private val task = Review.TaskRef(cognitiveTaskId = 7000, ledgerTaskId = 901, cancellationEpoch = 12)
    private fun now() = System.nanoTime() / 1_000_000L
    private fun world(enabled: Boolean = true, time: Long = now(), source: Core.Source = Core.Source.DEVICE_ADAPTER, epoch: Long = 77L) =
        Core.World(epoch, listOf(Core.Observation(if (enabled) on else off, time, source)))
    private fun receipt(status: Ledger.Status = Ledger.Status.STATE_CONFIRMED,
        route: Ledger.Route = Ledger.Route.LOCAL,
        evidence: VoiceTaskTrace.Evidence = VoiceTaskTrace.Evidence.STATE_CONFIRMED,
        confirmed: Int = 1, unverified: Int = 0, blocked: Int = 0, failed: Int = 0,
        cancelled: Int = 0, total: Int = confirmed + unverified + blocked + failed + cancelled,
        id: Long = 901, updated: Long = now(), duration: Long? = 1) =
        Ledger.Snapshot(id, route, status, evidence, updated, updated - 1, duration,
            actionReceipts = Ledger.ActionReceipts(total, confirmed, unverified, blocked, failed, cancelled))
    private fun review(snapshot: Ledger.Snapshot? = receipt(),
        observed: Core.World? = world(), active: () -> Boolean = { true },
        currentEpoch: Long = 12, binding: Review.TaskRef = task,
        expectedWorldEpoch: Long = 77, clock: Long = now(),
        registry: List<Core.Capability> = listOf(capability), target: Core.Goal = goal) =
        Review.inspect(Review.Input(binding, currentEpoch, clock, snapshot, observed,
            expectedWorldEpoch, target, registry), active)
    private fun expect(expected: Review.Kind, actual: Review.Advisory, reason: Review.Reason? = null) {
        check(actual.kind == expected) { "expected $expected, got $actual" }
        if (reason != null) check(actual.reason == reason) { "expected $reason, got $actual" }
        check(!actual.authorityGranted && !actual.deviceEffectVerified && !actual.taskCompleted)
        if (expected != Review.Kind.GOAL_OBSERVED_CANDIDATE && expected != Review.Kind.NEXT_PLAN_CANDIDATE &&
            expected != Review.Kind.NO_SAFE_PLAN) check(actual.proposal == null)
    }
    @JvmStatic fun main(args: Array<String>) {
        case("fresh confirmed action leads to world-goal candidate, never completion") {
            expect(Review.Kind.GOAL_OBSERVED_CANDIDATE, review(), Review.Reason.GOAL_IN_WORLD)
        }
        case("fresh partial goal proposes next symbolic plan, never dispatch") {
            val a = review(observed = world(enabled = false))
            expect(Review.Kind.NEXT_PLAN_CANDIDATE, a)
            check(a.proposal is Core.Proposal.Plan)
            check((a.proposal as Core.Proposal.Plan).steps.single().capabilityId == capability.id)
        }
        case("without capability no new action is invented") { expect(Review.Kind.NO_SAFE_PLAN, review(observed = world(false), registry = emptyList())) }
        case("forbidden side effects never proposed") {
            expect(Review.Kind.NO_SAFE_PLAN, review(observed = world(false), target = Core.Goal(setOf(on), setOf(key))))
        }
        case("cancelled task stops") { expect(Review.Kind.STOP_CANCELLED, review(receipt(status = Ledger.Status.CANCELLED)), Review.Reason.CANCELLED) }
        case("blocked task stops") { expect(Review.Kind.STOP_BLOCKED, review(receipt(status = Ledger.Status.BLOCKED)), Review.Reason.BLOCKED) }
        case("failed task stops") { expect(Review.Kind.STOP_FAILED, review(receipt(status = Ledger.Status.FAILED)), Review.Reason.FAILED) }
        case("confirmation holds state") { expect(Review.Kind.AWAITING_CONFIRMATION, review(receipt(status = Ledger.Status.WAITING_CONFIRMATION)), Review.Reason.CONFIRMATION_PENDING) }
        case("still running does not replan") { expect(Review.Kind.WAITING, review(receipt(status = Ledger.Status.RUNNING)), Review.Reason.TASK_RUNNING) }
        case("cloud model result is unverified") { expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(status = Ledger.Status.RETURNED_UNVERIFIED)), Review.Reason.UNVERIFIED_RETURN) }
        case("cloud step receipts do not prove complete task") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(route = Ledger.Route.CLOUD)), Review.Reason.PARTIAL_OR_UNVERIFIED_ACTIONS)
        }
        case("mixed verified/unverified receipts are not full completion") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(confirmed = 1, unverified = 1)), Review.Reason.PARTIAL_OR_UNVERIFIED_ACTIONS)
        }
        case("native goal observed without action does not become cognitive action evidence") {
            val noAction = receipt(
                status = Ledger.Status.GOAL_OBSERVED, confirmed = 0, total = 0
            ).copy(meaningOrigin = Ledger.MeaningOrigin.LOCAL_BRAIN)
            expect(Review.Kind.NEEDS_OBSERVATION, review(noAction), Review.Reason.UNVERIFIED_RETURN)
        }
        case("zero-action confirmed label cannot prove anything") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(total = 0, confirmed = 0)), Review.Reason.PARTIAL_OR_UNVERIFIED_ACTIONS)
        }
        case("missing duration cannot count as finished") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(duration = null)), Review.Reason.PARTIAL_OR_UNVERIFIED_ACTIONS)
        }
        case("negative duration cannot count as finished") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(duration = -1)), Review.Reason.PARTIAL_OR_UNVERIFIED_ACTIONS)
        }
        case("misreported evidence cannot prove anything") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(receipt(evidence = VoiceTaskTrace.Evidence.RETURNED_UNVERIFIED)))
        }
        case("missing ledger rejects") { expect(Review.Kind.REJECTED, review(snapshot = null), Review.Reason.MISSING_LEDGER) }
        case("wrong ledger identity rejects") { expect(Review.Kind.REJECTED, review(receipt(id = 123)), Review.Reason.INVALID_LEDGER) }
        case("independent cognitive ID is not assumed to equal voice ID") {
            check(task.cognitiveTaskId != task.ledgerTaskId)
            expect(Review.Kind.GOAL_OBSERVED_CANDIDATE, review())
        }
        case("negative receipt counts reject") { expect(Review.Kind.REJECTED, review(receipt(confirmed = -1, total = -1)), Review.Reason.INVALID_LEDGER) }
        case("inconsistent receipt totals reject") { expect(Review.Kind.REJECTED, review(receipt(total = 2, confirmed = 1)), Review.Reason.INVALID_LEDGER) }
        case("unbounded receipt totals reject") { expect(Review.Kind.REJECTED, review(receipt(total = 5, confirmed = 5)), Review.Reason.INVALID_LEDGER) }
        case("missing world cannot complete") { expect(Review.Kind.NEEDS_OBSERVATION, review(observed = null), Review.Reason.MISSING_WORLD) }
        case("stale world cannot complete") {
            val t = now()
            expect(Review.Kind.NEEDS_OBSERVATION, review(observed = world(time = t - 5001), clock = t), Review.Reason.EXPIRED_OR_UNTRUSTED_WORLD)
        }
        case("future world observation cannot complete") {
            val t = now()
            expect(Review.Kind.NEEDS_OBSERVATION, review(observed = world(time = t + 1), clock = t), Review.Reason.EXPIRED_OR_UNTRUSTED_WORLD)
        }
        case("model-sourced world cannot prove an effect") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(observed = world(source = Core.Source.MEMORY_OR_MODEL)), Review.Reason.EXPIRED_OR_UNTRUSTED_WORLD)
        }
        case("replaced world generation does not continue") {
            expect(Review.Kind.NEEDS_OBSERVATION, review(observed = world(epoch = 78)), Review.Reason.CHANGED_WORLD)
        }
        case("stale cancellation epoch rejects") { expect(Review.Kind.REJECTED, review(currentEpoch = 13), Review.Reason.STALE_EPOCH) }
        case("inactive task rejects") { expect(Review.Kind.REJECTED, review(active = { false }), Review.Reason.STALE_TASK) }
        case("task cancelled after planning discards proposal") {
            var count = 0
            expect(Review.Kind.REJECTED, review(active = { ++count < 3 }), Review.Reason.STALE_TASK)
        }
        case("expired ledger rejects") {
            val t = now()
            expect(Review.Kind.REJECTED, review(receipt(updated = t - 5001), clock = t), Review.Reason.EXPIRED_LEDGER)
        }
        case("future ledger rejects") {
            val t = now()
            expect(Review.Kind.REJECTED, review(receipt(updated = t + 1), clock = t), Review.Reason.EXPIRED_LEDGER)
        }
        case("ledger and world may be exactly within TTL") {
            val t = now()
            expect(Review.Kind.GOAL_OBSERVED_CANDIDATE, review(receipt(updated = t - 5000), observed = world(time = t - 5000), clock = t))
        }
        case("duplicate capability registry is rejected rather than crashing") {
            expect(Review.Kind.REJECTED, review(observed = world(false), registry = listOf(capability, capability)),
                Review.Reason.INVALID_REASONING_INPUT)
        }
        case("contradictory observations are not invented into success") {
            val time = now()
            val observed = Core.World(77, listOf(
                Core.Observation(on, time, Core.Source.DEVICE_ADAPTER),
                Core.Observation(off, time, Core.Source.DEVICE_ADAPTER)))
            expect(Review.Kind.NO_SAFE_PLAN, review(observed = observed))
        }
        case("actual existing ledger with typed confirmation returns only candidate") {
            Ledger.resetForTest()
            Ledger.begin(901)
            Ledger.route(901, Ledger.Route.LOCAL)
            val action = Action.SetFlashlight(true)
            val result = Result.success("Flashlight on confirmed") // fixture, NOT an Android action
            val verified = CompletionVerifier.local(action, result, "Фонарик включён.")
            check(verified.evidence == VoiceTaskTrace.Evidence.STATE_CONFIRMED)
            Ledger.localResult(901, action, result)
            val snapshot = checkNotNull(Ledger.get(901))
            check(snapshot.actionReceipts.stateConfirmed == 1)
            val decision = review(snapshot)
            expect(Review.Kind.GOAL_OBSERVED_CANDIDATE, decision)
        }
        case("actual existing ledger cloud model reply cannot prove completion") {
            Ledger.resetForTest()
            Ledger.begin(901)
            Ledger.route(901, Ledger.Route.CLOUD)
            Ledger.recordActionResult(901, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
            Ledger.modelReturned(901)
            expect(Review.Kind.NEEDS_OBSERVATION, review(Ledger.get(901)), Review.Reason.UNVERIFIED_RETURN)
        }
        case("actual existing ledger STOP wins over late success") {
            Ledger.resetForTest()
            Ledger.begin(901)
            Ledger.cancelled(901)
            Ledger.localResult(901, Action.SetFlashlight(true), Result.success("Flashlight on confirmed"))
            expect(Review.Kind.STOP_CANCELLED, review(Ledger.get(901)))
        }
        println("CognitiveEvidenceReviewTest: $passed PASS, 0 FAIL (host JVM; fake execution only)")
    }
}
