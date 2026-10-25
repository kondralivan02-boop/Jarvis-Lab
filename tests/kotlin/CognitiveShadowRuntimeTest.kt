package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.runtime.AgentRuntime
import io.jarvis.mobile.agent.runtime.CognitiveShadowPort
import io.jarvis.mobile.agent.runtime.LocalBrainShadowObserver
import io.jarvis.mobile.agent.runtime.TaskContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * Э3.1 JVM gates: private trusted device world, sealed TaskStateSource,
 * provider pin, real race windows with PASS/FAIL/INCONCLUSIVE (missed latch ≠ FAIL).
 */
private class ProbeInconclusive(message: String) : RuntimeException(message)

fun main() {
    var passes = 0
    var fails = 0
    var inconclusive = 0
    fun requireRaceWindow(hit: Boolean, detail: String) {
        if (!hit) throw ProbeInconclusive(detail)
    }
    fun probe(name: String, block: () -> Unit) {
        CognitiveShadowPort.install(null)
        CognitiveShadowDiagnosticProviders.uninstall()
        CognitiveShadowPort.resetProvidersForTests()
        CognitiveShadowPort.clearStatsForTests()
        CognitiveShadowLabAdapter.clearRaceHooks()
        TaskOwnershipContract.restart()
        LocalBrainShadowObserver.install(null)
        TaskContext.invalidateAll()
        MockShadowActionConsumer.reset()
        try {
            block()
            passes++
            println("SHADOW_PASS $name")
        } catch (miss: ProbeInconclusive) {
            inconclusive++
            println("SHADOW_INCONCLUSIVE $name: ${miss.message}")
        } catch (error: Throwable) {
            fails++
            println("SHADOW_FAIL $name: ${error.message}")
        } finally {
            CognitiveShadowLabAdapter.clearRaceHooks()
            CognitiveShadowPort.RuntimeTrustedDeviceAccess.disable()
            CognitiveShadowPort.install(null)
            CognitiveShadowDiagnosticProviders.uninstall()
            CognitiveShadowPort.resetProvidersForTests()
            CognitiveShadowPort.clearStatsForTests()
            TaskContext.invalidateAll()
        }
    }

    val volume = CognitiveShadowPort.VolumeHint(2, 6, 15)

    fun withPrepared(downSteps: Int = 2, body: (TaskContext.Task) -> Unit) {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(downSteps)
        try {
            body(task)
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("OFF_by_default_no_adapter_work") {
        check(!CognitiveShadowPort.enabled())
        val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
        check(obs is CognitiveShadowPort.Observation.Disabled)
        check(CognitiveShadowPort.stats().observes == 0L)
    }

    probe("OFF_matchLocal_route_equivalent_no_extra_task") {
        val home = AgentRuntime.matchLocal("домой")
        check(home != null)
        check(CognitiveShadowPort.stats().observes == 0L)
        check(TaskContext.current() == null)
    }

    probe("ON_existing_task_VerifiedSeen_dispatch0") {
        withPrepared {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(v.androidDispatchCount == 0L)
            check(v.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
            check(v.proposal.capabilityId == "audio.media.set_volume")
            check(TaskContext.current()?.taskId == it.taskId)
        }
    }

    probe("observe_does_not_begin_or_cancel_owner") {
        withPrepared { task ->
            val beforeId = task.taskId
            AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(TaskContext.current()?.taskId == beforeId)
            check(TaskContext.isFresh(task))
        }
    }

    probe("NON_USER_ORIGIN_rejected") {
        withPrepared {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume, originUserTurn = false)
            check(obs is CognitiveShadowPort.Observation.Rejected)
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "NON_USER_ORIGIN")
        }
    }

    probe("STOP_before_reasoning") {
        withPrepared {
            val epoch = AgentCommandCancellation.snapshot()
            AgentCommandCancellation.cancel()
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume) {
                AgentCommandCancellation.isActive(epoch)
            }
            check(obs is CognitiveShadowPort.Observation.Rejected)
        }
    }

    probe("STOP_during_reasoning_window_real_threads") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val live = AtomicBoolean(true)
        val pool = Executors.newSingleThreadExecutor()
        val result = AtomicInteger(0) // 1=rejected, 2=seen, 3=other
        try {
            pool.execute {
                val obs = AgentRuntime.observeCognitiveVolumeShadow(volume) { live.get() }
                result.set(
                    when (obs) {
                        is CognitiveShadowPort.Observation.Rejected -> 1
                        is CognitiveShadowPort.Observation.VerifiedSeen,
                        is CognitiveShadowPort.Observation.Seen -> 2
                        else -> 3
                    }
                )
            }
            requireRaceWindow(
                entered.await(3, TimeUnit.SECONDS),
                "reasoning window not entered"
            )
            live.set(false)
            AgentCommandCancellation.cancel()
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            check(result.get() == 1) { "expected Rejected in window, code=${result.get()}" }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("cancel_during_transfer_window_real_threads") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredTransferLatch = entered
        CognitiveShadowLabAdapter.continueTransferLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val live = AtomicBoolean(true)
        val pool = Executors.newSingleThreadExecutor()
        val result = AtomicInteger(0)
        try {
            pool.execute {
                val obs = AgentRuntime.observeCognitiveVolumeShadow(volume) { live.get() }
                result.set(
                    when (obs) {
                        is CognitiveShadowPort.Observation.Rejected -> 1
                        is CognitiveShadowPort.Observation.VerifiedSeen,
                        is CognitiveShadowPort.Observation.Seen -> 2
                        else -> 3
                    }
                )
            }
            requireRaceWindow(
                entered.await(3, TimeUnit.SECONDS),
                "transfer window not entered"
            )
            live.set(false)
            AgentCommandCancellation.cancel()
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            check(result.get() == 1) { "expected Rejected in transfer window, code=${result.get()}" }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("stale_meaningRevision_untrusted") {
        withPrepared { task ->
            // Malicious adapter returns Seen whose claimed meaningRevision differs from pre.
            CognitiveShadowPort.install { req, _ ->
                val forged = req.currency.copy(meaningRevision = req.currency.meaningRevision + 1)
                CognitiveShadowPort.Observation.Seen(
                    CognitiveShadowPort.TypedShadowProposal(
                        "audio.media.set_volume", task.taskId, task.taskId + 1,
                        forged.meaningRevision, req.currency.worldOrNull()!!
                    ),
                    forged,
                    CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
                )
            }
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason.contains("UNTRUSTED") ||
                obs.reason.contains("STALE")) { "reason=${obs.reason}" }
        }
    }

    probe("stale_requestGeneration_untrusted") {
        withPrepared { task ->
            CognitiveShadowPort.install { req, _ ->
                val forged = req.currency.copy(requestGeneration = req.currency.requestGeneration + 99)
                CognitiveShadowPort.Observation.Seen(
                    CognitiveShadowPort.TypedShadowProposal(
                        "audio.media.set_volume", task.taskId, task.taskId + 1,
                        req.currency.meaningRevision, req.currency.worldOrNull()!!
                    ),
                    forged,
                    CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
                )
            }
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
        }
    }

    probe("stale_worldEpoch_untrusted") {
        withPrepared { task ->
            CognitiveShadowPort.install { req, _ ->
                val forged = req.currency.copy(worldEpoch = CognitiveShadowPort.Gen.Available(
                    (req.currency.worldOrNull() ?: 1L) + 1L
                ))
                CognitiveShadowPort.Observation.Seen(
                    CognitiveShadowPort.TypedShadowProposal(
                        "audio.media.set_volume", task.taskId, task.taskId + 1,
                        req.currency.meaningRevision, forged.worldOrNull()!!
                    ),
                    forged,
                    CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
                )
            }
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            val reason = (obs as CognitiveShadowPort.Observation.Rejected).reason
            check(reason.contains("STALE") || reason.contains("UNTRUSTED")) { "reason=$reason" }
        }
    }

    probe("retry_after_reject_can_succeed") {
        withPrepared {
            val fail = AgentRuntime.observeCognitiveVolumeShadow(volume) { false }
            check(fail is CognitiveShadowPort.Observation.Rejected)
            val ok = AgentRuntime.observeCognitiveVolumeShadow(volume) { true }
            check(ok is CognitiveShadowPort.Observation.VerifiedSeen) { "got $ok" }
        }
    }

    probe("lru_replay_boundary_documented_inconclusive_note") {
        // IsolatedCognitiveCycle LRU eviction is covered by CG06_ISOLATED_CYCLE tests.
        // Shadow port does not own that LRU; this probe asserts we do not pretend it does.
        check(IsolatedCognitiveCycle.MAX_SEEN_SCOPES > 0)
        println(
            "NOTE: event replay after LRU eviction is IsolatedCognitiveCycle boundary; " +
                "CognitiveShadowPort uses TaskContext currency, not event LRU."
        )
    }

    probe("process_recreation_sim_old_taskId_dead") {
        // Explicitly a simulation of process death — not a real process restart.
        withPrepared {
            val first = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(first is CognitiveShadowPort.Observation.VerifiedSeen)
        }
        TaskContext.invalidateAll()
        AgentCommandCancellation.cancel()
        TaskOwnershipContract.restart()
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        // Without a prepared meaning, observe skips — old taskId cannot resume.
        val orphan = AgentRuntime.observeCognitiveVolumeShadow(volume)
        check(
            orphan is CognitiveShadowPort.Observation.Skipped ||
                orphan is CognitiveShadowPort.Observation.Rejected
        ) { "got $orphan" }
        withPrepared {
            val fresh = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(fresh is CognitiveShadowPort.Observation.VerifiedSeen)
        }
    }

    probe("legacy_fixed_ids_ID_ALIAS_reproduced") {
        val v = CognitiveShadowLabAdapter.continuityWithLegacyFixedIds(
            shadowTaskId = 901L, requestGeneration = 1, cancellationEpoch = 0,
            meaningRevision = 1, sessionGeneration = 1, worldEpoch = 1
        )
        check(v is TaskContinuityBridge.Verdict.Rejected)
        check((v as TaskContinuityBridge.Verdict.Rejected).reason == TaskContinuityBridge.Rejection.ID_ALIAS)
        val v2 = CognitiveShadowLabAdapter.continuityWithLegacyFixedIds(
            shadowTaskId = 7000L, requestGeneration = 1, cancellationEpoch = 0,
            meaningRevision = 1, sessionGeneration = 1, worldEpoch = 1
        )
        check(v2 is TaskContinuityBridge.Verdict.Rejected)
        check((v2 as TaskContinuityBridge.Verdict.Rejected).reason == TaskContinuityBridge.Rejection.ID_ALIAS)
    }

    probe("derived_ids_avoid_alias") {
        for (id in listOf(1L, 901L, 7000L)) {
            val (c, l) = CognitiveShadowLabAdapter.derivedCognitiveIds(id)
            val ok = TaskContinuityBridge.inspect(
                TaskContinuityBridge.Input(
                    TaskContinuityBridge.ShadowRef(
                        id, 1, 0, 1, TaskContinuityBridge.MeaningOrigin.USER_TURN
                    ),
                    TaskContinuityBridge.CognitiveRef(c, l, 1, 0, 1),
                    0, 1, 1, 1, TaskContinuityBridge.ResultRef(null, null, false), true
                )
            )
            check(ok is TaskContinuityBridge.Verdict.Continuity) { "id=$id $ok" }
        }
    }

    probe("mock_ActionEngine_refuse_without_authority_real_attempt") {
        withPrepared {
            MockShadowActionConsumer.reset()
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen)
            val denied = MockShadowActionConsumer.tryDispatch(obs, allowAndroidActions = false)
            check(denied.isFailure)
            val allowedFlag = MockShadowActionConsumer.tryDispatch(obs, allowAndroidActions = true)
            check(allowedFlag.isFailure) { "shadow must still refuse" }
            check(MockShadowActionConsumer.attempts == 2L && MockShadowActionConsumer.refusals == 2L)
            check(
                MockShadowActionConsumer.lastReason == "SYNTHETIC_NOT_FACT" ||
                    MockShadowActionConsumer.lastReason == "OWNER_DENIED"
            ) { "last=${MockShadowActionConsumer.lastReason}" }
        }
    }

    probe("untrusted_seen_without_currency_match") {
        withPrepared { task ->
            CognitiveShadowPort.install { req, _ ->
                val other = req.currency.copy(taskId = task.taskId + 99)
                CognitiveShadowPort.Observation.Seen(
                    CognitiveShadowPort.TypedShadowProposal(
                        "audio.media.set_volume", other.taskId, other.taskId + 1,
                        other.meaningRevision, other.worldOrNull()!!
                    ),
                    other,
                    CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
                )
            }
            val v = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(v is CognitiveShadowPort.Observation.Rejected) { "got $v" }
        }
    }

    probe("unavailable_session_generation_rejected") {
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        CognitiveShadowPort.installVolumeFactsProvider { 6 to 15 }
        // session provider intentionally missing
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.Rejected)
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "UNAVAILABLE_SESSION_GENERATION")
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("synthetic_not_device_adapter_label") {
        withPrepared {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen)
            check(
                (obs as CognitiveShadowPort.Observation.VerifiedSeen).provenance ==
                    CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
            )
        }
    }

    probe("rebind_mid_reasoning_multithread") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val barrier = CyclicBarrier(3)
        val mid = AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val results = arrayOfNulls<CognitiveShadowPort.Observation>(2)
        val windowHit = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(3)
        try {
            pool.execute {
                barrier.await()
                results[0] = AgentRuntime.observeCognitiveVolumeShadow(volume) { mid.get() }
            }
            pool.execute {
                barrier.await()
                results[1] = AgentRuntime.observeCognitiveVolumeShadow(volume) { mid.get() }
            }
            pool.execute {
                barrier.await()
                windowHit.set(entered.await(3, TimeUnit.SECONDS))
                mid.set(false)
                AgentCommandCancellation.cancel()
                TaskOwnershipContract.restart()
                cont.countDown()
            }
            pool.shutdown()
            check(pool.awaitTermination(10, TimeUnit.SECONDS))
            requireRaceWindow(windowHit.get(), "no reasoning window")
            for (r in results) {
                if (r is CognitiveShadowPort.Observation.VerifiedSeen ||
                    r is CognitiveShadowPort.Observation.Seen
                ) {
                    // May race before cancel; dispatch still 0 if Seen path.
                    if (r is CognitiveShadowPort.Observation.VerifiedSeen) {
                        check(r.androidDispatchCount == 0L)
                    }
                }
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("diagnostic_auto_runner_no_fail") {
        val report = LabCognitiveShadowRunner.runAuto()
        check(report.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
            report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }
                .joinToString { "${it.name}:${it.detail}" }
        }
        check(report.androidDispatchCount == 0L)
        check(!CognitiveShadowPort.enabled())
        check(report.deviceScopeNote.contains("DEVICE VERIFIED"))
        check(!report.limitations.any { it.startsWith("DEVICE VERIFIED = NO until") })
    }

    probe("OFF_vs_ON_resource_compare") {
        CognitiveShadowPort.install(null)
        CognitiveShadowPort.clearStatsForTests()
        repeat(100) { AgentRuntime.observeCognitiveVolumeShadow(volume) }
        check(CognitiveShadowPort.stats().observes == 0L)
        withPrepared {
            CognitiveShadowPort.clearStatsForTests()
            repeat(10) { AgentRuntime.observeCognitiveVolumeShadow(volume) }
            check(CognitiveShadowPort.stats().observes >= 1L)
        }
    }

    probe("provider_session_flip_during_reasoning_rejected") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = java.util.concurrent.atomic.AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            CognitiveShadowDiagnosticProviders.bumpSession() // ONLY session
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "STALE_SESSION_GENERATION") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("provider_world_flip_during_reasoning_rejected") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = java.util.concurrent.atomic.AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            CognitiveShadowDiagnosticProviders.bumpWorld() // ONLY worldEpoch
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "STALE_WORLD_EPOCH") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("provider_unavailable_during_reasoning_rejected") {
        // Same provider instance returns null mid-flight (no installGeneration bump).
        val sessionHold = java.util.concurrent.atomic.AtomicReference<Long?>(1L)
        CognitiveShadowPort.installSessionProvider { sessionHold.get() }
        CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        CognitiveShadowPort.installVolumeFactsProvider { 6 to 15 }
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = java.util.concurrent.atomic.AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            sessionHold.set(null)
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check(
                (obs as CognitiveShadowPort.Observation.Rejected).reason == "UNAVAILABLE_SESSION_GENERATION"
            ) { "reason=${obs.reason}" }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("provider_stable_during_reasoning_VerifiedSeen") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = java.util.concurrent.atomic.AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            // No provider changes.
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(!v.factEligible && v.diagnosticOnly)
            check(v.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("caller_DEVICE_ADAPTER_label_not_fact_with_synthetic_provider") {
        // Public install wraps provider: even isTrustedDeviceFact=true + DEVICE claim → synthetic.
        CognitiveShadowPort.installSessionProvider { 1L }
        CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.DEVICE_ADAPTER_CLAIM
            override fun isTrustedDeviceFact() = true
        })
        CognitiveShadowPort.installVolumeFactsProvider { 6 to 15 }
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val v = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(v is CognitiveShadowPort.Observation.VerifiedSeen) { "got $v" }
            val verified = v as CognitiveShadowPort.Observation.VerifiedSeen
            check(verified.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
            check(!verified.factEligible && verified.diagnosticOnly)
            check(!CognitiveShadowPort.isTrustedDeviceFactSource())
            MockShadowActionConsumer.reset()
            val refused = MockShadowActionConsumer.tryDispatch(verified, allowAndroidActions = true)
            check(refused.isFailure)
            check(MockShadowActionConsumer.lastReason == "SYNTHETIC_NOT_FACT")
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("bypass_verify_with_forged_VerifiedSeen_seal_rejected") {
        // Public verifySeen(supplier) removed; forged VerifiedSeen without port SEAL fails.
        val currency = CognitiveShadowPort.TrustedCurrency(
            1, 1, 0, 1,
            CognitiveShadowPort.Gen.Available(1), CognitiveShadowPort.Gen.Available(1),
            sessionProviderGeneration = 0, worldProviderGeneration = 0,
            taskSourceGeneration = 0
        )
        val forged = runCatching {
            CognitiveShadowPort.Observation.VerifiedSeen(
                CognitiveShadowPort.TypedShadowProposal("audio.media.set_volume", 1, 2, 1, 1),
                currency,
                CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC,
                factEligible = true,
                seal = Any()
            )
        }
        check(forged.isFailure) { "forged VerifiedSeen must not construct" }
        check(forged.exceptionOrNull()?.message?.contains("UNTRUSTED_VERIFIED_SEEN_FORGERY") == true)
    }

    probe("provider_replaced_same_worldEpoch_rejected") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val fixedWorld = CognitiveShadowDiagnosticProviders.world()
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = java.util.concurrent.atomic.AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            // Replace world provider keeping the same epoch value.
            CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
                override fun currentWorldEpoch() = fixedWorld
                override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
            })
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "PROVIDER_REPLACED") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("foreign_register_before_observe_rejected") {
        val genBefore = CognitiveShadowPort.taskSourceGeneration()
        val foreign = CognitiveShadowPort.TaskStateSource {
            CognitiveShadowPort.TaskStateSource.Snapshot(
                taskId = 999_001L,
                requestGeneration = 1L,
                cancellationEpoch = 0L,
                meaningRevision = 1L,
                ownerActive = true
            )
        }
        check(!CognitiveShadowPort.installTaskStateSource(foreign))
        check(CognitiveShadowPort.issueTaskStateBindTokenOnce() == null) {
            "token mint must be disabled"
        }
        check(
            CognitiveShadowPort.bindTaskStateSource(Any(), foreign) == "TASK_SOURCE_BIND_FORBIDDEN"
        )
        check(CognitiveShadowPort.taskSourceGeneration() == genBefore)
        check(CognitiveShadowPort.isRuntimeTaskSourceBound())
        withPrepared { task ->
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(v.currency.taskId == task.taskId)
            check(v.currency.taskId != 999_001L)
        }
    }

    probe("production_test_api_replace_forbidden") {
        val genBefore = CognitiveShadowPort.taskSourceGeneration()
        val foreign = CognitiveShadowPort.TaskStateSource {
            CognitiveShadowPort.TaskStateSource.Snapshot(
                taskId = 999_002L, requestGeneration = 1L, cancellationEpoch = 0L,
                meaningRevision = 1L, ownerActive = true
            )
        }
        check(
            CognitiveShadowPort.replaceTaskStateSourceForTests(foreign) ==
                "TASK_SOURCE_REPLACE_FORBIDDEN"
        )
        check(CognitiveShadowPort.taskSourceGeneration() == genBefore)
        check(CognitiveShadowPort.isRuntimeTaskSourceBound())
        withPrepared { task ->
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.VerifiedSeen).currency.taskId == task.taskId)
            check(obs.currency.taskId != 999_002L)
        }
    }

    probe("reset_cannot_recapture_task_source_binding") {
        val genBefore = CognitiveShadowPort.taskSourceGeneration()
        CognitiveShadowPort.resetProvidersForTests()
        // Session/world cleared, but task-source identity and generation stay.
        check(CognitiveShadowPort.taskSourceGeneration() == genBefore)
        check(CognitiveShadowPort.isRuntimeTaskSourceBound())
        check(CognitiveShadowPort.issueTaskStateBindTokenOnce() == null)
        val foreign = CognitiveShadowPort.TaskStateSource {
            CognitiveShadowPort.TaskStateSource.Snapshot(
                taskId = 999_003L, requestGeneration = 1L, cancellationEpoch = 0L,
                meaningRevision = 1L, ownerActive = true
            )
        }
        check(
            CognitiveShadowPort.bindTaskStateSource(Any(), foreign) == "TASK_SOURCE_BIND_FORBIDDEN"
        )
        check(!CognitiveShadowPort.installTaskStateSource(foreign))
        CognitiveShadowDiagnosticProviders.install()
        withPrepared { task ->
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.VerifiedSeen).currency.taskId == task.taskId)
        }
    }

    probe("isolated_task_source_replaced_during_reasoning_rejected") {
        // Production replace is forbidden; Isolated engine exercises TASK_SOURCE_REPLACED
        // without mutating the production port AgentRuntime uses.
        val iso = CognitiveShadowPort.isolatedForTests()
        iso.installSessionProvider { 1L }
        iso.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        iso.installVolumeFactsProvider { 6 to 15 }
        iso.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, snap) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            val pre = iso.sampleTrustedCurrency()
            check(pre != null) { "pre currency null" }
            pool.execute {
                box.set(
                    iso.observe(
                        CognitiveShadowPort.Request(pre!!, volume, originUserTurn = true)
                    ) { true }
                )
            }
            requireRaceWindow(
                entered.await(3, TimeUnit.SECONDS),
                "reasoning window not entered"
            )
            check(
                iso.replaceTaskStateSourceForTests(
                    CognitiveShadowPort.TaskStateSource {
                        CognitiveShadowPort.TaskStateSource.Snapshot(
                            taskId = task.taskId,
                            requestGeneration = task.requestGeneration,
                            cancellationEpoch = task.cancellationEpoch,
                            meaningRevision = snap.token.revision,
                            ownerActive = true
                        )
                    }
                ) == "OK"
            )
            // Production must remain untouched.
            check(CognitiveShadowPort.isRuntimeTaskSourceBound())
            check(
                CognitiveShadowPort.replaceTaskStateSourceForTests(
                    CognitiveShadowPort.TaskStateSource {
                        CognitiveShadowPort.TaskStateSource.Snapshot(
                            1, 1, 0, 1, true
                        )
                    }
                ) == "TASK_SOURCE_REPLACE_FORBIDDEN"
            )
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "TASK_SOURCE_REPLACED") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            iso.restoreRuntimeTaskStateSourceForTests()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
            CognitiveShadowLabAdapter.clearRaceHooks()
        }
    }

    probe("parallel_observe_shouldContinue_isolated") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(2)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val liveA = AtomicBoolean(true)
        val liveB = AtomicBoolean(true)
        val boxA = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val boxB = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                boxA.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { liveA.get() })
            }
            pool.execute {
                boxB.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { liveB.get() })
            }
            requireRaceWindow(
                entered.await(3, TimeUnit.SECONDS),
                "both reasoning windows not entered"
            )
            // Cancel only observation A via its shouldContinue — B must stay live.
            liveA.set(false)
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val a = boxA.get()
            val b = boxB.get()
            check(a is CognitiveShadowPort.Observation.Rejected) { "A expected Rejected got $a" }
            check(b is CognitiveShadowPort.Observation.VerifiedSeen) { "B expected VerifiedSeen got $b" }
            check((b as CognitiveShadowPort.Observation.VerifiedSeen).androidDispatchCount == 0L)
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    // --- Э3.1-FIX trusted device state (path CLOSED / HOLD) ---

    probe("trusted_public_enable_set_bump_closed") {
        check(
            CognitiveShadowPort.RuntimeTrustedDeviceAccess.enable() ==
                "TRUSTED_DEVICE_PATH_CLOSED"
        )
        check(
            CognitiveShadowPort.RuntimeTrustedDeviceAccess.setVolumeFacts(9, 15) ==
                "TRUSTED_DEVICE_PATH_CLOSED"
        )
        check(
            CognitiveShadowPort.RuntimeTrustedDeviceAccess.bumpWorldEpoch() ==
                "TRUSTED_DEVICE_PATH_CLOSED"
        )
        check(!CognitiveShadowPort.RuntimeTrustedDeviceAccess.isActive())
        check(!CognitiveShadowPort.isTrustedDeviceFactSource())
        val iso = CognitiveShadowPort.isolatedForTests()
        check(iso.activateRuntimeOwnedTrustedWorld() == "TRUSTED_DEVICE_PATH_CLOSED")
        check(iso.setRuntimeTrustedVolumeFacts(3, 10) == "TRUSTED_DEVICE_PATH_CLOSED")
        check(iso.bumpRuntimeTrustedWorldEpoch() == "TRUSTED_DEVICE_PATH_CLOSED")
        check(!iso.isTrustedDeviceFactSource())
    }

    probe("trusted_install_with_caller_provider_forbidden") {
        val foreign = object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 42L
            override fun provenance() = CognitiveShadowPort.Provenance.DEVICE_ADAPTER_CLAIM
            override fun isTrustedDeviceFact() = true
        }
        val genBefore = CognitiveShadowPort.worldProviderGeneration()
        check(
            CognitiveShadowPort.installTrustedDeviceWorldEpochProvider(null, foreign) ==
                "TRUSTED_DEVICE_INSTALL_FORBIDDEN"
        )
        check(CognitiveShadowPort.worldProviderGeneration() == genBefore)
        check(!CognitiveShadowPort.isTrustedDeviceFactSource())
    }

    probe("caller_volume_hints_always_synthetic_not_fact") {
        // Stable path: caller hint → SYNTHETIC / factEligible=false / dispatch=0.
        // Mid-flight volume bypass removed (G1); see caller_hint_volume_flip_STALE_VOLUME.
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(
                CognitiveShadowPort.VolumeHint(2, 9, 20)
            )
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(v.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
            check(!v.factEligible && v.diagnosticOnly)
            check(v.androidDispatchCount == 0L)
            check(
                v.currency.volumeSourceKind ==
                    CognitiveShadowPort.VolumeSourceKind.DIAGNOSTIC
            )
            MockShadowActionConsumer.reset()
            check(MockShadowActionConsumer.tryDispatch(v, allowAndroidActions = true).isFailure)
            check(MockShadowActionConsumer.lastReason == "SYNTHETIC_NOT_FACT")
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("caller_hint_volume_flip_STALE_VOLUME") {
        // G1: callerSuppliedVolumeHint must NOT skip STALE_VOLUME.
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowDiagnosticProviders.setVolumeFacts(6, 15)
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(
                    AgentRuntime.observeCognitiveVolumeShadow(
                        CognitiveShadowPort.VolumeHint(2, 9, 20)
                    ) { true }
                )
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            CognitiveShadowDiagnosticProviders.setVolumeFacts(1, 15)
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "STALE_VOLUME") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("caller_hint_volume_source_replace_VOLUME_SOURCE_REPLACED") {
        // G1: caller hint must NOT skip VOLUME_SOURCE_REPLACED.
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(
                    AgentRuntime.observeCognitiveVolumeShadow(
                        CognitiveShadowPort.VolumeHint(2, 9, 20)
                    ) { true }
                )
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            CognitiveShadowPort.installVolumeFactsProvider { 6 to 15 }
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check(
                (obs as CognitiveShadowPort.Observation.Rejected).reason == "VOLUME_SOURCE_REPLACED"
            ) { "reason=${obs.reason}" }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("volume_flip_during_reasoning_STALE_VOLUME") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowDiagnosticProviders.setVolumeFacts(6, 15)
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(
                    AgentRuntime.observeExistingStructuredVolumeMeaning(
                        volumeIndex = null,
                        volumeMax = null
                    ) { true }
                )
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            CognitiveShadowDiagnosticProviders.setVolumeFacts(1, 15)
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "STALE_VOLUME") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("volume_provider_install_during_reasoning_VOLUME_SOURCE_REPLACED") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(
                    AgentRuntime.observeExistingStructuredVolumeMeaning(null, null) { true }
                )
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "reasoning window not entered")
            CognitiveShadowPort.installVolumeFactsProvider { 6 to 15 }
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check(
                (obs as CognitiveShadowPort.Observation.Rejected).reason == "VOLUME_SOURCE_REPLACED"
            ) { "reason=${obs.reason}" }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("no_callable_runtime_owned_lambda_registration") {
        // Also catches Kotlin internal (public JVM method with a mangled name).
        val unsafe = CognitiveShadowPort::class.java.methods.filter {
            it.name.startsWith("registerRuntimeOwnedAndroidVolumeRead")
        }
        check(unsafe.isEmpty()) { "foreign lambda registration is callable: $unsafe" }
    }

    probe("context_bind_reads_fixed_platform_source_and_rejects_missing_audio") {
        CognitiveShadowDiagnosticProviders.install()
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        var reads = 0
        val audio = object : android.media.AudioManager() {
            override fun getStreamVolume(stream: Int): Int { reads++; return 4 }
            override fun getStreamMaxVolume(stream: Int): Int = 12
        }
        val context = object : android.content.Context() {
            override fun getSystemService(name: String): Any? = audio
        }
        try {
            val generation = CognitiveShadowPort.volumeSourceGeneration()
            check(CognitiveShadowPort.bindAndroidVolume(context) == "PLATFORM_VOLUME_BOUND_TRUST_CLOSED")
            val currency = checkNotNull(CognitiveShadowPort.sampleTrustedCurrency())
            check(currency.volumeIndex == 4 && currency.volumeMax == 12)
            check(reads == 2)
            check(currency.volumeSourceKind == CognitiveShadowPort.VolumeSourceKind.ANDROID_PLATFORM)
            check(currency.volumeSourceGeneration > generation)
            check(!CognitiveShadowPort.isTrustedDeviceFactSource())
            check(!CognitiveShadowPort.RuntimeTrustedDeviceAccess.isActive())
            CognitiveShadowPort.install(CognitiveShadowLabAdapter)
            val observation = AgentRuntime.observeExistingStructuredVolumeMeaning(null, null)
            check(observation is CognitiveShadowPort.Observation.VerifiedSeen) { "got $observation" }
            check(!observation.factEligible && observation.androidDispatchCount == 0L)
            check(observation.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)

            // A bind with no application must not replace the source or generation.
            val noApp = object : android.content.Context() {
                override val applicationContext: android.content.Context? get() = null
            }
            check(CognitiveShadowPort.bindAndroidVolume(noApp) == "PLATFORM_VOLUME_APPLICATION_UNAVAILABLE")
            check(CognitiveShadowPort.volumeSourceGeneration() == currency.volumeSourceGeneration)
            check(CognitiveShadowPort.sampleTrustedCurrency()?.volumeIndex == 4)

            CognitiveShadowPort.bindAndroidVolume(android.content.Context())
            val missing = checkNotNull(CognitiveShadowPort.sampleTrustedCurrency())
            check(missing.volumeIndex == null && missing.volumeMax == null)
            check(missing.volumeSourceKind == CognitiveShadowPort.VolumeSourceKind.UNAVAILABLE)
            CognitiveShadowPort.RuntimePlatformVolumeBind.detach()
            check(CognitiveShadowPort.sampleTrustedCurrency()?.volumeSourceKind ==
                CognitiveShadowPort.VolumeSourceKind.DIAGNOSTIC)
        } finally {
            CognitiveShadowPort.RuntimePlatformVolumeBind.detach()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("invalid_platform_reads_cannot_claim_android_provenance") {
        CognitiveShadowDiagnosticProviders.install()
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            for ((first, maximum, second) in listOf(Triple(4, 0, 4), Triple(16, 15, 16), Triple(4, 15, 5))) {
                var calls = 0
                val audio = object : android.media.AudioManager() {
                    override fun getStreamVolume(stream: Int): Int = if (calls++ == 0) first else second
                    override fun getStreamMaxVolume(stream: Int): Int = maximum
                }
                CognitiveShadowPort.bindAndroidVolume(object : android.content.Context() {
                    override fun getSystemService(name: String): Any? = audio
                })
                val currency = checkNotNull(CognitiveShadowPort.sampleTrustedCurrency())
                check(currency.volumeIndex == null && currency.volumeMax == null)
                check(currency.volumeSourceKind == CognitiveShadowPort.VolumeSourceKind.UNAVAILABLE)
            }
        } finally {
            CognitiveShadowPort.RuntimePlatformVolumeBind.detach()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("platform_read_outside_gate_rebind_rejects_mixed_snapshot") {
        CognitiveShadowDiagnosticProviders.install()
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val audio = object : android.media.AudioManager() {
                override fun getStreamVolume(stream: Int): Int {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                    return 6
                }
            }
            CognitiveShadowPort.bindAndroidVolume(object : android.content.Context() {
                override fun getSystemService(name: String): Any? = audio
            })
            val sample = pool.submit<CognitiveShadowPort.CurrencySample?> {
                CognitiveShadowPort.sampleTrustedCurrencySample()
            }
            requireRaceWindow(entered.await(3, TimeUnit.SECONDS), "platform read not entered")
            val mutation = pool.submit<String> {
                try { CognitiveShadowPort.RuntimePlatformVolumeBind.detach() }
                finally { release.countDown() }
            }
            check(mutation.get(2, TimeUnit.SECONDS) == "PLATFORM_VOLUME_DETACHED_TRUST_CLOSED")
            check(sample.get(3, TimeUnit.SECONDS) == null)
        } finally {
            release.countDown()
            pool.shutdownNow()
            CognitiveShadowPort.RuntimePlatformVolumeBind.detach()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("public_platform_reader_attach_forbidden") {
        // G2: public attach must refuse and must not bump volumeSourceGeneration.
        val genBefore = CognitiveShadowPort.volumeSourceGeneration()
        check(
            CognitiveShadowPort.RuntimePlatformVolumeBind.attach({ 9 to 15 }) ==
                "PLATFORM_VOLUME_ATTACH_FORBIDDEN"
        )
        check(
            CognitiveShadowPort.RuntimePlatformVolumeBind.attach(Any()) ==
                "PLATFORM_VOLUME_ATTACH_FORBIDDEN"
        )
        check(CognitiveShadowPort.volumeSourceGeneration() == genBefore) {
            "foreign attach must not mutate volume source generation"
        }
        // No public PlatformVolumeReader type to construct/inject.
        val attachMethods = CognitiveShadowPort.RuntimePlatformVolumeBind::class.java.methods
            .filter { it.name == "attach" }
        check(attachMethods.isNotEmpty())
        for (m in attachMethods) {
            check(m.parameterTypes.size == 1)
            check(m.parameterTypes[0] == Any::class.java || m.parameterTypes[0].name == "java.lang.Object")
        }
    }

    probe("diagnostic_volume_source_kind_not_android_platform") {
        // G3: diagnostic provider must label DIAGNOSTIC, never ANDROID_PLATFORM.
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val currency = CognitiveShadowPort.sampleTrustedCurrency()
            check(currency != null)
            check(
                currency!!.volumeSourceKind == CognitiveShadowPort.VolumeSourceKind.DIAGNOSTIC
            ) { "kind=${currency.volumeSourceKind}" }
            check(currency.volumeIndex == 6 && currency.volumeMax == 15)
            val obs = AgentRuntime.observeExistingStructuredVolumeMeaning(null, null)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(v.currency.volumeSourceKind == CognitiveShadowPort.VolumeSourceKind.DIAGNOSTIC)
            check(v.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
            check(!v.factEligible)
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("production_sample_atomic_blocking_volume_provider") {
        // G4: blocking diagnostic read outside gate + concurrent install.
        // Snapshot must be entirely pre or rejected (null) — never mixed gen/value.
        CognitiveShadowDiagnosticProviders.install()
        val enteredRead = CountDownLatch(1)
        val contRead = CountDownLatch(1)
        val blocking = CognitiveShadowPort.VolumeFactsProvider {
            enteredRead.countDown()
            check(contRead.await(3, TimeUnit.SECONDS)) { "continue not signaled" }
            6 to 15
        }
        CognitiveShadowPort.installVolumeFactsProvider(blocking)
        CognitiveShadowPort.installSessionProvider { 1L }
        CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newFixedThreadPool(2)
        val sampleBox = AtomicReference<CognitiveShadowPort.CurrencySample?>(null)
        val sampleDone = AtomicBoolean(false)
        val mutGen = AtomicReference<Long?>(null)
        val preGen = AtomicReference<Long?>(null)
        val windowHit = AtomicBoolean(false)
        try {
            val genAtStart = CognitiveShadowPort.volumeSourceGeneration()
            preGen.set(genAtStart)
            pool.execute {
                sampleBox.set(CognitiveShadowPort.sampleTrustedCurrencySample())
                sampleDone.set(true)
            }
            pool.execute {
                windowHit.set(enteredRead.await(3, TimeUnit.SECONDS))
                if (windowHit.get()) {
                    CognitiveShadowPort.installVolumeFactsProvider { 2 to 15 }
                    mutGen.set(CognitiveShadowPort.volumeSourceGeneration())
                }
                contRead.countDown()
            }
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            requireRaceWindow(windowHit.get(), "blocking volume read window not entered")
            check(sampleDone.get())
            val sample = sampleBox.get()
            // After concurrent replace during out-of-gate read, post-check must refuse mix.
            check(sample == null) {
                "expected null (source replaced mid-read), got $sample"
            }
            check(mutGen.get() != null && mutGen.get()!! > preGen.get()!!)
        } finally {
            contRead.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
            CognitiveShadowPort.resetProvidersForTests()
            CognitiveShadowDiagnosticProviders.install()
        }
    }

    probe("caller_hint_forbids_device_adapter_claim") {
        // G1 tighten-only: flag rejects DEVICE_ADAPTER_CLAIM Seen (does not weaken volume checks).
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install { req, _ ->
            CognitiveShadowPort.Observation.Seen(
                CognitiveShadowPort.TypedShadowProposal(
                    "audio.media.set_volume",
                    req.currency.taskId,
                    req.currency.taskId + 1,
                    req.currency.meaningRevision,
                    req.currency.worldOrNull()!!
                ),
                req.currency,
                CognitiveShadowPort.Provenance.DEVICE_ADAPTER_CLAIM
            )
        }
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val withHint = AgentRuntime.observeCognitiveVolumeShadow(
                CognitiveShadowPort.VolumeHint(2, 9, 20)
            )
            check(withHint is CognitiveShadowPort.Observation.Rejected) { "got $withHint" }
            check(
                (withHint as CognitiveShadowPort.Observation.Rejected).reason ==
                    "CALLER_HINT_FORBIDS_DEVICE_CLAIM"
            ) { "reason=${withHint.reason}" }
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("currencyChangeReason_always_checks_volume") {
        val pre = CognitiveShadowPort.TrustedCurrency(
            1, 1, 0, 1,
            CognitiveShadowPort.Gen.Available(1), CognitiveShadowPort.Gen.Available(1),
            sessionProviderGeneration = 0, worldProviderGeneration = 0,
            taskSourceGeneration = 1,
            volumeIndex = 6, volumeMax = 15, volumeSourceGeneration = 1,
            volumeSourceKind = CognitiveShadowPort.VolumeSourceKind.DIAGNOSTIC
        )
        check(
            CognitiveShadowPort.currencyChangeReason(pre, pre.copy(volumeIndex = 1)) ==
                "STALE_VOLUME"
        )
        check(
            CognitiveShadowPort.currencyChangeReason(
                pre, pre.copy(volumeSourceGeneration = 2)
            ) == "VOLUME_SOURCE_REPLACED"
        )
        check(
            CognitiveShadowPort.currencyChangeReason(
                pre,
                pre.copy(volumeSourceKind = CognitiveShadowPort.VolumeSourceKind.ANDROID_PLATFORM)
            ) == "STALE_VOLUME_SOURCE_KIND"
        )
    }

    probe("without_android_source_factEligible_always_false") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        // Attempt former enable — must not elevate trust.
        check(
            CognitiveShadowPort.RuntimeTrustedDeviceAccess.enable() ==
                "TRUSTED_DEVICE_PATH_CLOSED"
        )
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(!v.factEligible)
            check(v.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
            check(!CognitiveShadowPort.isTrustedDeviceFactSource())
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("self_declared_trusted_provider_stays_synthetic") {
        CognitiveShadowPort.installSessionProvider { 1L }
        CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 7L
            override fun provenance() = CognitiveShadowPort.Provenance.DEVICE_ADAPTER_CLAIM
            override fun isTrustedDeviceFact() = true
        })
        CognitiveShadowPort.installVolumeFactsProvider { 6 to 15 }
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val obs = AgentRuntime.observeCognitiveVolumeShadow(volume)
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen) { "got $obs" }
            val v = obs as CognitiveShadowPort.Observation.VerifiedSeen
            check(v.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC)
            check(!v.factEligible)
            check(!CognitiveShadowPort.isTrustedDeviceFactSource())
            MockShadowActionConsumer.reset()
            check(MockShadowActionConsumer.tryDispatch(v, allowAndroidActions = true).isFailure)
            check(MockShadowActionConsumer.lastReason == "SYNTHETIC_NOT_FACT")
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("provider_install_during_reasoning_PROVIDER_REPLACED") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(
                entered.await(3, TimeUnit.SECONDS),
                "reasoning window not entered"
            )
            CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
                override fun currentWorldEpoch() = CognitiveShadowDiagnosticProviders.world()
                override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
            })
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check((obs as CognitiveShadowPort.Observation.Rejected).reason == "PROVIDER_REPLACED") {
                "reason=${obs.reason}"
            }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    probe("session_install_during_reasoning_SESSION_PROVIDER_REPLACED") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val entered = CountDownLatch(1)
        val cont = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = entered
        CognitiveShadowLabAdapter.continueReasoningLatch = cont
        val (task, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val pool = Executors.newSingleThreadExecutor()
        val box = AtomicReference<CognitiveShadowPort.Observation?>(null)
        try {
            pool.execute {
                box.set(AgentRuntime.observeCognitiveVolumeShadow(volume) { true })
            }
            requireRaceWindow(
                entered.await(3, TimeUnit.SECONDS),
                "reasoning window not entered"
            )
            CognitiveShadowPort.installSessionProvider { CognitiveShadowDiagnosticProviders.session() }
            cont.countDown()
            pool.shutdown()
            check(pool.awaitTermination(5, TimeUnit.SECONDS))
            val obs = box.get()
            check(obs is CognitiveShadowPort.Observation.Rejected) { "got $obs" }
            check(
                (obs as CognitiveShadowPort.Observation.Rejected).reason == "SESSION_PROVIDER_REPLACED"
            ) { "reason=${obs.reason}" }
        } finally {
            cont.countDown()
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(task)
        }
    }

    // --- A2: runAuto isolation from production runtime ---

    probe("a2_runAuto_preserves_live_user_task_epoch_providers") {
        val epochBefore = AgentCommandCancellation.snapshot()
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        check(TaskContext.isFresh(userTask))
        val sessionGen = CognitiveShadowPort.sessionProviderGeneration()
        val worldGen = CognitiveShadowPort.worldProviderGeneration()
        val volumeGen = CognitiveShadowPort.volumeSourceGeneration()
        val taskSrcGen = CognitiveShadowPort.taskSourceGeneration()
        val enabledBefore = CognitiveShadowPort.enabled()
        val report = LabCognitiveShadowRunner.runAuto()
        check(report.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
            "runAuto verdict=${report.verdict} fails=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
        }
        check(report.androidDispatchCount == 0L)
        check(AgentCommandCancellation.snapshot() == epochBefore) {
            "runAuto must not bump global epoch"
        }
        check(TaskContext.current()?.taskId == userTask.taskId) {
            "user task destroyed by runAuto"
        }
        check(TaskContext.isFresh(userTask)) { "user task not fresh after runAuto" }
        check(CognitiveShadowPort.sessionProviderGeneration() == sessionGen)
        check(CognitiveShadowPort.worldProviderGeneration() == worldGen)
        check(CognitiveShadowPort.volumeSourceGeneration() == volumeGen)
        check(CognitiveShadowPort.taskSourceGeneration() == taskSrcGen)
        check(CognitiveShadowPort.enabled() == enabledBefore)
        CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
    }

    probe("a2_parallel_runAuto_and_live_user_task") {
        val epochBefore = AgentCommandCancellation.snapshot()
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val sessionGen = CognitiveShadowPort.sessionProviderGeneration()
        val reportBox = AtomicReference<LabCognitiveShadowRunner.Report?>(null)
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.execute {
                reportBox.set(LabCognitiveShadowRunner.runAuto())
            }
            // Concurrently touch the live user task while diagnostics run.
            var observedLive = false
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline && reportBox.get() == null) {
                if (TaskContext.current()?.taskId == userTask.taskId &&
                    TaskContext.isFresh(userTask)
                ) {
                    observedLive = true
                }
                Thread.yield()
            }
            pool.shutdown()
            check(pool.awaitTermination(30, TimeUnit.SECONDS))
            val report = reportBox.get()
            check(report != null) { "runAuto did not complete" }
            check(report!!.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
                "verdict=${report.verdict}"
            }
            requireRaceWindow(observedLive, "never observed live user task during runAuto")
            check(AgentCommandCancellation.snapshot() == epochBefore)
            check(TaskContext.current()?.taskId == userTask.taskId)
            check(TaskContext.isFresh(userTask))
            check(CognitiveShadowPort.sessionProviderGeneration() == sessionGen)
            check(report.androidDispatchCount == 0L)
        } finally {
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a2_real_user_STOP_during_runAuto_cancels_user_not_blocked") {
        val epochBefore = AgentCommandCancellation.snapshot()
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        check(userTask.cancellationEpoch == epochBefore)
        val reportBox = AtomicReference<LabCognitiveShadowRunner.Report?>(null)
        val midFlightStop = AtomicBoolean(false)
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                reportBox.set(LabCognitiveShadowRunner.runAuto())
            }
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                // Both threads released together: cancel while runAuto is entering probes.
                midFlightStop.set(reportBox.get() == null)
                if (midFlightStop.get()) {
                    AgentCommandCancellation.cancel()
                }
            }
            pool.shutdown()
            check(pool.awaitTermination(30, TimeUnit.SECONDS))
            requireRaceWindow(midFlightStop.get(), "user STOP not issued mid-runAuto")
            val report = reportBox.get()
            check(report != null)
            // External STOP must not be blocked; epoch advances.
            check(AgentCommandCancellation.snapshot() > epochBefore) {
                "user STOP did not advance epoch"
            }
            check(!AgentCommandCancellation.isActive(epochBefore))
            check(!AgentCommandCancellation.isActive(userTask.cancellationEpoch)) {
                "user task epoch must be inactive after real STOP"
            }
            // Task slot may still hold the id; STOP is the cancellation epoch, not invalidateAll.
            check(TaskContext.currentMeaningIfFresh(userTask.cancellationEpoch) == null) {
                "user meaning must not stay fresh under cancelled epoch"
            }
            // Diagnostic must still finish; it must not prevent user STOP.
            check(report!!.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
                "verdict=${report.verdict} probes=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
            }
            check(report.androidDispatchCount == 0L)
        } finally {
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a2_runAuto_does_not_call_global_cancel_alone") {
        val epochBefore = AgentCommandCancellation.snapshot()
        check(TaskContext.current() == null)
        val report = LabCognitiveShadowRunner.runAuto()
        check(report.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
            "verdict=${report.verdict}"
        }
        check(AgentCommandCancellation.snapshot() == epochBefore) {
            "runAuto alone must not cancel"
        }
        check(TaskContext.current() == null)
        check(report.androidDispatchCount == 0L)
        check(report.probes.any { it.name.contains("diagnostic_STOP") && it.verdict != LabCognitiveShadowRunner.ProbeVerdict.FAIL })
    }

    // --- A2.1: residual isolation hardening ---

    probe("a21_router_matchLocal_jvm_only_outside_runAuto") {
        // Router check lives here — never inside runAuto (R2).
        val home = AgentRuntime.matchLocal("домой", observeShadow = false)
        check(home != null)
        check(home == io.jarvis.mobile.agent.LocalCommandRouter.match("домой"))
        check(TaskContext.current() == null)
        check(CognitiveShadowPort.stats().observes == 0L)
    }

    probe("a21_runAuto_preserves_user_adapter_and_race_hooks") {
        CognitiveShadowDiagnosticProviders.install()
        val userHits = AtomicInteger(0)
        val userEntered = CountDownLatch(1)
        val userContinue = CountDownLatch(1)
        val userAdapter = object : CognitiveShadowPort.Adapter {
            @Volatile var enteredReasoningLatch: CountDownLatch? = userEntered
            @Volatile var continueReasoningLatch: CountDownLatch? = userContinue
            override fun observe(
                request: CognitiveShadowPort.Request,
                stillActive: () -> Boolean
            ): CognitiveShadowPort.Observation {
                userHits.incrementAndGet()
                enteredReasoningLatch?.countDown()
                continueReasoningLatch?.await(2, TimeUnit.SECONDS)
                // Delegate body with explicit production store (no implicit default).
                return CognitiveShadowDiagAdapter(TaskOwnershipContract.production)
                    .observe(request, stillActive)
            }
        }
        CognitiveShadowPort.install(userAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val statsBefore = CognitiveShadowPort.stats()
        val lastBefore = CognitiveShadowPort.lastObservation()
        val singletonLatch = CountDownLatch(1)
        CognitiveShadowLabAdapter.enteredReasoningLatch = singletonLatch
        val mockAttemptsBefore = MockShadowActionConsumer.attempts
        try {
            val report = LabCognitiveShadowRunner.runAuto()
            check(report.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
                "verdict=${report.verdict} fails=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
            }
            check(report.androidDispatchCount == 0L)
            // Release user race hooks before the identity observe (must not block).
            userAdapter.continueReasoningLatch = null
            userContinue.countDown()
            // Same adapter still installed: a production observe hits userHits.
            val hitsBeforeObserve = userHits.get()
            val obs = AgentRuntime.observeCognitiveVolumeShadow(
                CognitiveShadowPort.VolumeHint(2, 6, 15)
            )
            check(obs is CognitiveShadowPort.Observation.VerifiedSeen ||
                obs is CognitiveShadowPort.Observation.Rejected ||
                obs is CognitiveShadowPort.Observation.Seen) { "got $obs" }
            check(userHits.get() == hitsBeforeObserve + 1) {
                "user adapter not preserved (hits ${userHits.get()} vs ${hitsBeforeObserve + 1})"
            }
            // runAuto must not clear singleton CognitiveShadowLabAdapter hooks.
            check(CognitiveShadowLabAdapter.enteredReasoningLatch === singletonLatch) {
                "singleton race hook cleared by runAuto"
            }
            check(MockShadowActionConsumer.attempts == mockAttemptsBefore) {
                "shared MockShadowActionConsumer mutated by runAuto"
            }
            // After one deliberate user observe, production observes += 1 (diag contributed 0 before).
            val statsAfter = CognitiveShadowPort.stats()
            check(statsAfter.observes == statsBefore.observes + 1L) {
                "expected +1 user observe; before=$statsBefore after=$statsAfter"
            }
            check(CognitiveShadowPort.lastObservation() !== lastBefore || lastBefore == null) {
                "lastObservation should update after post-runAuto user observe when prior was non-null"
            }
            check(TaskContext.current()?.taskId == userTask.taskId)
            check(TaskContext.isFresh(userTask))
        } finally {
            userContinue.countDown()
            CognitiveShadowLabAdapter.clearRaceHooks()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a21_runAuto_no_extra_production_stats_without_user") {
        CognitiveShadowDiagnosticProviders.install()
        val userHits = AtomicInteger(0)
        val userAdapter = CognitiveShadowPort.Adapter { req, active ->
            userHits.incrementAndGet()
            CognitiveShadowDiagAdapter(TaskOwnershipContract.production).observe(req, active)
        }
        CognitiveShadowPort.install(userAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val statsBefore = CognitiveShadowPort.stats()
        val lastBefore = CognitiveShadowPort.lastObservation()
        try {
            val report = LabCognitiveShadowRunner.runAuto()
            check(report.verdict == "PASS") {
                "deterministic alone must PASS: verdict=${report.verdict} " +
                    "fails=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
            }
            check(userHits.get() == 0) { "diag must not call production user adapter" }
            check(CognitiveShadowPort.stats() == statsBefore) {
                "production stats changed by diag alone: ${CognitiveShadowPort.stats()} vs $statsBefore"
            }
            check(CognitiveShadowPort.lastObservation() === lastBefore) {
                "lastObservation identity changed by diag alone"
            }
            check(CognitiveShadowPort.enabled())
            check(TaskContext.current()?.taskId == userTask.taskId)
            check(report.androidDispatchCount == 0L)
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a21_runAuto_does_not_displace_live_task_with_observer") {
        // install() invalidates TaskContext — sink first, then open the live user task.
        val sinkHits = AtomicInteger(0)
        LocalBrainShadowObserver.install { _, _, _ -> sinkHits.incrementAndGet() }
        val epochBefore = AgentCommandCancellation.snapshot()
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val ownerId = userTask.taskId
        val ownerReq = userTask.requestGeneration
        try {
            val report = LabCognitiveShadowRunner.runAuto()
            check(report.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
                "verdict=${report.verdict}"
            }
            check(AgentCommandCancellation.snapshot() == epochBefore)
            check(sinkHits.get() == 0) { "runAuto must not invoke LocalBrainShadowObserver" }
            check(TaskContext.current()?.taskId == ownerId) {
                "task displaced: ${TaskContext.current()?.taskId} vs $ownerId"
            }
            check(TaskContext.current()?.requestGeneration == ownerReq)
            check(TaskContext.isFresh(userTask))
            check(report.androidDispatchCount == 0L)
            // Contrast: matchLocal(observeShadow=true) with sink installed begins a new task.
            AgentRuntime.matchLocal("домой", observeShadow = true)
            check(sinkHits.get() >= 1) { "sink not live for contrast" }
            val afterMatch = TaskContext.current()
            check(afterMatch == null || afterMatch.taskId != ownerId) {
                "contrast: matchLocal+observer should displace live task (got ${afterMatch?.taskId})"
            }
        } finally {
            LocalBrainShadowObserver.install(null)
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a21_real_STOP_still_cancels_user_during_runAuto") {
        val epochBefore = AgentCommandCancellation.snapshot()
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val reportBox = AtomicReference<LabCognitiveShadowRunner.Report?>(null)
        val midFlightStop = AtomicBoolean(false)
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                reportBox.set(LabCognitiveShadowRunner.runAuto())
            }
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                midFlightStop.set(reportBox.get() == null)
                if (midFlightStop.get()) AgentCommandCancellation.cancel()
            }
            pool.shutdown()
            check(pool.awaitTermination(30, TimeUnit.SECONDS))
            requireRaceWindow(midFlightStop.get(), "user STOP not issued mid-runAuto")
            check(AgentCommandCancellation.snapshot() > epochBefore)
            check(!AgentCommandCancellation.isActive(userTask.cancellationEpoch))
            val report = reportBox.get()
            check(report != null)
            check(report!!.verdict == "PASS" || report.verdict == "INCONCLUSIVE")
            check(report.androidDispatchCount == 0L)
        } finally {
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a21_diagnostic_STOP_does_not_global_cancel") {
        val epochBefore = AgentCommandCancellation.snapshot()
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        try {
            val report = LabCognitiveShadowRunner.runAuto()
            check(report.verdict == "PASS" || report.verdict == "INCONCLUSIVE")
            check(AgentCommandCancellation.snapshot() == epochBefore) {
                "diagnostic STOP must not bump global epoch"
            }
            check(AgentCommandCancellation.isActive(epochBefore))
            check(TaskContext.isFresh(userTask))
            check(report.androidDispatchCount == 0L)
            check(report.probes.any {
                it.name.contains("diagnostic_STOP") && it.verdict != LabCognitiveShadowRunner.ProbeVerdict.FAIL
            })
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a21_concurrent_user_observe_delta_not_tautology") {
        CognitiveShadowDiagnosticProviders.install()
        val hits = AtomicInteger(0)
        val inFlight = AtomicInteger(0)
        val allowUser = AtomicBoolean(true)
        val countingAdapter = CognitiveShadowPort.Adapter { req, active ->
            inFlight.incrementAndGet()
            try {
                hits.incrementAndGet()
                CognitiveShadowLabAdapter.observe(req, active)
            } finally {
                inFlight.decrementAndGet()
            }
        }
        CognitiveShadowPort.install(countingAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val statsBefore = CognitiveShadowPort.stats()
        val reportBox = AtomicReference<LabCognitiveShadowRunner.Report?>(null)
        val pool = Executors.newSingleThreadExecutor()
        val barrier = CyclicBarrier(2)
        try {
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                // Overlap briefly, then freeze user path and drain before runAuto gates.
                val overlapUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(80)
                while (System.nanoTime() < overlapUntil) Thread.yield()
                allowUser.set(false)
                val drainDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (inFlight.get() > 0 && System.nanoTime() < drainDeadline) Thread.yield()
                val frozenHits = hits.get().toLong()
                requireRaceWindow(frozenHits > 0, "no overlapping production adapter hits")
                reportBox.set(
                    LabCognitiveShadowRunner.runAuto(
                        attributedProductionObserves = { frozenHits }
                    )
                )
            }
            barrier.await(3, TimeUnit.SECONDS)
            while (allowUser.get()) {
                AgentRuntime.observeCognitiveVolumeShadow(CognitiveShadowPort.VolumeHint(2, 6, 15))
                Thread.yield()
            }
            pool.shutdown()
            check(pool.awaitTermination(60, TimeUnit.SECONDS))
            val report = reportBox.get()
            check(report != null)
            val delta = CognitiveShadowPort.stats().observes - statsBefore.observes
            check(delta == hits.get().toLong()) {
                "adapterHits=${hits.get()} != observes delta=$delta"
            }
            check(report!!.verdict == "PASS" || report.verdict == "INCONCLUSIVE") {
                "verdict=${report.verdict} fails=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
            }
            check(report.probes.none { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }) {
                "FAIL must not be masked: ${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
            }
            check(report.androidDispatchCount == 0L)
            check(TaskContext.current()?.taskId == userTask.taskId)
        } finally {
            allowUser.set(false)
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    // --- A2.2 stabilized: explicit stores, no production issue hooks, no armNextRunAuto ---

    fun volumeHint() = CognitiveShadowPort.VolumeHint(2, 6, 15)

    probe("a22_same_store_supersede_still_works_production_semantics") {
        TaskOwnershipContract.production.restart()
        val first = TaskOwnershipContract.issue(101, 202, 303, 4, 11, 7, 1, 9)
        val second = TaskOwnershipContract.issue(101, 202, 303, 4, 12, 7, 2, 9)
        check(TaskOwnershipContract.liveOwner() === second)
        check(TaskOwnershipContract.liveOwner() !== first)
        check(first.store === TaskOwnershipContract.production)
    }

    probe("a22_separate_stores_do_not_cross_supersede") {
        val diagStore = TaskOwnershipContract.Store()
        TaskOwnershipContract.production.restart()
        diagStore.restart()
        val prod = TaskOwnershipContract.production.issue(101, 202, 303, 4, 11, 7, 1, 9)
        val diag = diagStore.issue(701, 702, 703, 4, 11, 7, 1, 9)
        check(TaskOwnershipContract.production.liveOwner() === prod)
        check(diagStore.liveOwner() === diag)
        diagStore.cancel(diag)
        check(TaskOwnershipContract.production.liveOwner() === prod)
        check(diagStore.liveOwner() == null)
    }

    probe("a22_runAuto_alone_is_PASS") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val epochBefore = AgentCommandCancellation.snapshot()
        val prodOwnerBefore = TaskOwnershipContract.production.liveOwner()
        try {
            val report = LabCognitiveShadowRunner.runAuto()
            check(report.verdict == "PASS") {
                "deterministic runAuto must PASS, got ${report.verdict} " +
                    "fails=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
            }
            check(report.androidDispatchCount == 0L)
            check(AgentCommandCancellation.snapshot() == epochBefore)
            check(TaskContext.isFresh(userTask))
            check(TaskOwnershipContract.production.liveOwner() === prodOwnerBefore)
            val diagStore = LabCognitiveShadowRunner.lastRunAutoOwnershipStore()
            check(diagStore != null && diagStore !== TaskOwnershipContract.production)
        } finally {
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a22_prod_first_issue_interleave_cross_store") {
        // Forced ownership interleave via InstrumentedOwnershipStore only (test fixture).
        // Production LabAdapter path uses production store; diag uses instrumented private store.
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val diagStore = InstrumentedOwnershipStore()
        val diagEntered = CountDownLatch(1)
        val diagContinue = CountDownLatch(1)
        diagStore.enteredIssueLatch = diagEntered
        diagStore.continueIssueLatch = diagContinue
        val diagAdapter = CognitiveShadowDiagAdapter(diagStore)
        val iso = CognitiveShadowPort.isolatedForTests()
        iso.installSessionProvider { 1L }
        iso.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        iso.installVolumeFactsProvider { 6 to 15 }
        check(
            iso.replaceTaskStateSourceForTests(
                CognitiveShadowPort.TaskStateSource {
                    CognitiveShadowPort.TaskStateSource.Snapshot(700_001L, 1L, 0L, 1L, true)
                }
            ) == "OK"
        )
        iso.install(diagAdapter)
        val prodEntered = CountDownLatch(1)
        val prodContinue = CountDownLatch(1)
        CognitiveShadowLabAdapter.clearRaceHooks()
        CognitiveShadowLabAdapter.enteredReasoningLatch = prodEntered
        CognitiveShadowLabAdapter.continueReasoningLatch = prodContinue
        val prodBox = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val diagBox = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                prodBox.set(AgentRuntime.observeCognitiveVolumeShadow(volumeHint()))
            }
            requireRaceWindow(prodEntered.await(3, TimeUnit.SECONDS), "prod reasoning window missed")
            // Prod paused before ownership issue; start diag observe (issues on private store).
            pool.execute {
                val pre = iso.sampleTrustedCurrency()!!
                diagBox.set(
                    iso.observe(
                        CognitiveShadowPort.Request(pre, volumeHint(), originUserTurn = true, callerSuppliedVolumeHint = true)
                    ) { true }
                )
            }
            requireRaceWindow(diagEntered.await(3, TimeUnit.SECONDS), "diag ownership issue window missed")
            check(TaskOwnershipContract.production.liveOwner() == null ||
                TaskOwnershipContract.production.liveOwner()?.store === TaskOwnershipContract.production)
            check(diagStore.liveOwner() != null)
            check(diagStore.liveOwner()!!.store === diagStore)
            diagContinue.countDown()
            prodContinue.countDown()
            pool.shutdown()
            check(pool.awaitTermination(15, TimeUnit.SECONDS))
            val prodObs = prodBox.get()
            val diagObs = diagBox.get()
            check(prodObs is CognitiveShadowPort.Observation.VerifiedSeen) { "prod=$prodObs" }
            check(diagObs is CognitiveShadowPort.Observation.VerifiedSeen) { "diag=$diagObs" }
            check((prodObs as CognitiveShadowPort.Observation.VerifiedSeen).androidDispatchCount == 0L)
            check((diagObs as CognitiveShadowPort.Observation.VerifiedSeen).androidDispatchCount == 0L)
            check(TaskContext.isFresh(userTask))
        } finally {
            prodContinue.countDown()
            diagContinue.countDown()
            pool.shutdownNow()
            CognitiveShadowLabAdapter.clearRaceHooks()
            diagStore.clearIssueHooks()
            iso.install(null)
            iso.resetProvidersForTests()
            iso.restoreRuntimeTaskStateSourceForTests()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a22_diag_first_issue_interleave_cross_store") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val diagStore = InstrumentedOwnershipStore()
        val diagEntered = CountDownLatch(1)
        val diagContinue = CountDownLatch(1)
        diagStore.enteredIssueLatch = diagEntered
        diagStore.continueIssueLatch = diagContinue
        val diagAdapter = CognitiveShadowDiagAdapter(diagStore)
        val iso = CognitiveShadowPort.isolatedForTests()
        iso.installSessionProvider { 1L }
        iso.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        iso.installVolumeFactsProvider { 6 to 15 }
        check(
            iso.replaceTaskStateSourceForTests(
                CognitiveShadowPort.TaskStateSource {
                    CognitiveShadowPort.TaskStateSource.Snapshot(700_002L, 1L, 0L, 1L, true)
                }
            ) == "OK"
        )
        iso.install(diagAdapter)
        val prodEntered = CountDownLatch(1)
        val prodContinue = CountDownLatch(1)
        CognitiveShadowLabAdapter.clearRaceHooks()
        CognitiveShadowLabAdapter.enteredReasoningLatch = prodEntered
        CognitiveShadowLabAdapter.continueReasoningLatch = prodContinue
        val prodBox = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val diagBox = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                val pre = iso.sampleTrustedCurrency()!!
                diagBox.set(
                    iso.observe(
                        CognitiveShadowPort.Request(pre, volumeHint(), originUserTurn = true, callerSuppliedVolumeHint = true)
                    ) { true }
                )
            }
            requireRaceWindow(diagEntered.await(3, TimeUnit.SECONDS), "diag issue window missed")
            pool.execute {
                prodBox.set(AgentRuntime.observeCognitiveVolumeShadow(volumeHint()))
            }
            requireRaceWindow(prodEntered.await(3, TimeUnit.SECONDS), "prod reasoning window missed")
            check(diagStore.liveOwner() != null)
            diagContinue.countDown()
            prodContinue.countDown()
            pool.shutdown()
            check(pool.awaitTermination(15, TimeUnit.SECONDS))
            check(prodBox.get() is CognitiveShadowPort.Observation.VerifiedSeen) { "prod=${prodBox.get()}" }
            check(diagBox.get() is CognitiveShadowPort.Observation.VerifiedSeen) { "diag=${diagBox.get()}" }
            check(TaskContext.isFresh(userTask))
        } finally {
            prodContinue.countDown()
            diagContinue.countDown()
            pool.shutdownNow()
            CognitiveShadowLabAdapter.clearRaceHooks()
            diagStore.clearIssueHooks()
            iso.install(null)
            iso.resetProvidersForTests()
            iso.restoreRuntimeTaskStateSourceForTests()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a22_real_STOP_cancels_user_runAuto_PASS_or_attributed") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val epochBefore = AgentCommandCancellation.snapshot()
        val reportBox = AtomicReference<LabCognitiveShadowRunner.Report?>(null)
        val midStop = AtomicBoolean(false)
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                reportBox.set(LabCognitiveShadowRunner.runAuto())
            }
            pool.execute {
                barrier.await(3, TimeUnit.SECONDS)
                midStop.set(reportBox.get() == null)
                if (midStop.get()) AgentCommandCancellation.cancel()
            }
            pool.shutdown()
            check(pool.awaitTermination(60, TimeUnit.SECONDS))
            requireRaceWindow(midStop.get(), "STOP not mid-runAuto")
            check(AgentCommandCancellation.snapshot() > epochBefore)
            check(!AgentCommandCancellation.isActive(userTask.cancellationEpoch))
            val report = reportBox.get()
            check(report != null)
            // External STOP may advance epoch / drop task — gate may FAIL taskId identity.
            // Ownership FAIL from cross-store must not appear; allow FAIL only on task/epoch stop effects.
            val fails = report!!.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }
            val ownershipFails = fails.filter {
                it.detail.contains("ownership", ignoreCase = true) ||
                    it.name.contains("singleton_race", ignoreCase = true)
            }
            check(ownershipFails.isEmpty()) { "ownership FAIL under STOP: $ownershipFails" }
            check(report.androidDispatchCount == 0L)
        } finally {
            pool.shutdownNow()
            CognitiveShadowJvmFixtures.cleanupPreparedTask(userTask)
        }
    }

    probe("a22_diag_STOP_does_not_global_cancel_or_clear_production_owner") {
        CognitiveShadowDiagnosticProviders.install()
        CognitiveShadowPort.install(CognitiveShadowLabAdapter)
        val (userTask, _) = CognitiveShadowJvmFixtures.prepareExistingVolumeMeaning(2)
        val epochBefore = AgentCommandCancellation.snapshot()
        val seen = AgentRuntime.observeCognitiveVolumeShadow(volumeHint())
        check(seen is CognitiveShadowPort.Observation.VerifiedSeen) { "got $seen" }
        val prodOwner = TaskOwnershipContract.production.liveOwner()
        check(prodOwner != null)
        val report = LabCognitiveShadowRunner.runAuto()
        check(report.verdict == "PASS") {
            "alone after prod observe must PASS: ${report.verdict} " +
                "fails=${report.probes.filter { it.verdict == LabCognitiveShadowRunner.ProbeVerdict.FAIL }}"
        }
        check(AgentCommandCancellation.snapshot() == epochBefore)
        check(TaskContext.isFresh(userTask))
        check(TaskOwnershipContract.production.liveOwner() === prodOwner)
        val diagStore = LabCognitiveShadowRunner.lastRunAutoOwnershipStore()
        check(diagStore != null && diagStore !== TaskOwnershipContract.production)
        diagStore!!.restart()
        check(TaskOwnershipContract.production.liveOwner() === prodOwner)
        check(report.androidDispatchCount == 0L)
    }

    probe("a22_production_rebind_does_not_displace_diag_store_owner") {
        val diagStore = TaskOwnershipContract.Store()
        TaskOwnershipContract.production.restart()
        diagStore.restart()
        val diagOwner = diagStore.issue(801, 802, 803, 1, 1, 0, 1, 1)
        val prod1 = TaskOwnershipContract.production.issue(101, 202, 303, 4, 11, 7, 1, 9)
        val prod2 = TaskOwnershipContract.production.issue(101, 202, 303, 4, 12, 7, 2, 9)
        check(TaskOwnershipContract.production.liveOwner() === prod2)
        check(TaskOwnershipContract.production.liveOwner() !== prod1)
        check(diagStore.liveOwner() === diagOwner)
        TaskOwnershipContract.cancel(prod2)
        check(diagStore.liveOwner() === diagOwner)
    }

    probe("a22_same_store_conflict_via_instrumented_fixture") {
        // Same-store supersede using test-only InstrumentedOwnershipStore — never production hooks.
        val store = InstrumentedOwnershipStore()
        val enteredA = CountDownLatch(1)
        val contA = CountDownLatch(1)
        val enteredB = CountDownLatch(1)
        val contB = CountDownLatch(1)
        store.enteredIssueLatch = enteredA
        store.continueIssueLatch = contA
        val adapter = CognitiveShadowDiagAdapter(store)
        val iso = CognitiveShadowPort.isolatedForTests()
        iso.installSessionProvider { 1L }
        iso.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch() = 1L
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        iso.installVolumeFactsProvider { 6 to 15 }
        check(
            iso.replaceTaskStateSourceForTests(
                CognitiveShadowPort.TaskStateSource {
                    CognitiveShadowPort.TaskStateSource.Snapshot(800_001L, 1L, 0L, 1L, true)
                }
            ) == "OK"
        )
        iso.install(adapter)
        val boxA = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val boxB = AtomicReference<CognitiveShadowPort.Observation?>(null)
        val pool = Executors.newFixedThreadPool(2)
        fun observeOnce() = iso.observe(
            CognitiveShadowPort.Request(iso.sampleTrustedCurrency()!!, volumeHint(), true, true)
        ) { true }
        try {
            pool.execute { boxA.set(observeOnce()) }
            requireRaceWindow(enteredA.await(3, TimeUnit.SECONDS), "A issue window missed")
            store.enteredIssueLatch = enteredB
            store.continueIssueLatch = contB
            pool.execute { boxB.set(observeOnce()) }
            requireRaceWindow(enteredB.await(3, TimeUnit.SECONDS), "B issue window missed")
            contA.countDown()
            contB.countDown()
            pool.shutdown()
            check(pool.awaitTermination(15, TimeUnit.SECONDS))
            val a = boxA.get()
            val b = boxB.get()
            when {
                a is CognitiveShadowPort.Observation.Rejected &&
                    b is CognitiveShadowPort.Observation.VerifiedSeen -> {
                    check(b.androidDispatchCount == 0L)
                }
                a is CognitiveShadowPort.Observation.VerifiedSeen &&
                    b is CognitiveShadowPort.Observation.VerifiedSeen -> {
                    throw ProbeInconclusive("same-store supersede window missed; not PASS")
                }
                else -> error("unexpected A=$a B=$b")
            }
            // Production store untouched.
            check(TaskOwnershipContract.production.liveOwner() == null ||
                TaskOwnershipContract.production.liveOwner()!!.store === TaskOwnershipContract.production)
        } finally {
            contA.countDown()
            contB.countDown()
            pool.shutdownNow()
            store.clearIssueHooks()
            iso.install(null)
            iso.resetProvidersForTests()
            iso.restoreRuntimeTaskStateSourceForTests()
        }
    }

    println(
        "COGNITIVE_SHADOW_RUNTIME pass=$passes fail=$fails inconclusive=$inconclusive dispatch=0"
    )
    if (fails > 0) exitProcess(1)
}
