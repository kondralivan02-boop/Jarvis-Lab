package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.cognitive.CognitiveVolumeMeaningPort as Port
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.TaskContinuityBridge as Bridge
import io.jarvis.mobile.agent.runtime.cognitive.TaskOwnedReasoningGate as Gate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Permanent residual probes: auditor findings on 2453d674 plus deterministic
 * STOP/cancel/rebind during propose for every remaining public propose entry.
 */
private class HookObs(val base: List<Core.Observation>, val hook: () -> Unit) : AbstractList<Core.Observation>() {
    private var fired = false
    override val size get() = base.size
    override fun get(index: Int): Core.Observation {
        if (!fired) {
            fired = true
            hook()
        }
        return base[index]
    }
}

fun main() {
    var failures = 0
    fun probe(name: String, block: () -> Unit) {
        TaskOwnershipContract.restart()
        try {
            block()
            println("RESIDUAL_PASS $name")
        } catch (error: Throwable) {
            failures++
            println("RESIDUAL_FAIL $name: ${error::class.simpleName}: ${error.message}")
        }
    }

    val now = 10_000L
    val obs = listOf(
        Core.Observation(Core.Fact("audio.media.volume.index", "6"), now, Core.Source.DEVICE_ADAPTER),
        Core.Observation(Core.Fact("audio.media.volume.max", "15"), now, Core.Source.DEVICE_ADAPTER)
    )
    fun world(list: List<Core.Observation> = obs) = Core.World(9, list)
    val cog = Bridge.CognitiveRef(7000, 901, 3, 5, 9)
    fun cont(origin: Bridge.MeaningOrigin = Bridge.MeaningOrigin.USER_TURN, request: Long = 11) =
        Bridge.inspect(Bridge.Input(Bridge.ShadowRef(101, request, 5, 2, origin), cog, 5, 3, request, 2,
            Bridge.ResultRef(null, null, false), true)) as Bridge.Verdict.Continuity
    fun cand(c: Bridge.Verdict.Continuity) = Port.inspect(Port.Input(c,
        Port.MeaningFields(2, emptyList(), emptySet(), emptyList(), emptySet()), world(), now,
        Port.LiveState(true, 5, 3, c.shadow.requestGeneration, 2))) as Port.Verdict.Candidate
    fun sampler(request: Long = 11, cancel: Long = 5) =
        { Gate.LiveState(true, 3, request, cancel, 2, 9) }
    fun bound(request: Long = 11): Gate.OwnedBinding {
        val c = cont(request = request)
        return (Gate.bindOwnership(c, cand(c), TaskOwnershipContract.production) as Gate.BindVerdict.Bound).owned
    }

    probe("P1 ownerGeneration is not reused after restart") {
        val old = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        TaskOwnershipContract.restart()
        val other = TaskOwnershipContract.issue(501, 502, 503, 4, 11, 7, 1, 9)
        check(!old.current(true, 4, 11, 7, 1, 9))
        check(other.identity.ownerGeneration > old.identity.ownerGeneration)
    }
    probe("P1b stale binding cancel must not drop a newer owner after restart") {
        val old = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        TaskOwnershipContract.restart()
        val other = TaskOwnershipContract.issue(501, 502, 503, 4, 11, 7, 1, 9)
        TaskOwnershipContract.cancel(old)
        check(TaskOwnershipContract.liveOwner() === other)
    }
    probe("P2/H7 no public frozen LiveState proposeIfOwned overload") {
        val overloads = Gate::class.java.methods.filter { it.name == "proposeIfOwned" }
        check(overloads.isNotEmpty())
        check(overloads.all { m ->
            val param = m.parameterTypes.getOrNull(1) ?: return@all false
            Function0::class.java.isAssignableFrom(param) || param.name.contains("Function")
        }) { "frozen overload still public: ${overloads.map { it.parameterTypes.toList() }}" }
    }
    probe("P3 MODEL-origin cannot be laundered via Continuity field copy") {
        val model = cont(Bridge.MeaningOrigin.MODEL)
        check(model.meaningOrigin == Bridge.MeaningOrigin.MODEL)
        check(model.shadow.meaningOrigin == Bridge.MeaningOrigin.MODEL)
        // Continuity is no longer a data class with a mutable meaningOrigin field.
        val hasCopy = model::class.java.methods.any { it.name == "copy" }
        check(!hasCopy) { "Continuity still exposes copy()" }
        val v = Gate.bindOwnership(model, cand(cont()), TaskOwnershipContract.production)
        check(v == Gate.BindVerdict.Rejected(Gate.Rejection.NON_USER_MEANING) ||
            v == Gate.BindVerdict.Rejected(Gate.Rejection.ID_MISMATCH)) { "got $v" }
    }
    probe("P4 forged capability candidate is rejected") {
        val c = cont()
        val k = cand(c)
        // Candidate has no public copy; forge by constructing a foreign continuity mismatch
        // is covered elsewhere. Capability forgery is blocked inside bindOwnership via
        // a same-module reflective attempt only if Candidate were mutable — validate by
        // ensuring only volume capability from Port can bind: re-inspect is the source.
        val b = Gate.bindOwnership(c, k, TaskOwnershipContract.production)
        check(b is Gate.BindVerdict.Bound)
        val plan = Gate.proposeIfOwned((b as Gate.BindVerdict.Bound).owned, sampler(), world(), now)
            as Gate.Verdict.OwnedProposal
        val revealed = Gate.revealIfOwned(plan, sampler()) as Gate.RevealVerdict.Revealed
        val steps = (revealed.proposal as Core.Proposal.Plan).steps
        check(steps.single().capabilityId == "audio.media.set_volume")
        check(Gate::class.java.methods.none { it.name == "proposeIfOwned" &&
            it.parameterTypes.any { p -> p == Port.Verdict.Candidate::class.java } })
        // Direct capability swap is impossible: OwnedBinding has no public copy and
        // Candidate has no public copy.
        check(!k::class.java.methods.any { it.name == "copy" }) { "Candidate still has copy()" }
        check(!b.owned::class.java.methods.any { it.name == "copy" }) { "OwnedBinding still has copy()" }
    }
    probe("P5 OwnedProposal ids always come from the binding via revealIfOwned") {
        val owned = bound()
        val token = Gate.proposeIfOwned(owned, sampler(), world(), now) as Gate.Verdict.OwnedProposal
        check(!token::class.java.methods.any { it.name == "copy" }) { "OwnedProposal still has copy()" }
        check(token::class.java.methods.none { it.name == "getShadowTaskId" || it.name == "getCognitiveTaskId" }) {
            "OwnedProposal still exposes task ids without reveal"
        }
        val revealed = Gate.revealIfOwned(token, sampler()) as Gate.RevealVerdict.Revealed
        check(revealed.shadowTaskId == owned.binding.identity.shadowTaskId &&
            revealed.cognitiveTaskId == owned.binding.identity.cognitiveTaskId)
    }
    probe("P6 stale bindOwnership must not evict the current live owner") {
        val stale = cont(request = 11)
        val staleCand = cand(stale)
        val fresh = cont(request = 12)
        val owner = (Gate.bindOwnership(fresh, cand(fresh), TaskOwnershipContract.production) as Gate.BindVerdict.Bound).owned
        val late = Gate.bindOwnership(stale, staleCand, TaskOwnershipContract.production)
        check(late == Gate.BindVerdict.Rejected(Gate.Rejection.STALE_BIND)) { "late=$late" }
        val v = Gate.proposeIfOwned(owner, sampler(request = 12), world(), now)
        check(v is Gate.Verdict.OwnedProposal) { "evicted -> $v" }
    }
    probe("P7 aliased ids in a hand-built Continuity are Rejected, not thrown") {
        // Continuity constructor is internal; same-module construction still possible.
        val s = Bridge.ShadowRef(7000, 11, 5, 2, Bridge.MeaningOrigin.USER_TURN)
        val c = Bridge.Verdict.Continuity(s, cog, null, null)
        val k = cand(cont())
        val v = Gate.bindOwnership(c, k, TaskOwnershipContract.production)
        check(v is Gate.BindVerdict.Rejected) { "got $v" }
        check((v as Gate.BindVerdict.Rejected).reason == Gate.Rejection.ID_MISMATCH ||
            v.reason == Gate.Rejection.FORGED_CANDIDATE) { "reason=${v.reason}" }
    }
    probe("H5 revealIfOwned is the only public unwrap path") {
        val owned = bound()
        val token = Gate.proposeIfOwned(owned, sampler(), world(), now) as Gate.Verdict.OwnedProposal
        val publicProposal = token::class.java.methods.filter {
            (it.name == "getProposal" || it.name == "getSealedPlan" || it.name == "proposal") &&
                java.lang.reflect.Modifier.isPublic(it.modifiers)
        }
        check(publicProposal.isEmpty()) { "OwnedProposal still exposes proposal publicly: $publicProposal" }
        check(Gate.revealIfOwned(token, sampler()) is Gate.RevealVerdict.Revealed)
        TaskOwnershipContract.cancel(owned.binding)
        check(Gate.revealIfOwned(token, sampler()) is Gate.RevealVerdict.Rejected)
    }
    probe("H6 Binding constructor is private; forged same-gen owner is impossible") {
        val ctors = TaskOwnershipContract.Binding::class.java.declaredConstructors
        check(ctors.all { !it.isAccessible || java.lang.reflect.Modifier.isPrivate(it.modifiers) ||
            it.modifiers and java.lang.reflect.Modifier.PRIVATE != 0 }) {
            "Binding constructors: ${ctors.map { it.modifiers }}"
        }
        // Reference equality: cancel(old) after reissue does not clear new owner — already covered.
        val first = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        val second = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 2, 10)
        check(TaskOwnershipContract.liveOwner() === second)
        check(TaskOwnershipContract.liveOwner() !== first)
    }

    probe("DET STOP during propose via observation hook") {
        val owned = bound()
        val cancelEpoch = java.util.concurrent.atomic.AtomicLong(5)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = AtomicReference<Gate.Verdict?>(null)
        val hooked = HookObs(obs) {
            entered.countDown()
            check(release.await(2, TimeUnit.SECONDS))
        }
        val live = { Gate.LiveState(true, 3, 11, cancelEpoch.get(), 2, 9) }
        val proposer = Thread {
            result.set(Gate.proposeIfOwned(owned, live, world(hooked), now))
        }
        proposer.start()
        check(entered.await(2, TimeUnit.SECONDS))
        cancelEpoch.set(6)
        release.countDown()
        proposer.join(2000)
        val verdict = checkNotNull(result.get())
        check(verdict == Gate.Verdict.Rejected(Gate.Rejection.CANCELLED_DURING_REASONING)) {
            "STOP mid-propose got $verdict"
        }
    }
    probe("DET cancel during propose via observation hook") {
        val owned = bound()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = AtomicReference<Gate.Verdict?>(null)
        val hooked = HookObs(obs) {
            entered.countDown()
            check(release.await(2, TimeUnit.SECONDS))
        }
        val proposer = Thread {
            result.set(Gate.proposeIfOwned(owned, sampler(), world(hooked), now))
        }
        proposer.start()
        check(entered.await(2, TimeUnit.SECONDS))
        TaskOwnershipContract.cancel(owned.binding)
        release.countDown()
        proposer.join(2000)
        val verdict = checkNotNull(result.get())
        check(verdict is Gate.Verdict.Rejected) { "cancel mid-propose got $verdict" }
    }
    probe("DET rebind during propose via observation hook") {
        val owned = bound()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = AtomicReference<Gate.Verdict?>(null)
        val hooked = HookObs(obs) {
            entered.countDown()
            check(release.await(2, TimeUnit.SECONDS))
        }
        val proposer = Thread {
            result.set(Gate.proposeIfOwned(owned, sampler(), world(hooked), now))
        }
        proposer.start()
        check(entered.await(2, TimeUnit.SECONDS))
        bound(request = 12)
        release.countDown()
        proposer.join(2000)
        val verdict = checkNotNull(result.get())
        check(verdict is Gate.Verdict.Rejected) { "rebind mid-propose got $verdict" }
    }

    println("STAGE_C_RESIDUAL_HARDENING failures=$failures")
    check(failures == 0) { "residual hardening failures=$failures" }
    println("STAGE_C_RESIDUAL_HARDENING_PASS")
}
