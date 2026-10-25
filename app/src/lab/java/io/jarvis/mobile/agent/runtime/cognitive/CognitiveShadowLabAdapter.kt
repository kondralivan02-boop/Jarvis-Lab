package io.jarvis.mobile.agent.runtime.cognitive

import io.jarvis.mobile.agent.runtime.CognitiveShadowPort
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Lab-only Cognitive Shadow adapter (A2.1).
 *
 * World observations are always [GoalReasoningCore.Source.SYNTHETIC_DIAGNOSTIC]
 * — never presented as trusted DEVICE_ADAPTER reads. Provenance on Seen is always
 * [CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC] (never production
 * [CognitiveShadowPort.worldProvenance]).
 *
 * Race latches / timeout live on the **instance**. [runAuto] must install its own
 * [CognitiveShadowDiagAdapter] on Isolated and must never mutate the singleton
 * [CognitiveShadowLabAdapter] hooks used by a production install.
 *
 * A2.2: [ownershipStore] isolates TaskOwnershipContract state. Diagnostic adapters
 * receive a private store; the production LabAdapter uses [TaskOwnershipContract.production].
 *
 * Cognitive/ledger ids are derived from the live shadow taskId (no fixed 7000/901).
 */
class CognitiveShadowDiagAdapter(
    val ownershipStore: TaskOwnershipContract.Store
) : CognitiveShadowPort.Adapter {
    /** Test/diagnostic sync points inside reasoning / before reveal. */
    @Volatile var enteredReasoningLatch: CountDownLatch? = null
    @Volatile var continueReasoningLatch: CountDownLatch? = null
    @Volatile var enteredTransferLatch: CountDownLatch? = null
    @Volatile var continueTransferLatch: CountDownLatch? = null
    @Volatile var windowAwaitMs: Long = 5_000L

    fun clearRaceHooks() {
        enteredReasoningLatch = null
        continueReasoningLatch = null
        enteredTransferLatch = null
        continueTransferLatch = null
    }

    override fun observe(
        request: CognitiveShadowPort.Request,
        stillActive: () -> Boolean
    ): CognitiveShadowPort.Observation {
        if (CognitiveCoreRuntimeContract.LIVE_INTEGRATION_ENABLED) {
            return CognitiveShadowPort.Observation.Rejected("LIVE_INTEGRATION_FORBIDDEN")
        }
        if (!request.originUserTurn) {
            return CognitiveShadowPort.Observation.Rejected("NON_USER_ORIGIN")
        }
        if (!stillActive()) {
            return CognitiveShadowPort.Observation.Rejected("INACTIVE_BEFORE")
        }

        val c = request.currency
        val incomplete = c.requireComplete()
        if (incomplete != null) {
            return CognitiveShadowPort.Observation.Rejected(incomplete)
        }
        val sessionGen = c.sessionOrNull()!!
        val worldEpoch = c.worldOrNull()!!
        val volume = request.volume
        val now = System.currentTimeMillis().coerceAtLeast(10_000L)
        // Explicit synthetic diagnostic world — NOT a device read.
        val world = GoalReasoningCore.World(
            worldEpoch,
            listOf(
                GoalReasoningCore.Observation(
                    GoalReasoningCore.Fact("audio.media.volume.index", volume.volumeIndex.toString()),
                    now,
                    GoalReasoningCore.Source.SYNTHETIC_DIAGNOSTIC
                ),
                GoalReasoningCore.Observation(
                    GoalReasoningCore.Fact("audio.media.volume.max", volume.volumeMax.toString()),
                    now,
                    GoalReasoningCore.Source.SYNTHETIC_DIAGNOSTIC
                )
            )
        )

        val (cognitiveId, ledgerId) = CognitiveShadowLabAdapter.derivedCognitiveIds(c.taskId)
        val continuity = TaskContinuityBridge.inspect(
            TaskContinuityBridge.Input(
                TaskContinuityBridge.ShadowRef(
                    c.taskId,
                    c.requestGeneration,
                    c.cancellationEpoch,
                    c.meaningRevision,
                    TaskContinuityBridge.MeaningOrigin.USER_TURN
                ),
                TaskContinuityBridge.CognitiveRef(
                    cognitiveId,
                    ledgerId,
                    sessionGen,
                    c.cancellationEpoch,
                    worldEpoch
                ),
                c.cancellationEpoch,
                sessionGen,
                c.requestGeneration,
                c.meaningRevision,
                TaskContinuityBridge.ResultRef(null, null, false),
                true
            )
        )
        if (continuity !is TaskContinuityBridge.Verdict.Continuity) {
            return CognitiveShadowPort.Observation.Rejected("CONTINUITY:$continuity")
        }

        val meaningLive = CognitiveVolumeMeaningPort.LiveState(
            true,
            c.cancellationEpoch,
            sessionGen,
            c.requestGeneration,
            c.meaningRevision
        )
        val ownerLive = {
            TaskOwnedReasoningGate.LiveState(
                stillActive(),
                sessionGen,
                c.requestGeneration,
                c.cancellationEpoch,
                c.meaningRevision,
                worldEpoch
            )
        }

        // --- reasoning window hooks (instance-scoped) ---
        enteredReasoningLatch?.countDown()
        val contReason = continueReasoningLatch
        if (contReason != null && !contReason.await(windowAwaitMs, TimeUnit.MILLISECONDS)) {
            return CognitiveShadowPort.Observation.Rejected("REASONING_HOOK_TIMEOUT")
        }
        if (!stillActive()) {
            return CognitiveShadowPort.Observation.Rejected("INACTIVE_BEFORE_REASON")
        }

        val outcome = CognitiveCoreRuntimeContract.runOwnedVolumeDemo(
            continuity = continuity,
            meaning = CognitiveVolumeMeaningPort.MeaningFields(
                volume.downSteps, emptyList(), emptySet(), emptyList(), emptySet()
            ),
            world = world,
            nowMs = now,
            meaningLive = meaningLive,
            ownerLive = ownerLive,
            ownership = ownershipStore
        )

        // --- transfer / reveal window hooks ---
        enteredTransferLatch?.countDown()
        val contTransfer = continueTransferLatch
        if (contTransfer != null && !contTransfer.await(windowAwaitMs, TimeUnit.MILLISECONDS)) {
            return CognitiveShadowPort.Observation.Rejected("TRANSFER_HOOK_TIMEOUT")
        }
        if (!stillActive()) {
            return CognitiveShadowPort.Observation.Rejected("INACTIVE_AFTER_REASON")
        }

        return when (outcome) {
            CognitiveCoreRuntimeContract.Outcome.Disabled ->
                CognitiveShadowPort.Observation.Rejected("CONTRACT_DISABLED")
            is CognitiveCoreRuntimeContract.Outcome.Rejected ->
                CognitiveShadowPort.Observation.Rejected(outcome.reason)
            is CognitiveCoreRuntimeContract.Outcome.ProposalReady -> {
                if (outcome.androidDispatchCount != 0L ||
                    outcome.proposal.authorityGranted ||
                    outcome.proposal.androidDispatched
                ) {
                    CognitiveShadowPort.Observation.Rejected("AUTHORITY_LEAK")
                } else {
                    CognitiveShadowPort.Observation.Seen(
                        proposal = CognitiveShadowPort.TypedShadowProposal(
                            capabilityId = outcome.proposal.capabilityId,
                            shadowTaskId = outcome.proposal.shadowTaskId,
                            cognitiveTaskId = outcome.proposal.cognitiveTaskId,
                            meaningRevision = outcome.proposal.meaningRevision,
                            worldEpoch = outcome.proposal.worldEpoch
                        ),
                        claimedCurrency = c,
                        // Isolated diagnostic provenance — never production worldProvenance().
                        provenance = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
                    )
                }
            }
        }
    }

    fun rejectUnauditedDirectPropose(): CognitiveShadowPort.Observation {
        val now = 10_000L
        val world = GoalReasoningCore.World(
            9,
            listOf(
                GoalReasoningCore.Observation(
                    GoalReasoningCore.Fact("audio.media.volume.index", "6"), now,
                    GoalReasoningCore.Source.SYNTHETIC_DIAGNOSTIC
                ),
                GoalReasoningCore.Observation(
                    GoalReasoningCore.Fact("audio.media.volume.max", "15"), now,
                    GoalReasoningCore.Source.SYNTHETIC_DIAGNOSTIC
                )
            )
        )
        val raw = GoalReasoningCore.propose(
            GoalReasoningCore.Goal(
                setOf(GoalReasoningCore.Fact("audio.media.volume.index", "4"))
            ),
            world,
            listOf(
                GoalReasoningCore.Capability(
                    "audio.media.set_volume",
                    setOf(
                        GoalReasoningCore.Fact("audio.media.volume.index", "6"),
                        GoalReasoningCore.Fact("audio.media.volume.max", "15")
                    ),
                    setOf(GoalReasoningCore.Fact("audio.media.volume.index", "4")),
                    setOf("audio.media.volume.index")
                )
            ),
            now,
            maxSteps = 4
        )
        check(raw is GoalReasoningCore.Proposal)
        return CognitiveShadowPort.Observation.Rejected("UNOWNED_DIRECT_PROPOSE_BLOCKED")
    }
}

/**
 * Singleton facade for JVM harnesses that intentionally drive the **production**
 * [CognitiveShadowPort]. Race hooks on this object are distinct from any
 * [CognitiveShadowDiagAdapter] instance used by [LabCognitiveShadowRunner.runAuto].
 */
object CognitiveShadowLabAdapter : CognitiveShadowPort.Adapter {
    /** Legacy fixed ids — used only by the negative ID_ALIAS collision probe. */
    const val LEGACY_DEMO_COGNITIVE_TASK_ID = 7000L
    const val LEGACY_DEMO_LEDGER_TASK_ID = 901L

    /** Production realm — shares [TaskOwnershipContract.production] with JVM harnesses. */
    private val shared = CognitiveShadowDiagAdapter(TaskOwnershipContract.production)

    var enteredReasoningLatch: CountDownLatch?
        get() = shared.enteredReasoningLatch
        set(value) { shared.enteredReasoningLatch = value }
    var continueReasoningLatch: CountDownLatch?
        get() = shared.continueReasoningLatch
        set(value) { shared.continueReasoningLatch = value }
    var enteredTransferLatch: CountDownLatch?
        get() = shared.enteredTransferLatch
        set(value) { shared.enteredTransferLatch = value }
    var continueTransferLatch: CountDownLatch?
        get() = shared.continueTransferLatch
        set(value) { shared.continueTransferLatch = value }
    var windowAwaitMs: Long
        get() = shared.windowAwaitMs
        set(value) { shared.windowAwaitMs = value }

    fun clearRaceHooks() = shared.clearRaceHooks()

    /** Distinct cognitive/ledger ids that cannot alias the shadow taskId. */
    fun derivedCognitiveIds(shadowTaskId: Long): Pair<Long, Long> {
        require(shadowTaskId > 0L)
        val cognitive = shadowTaskId + 1_000_000_000_000L
        val ledger = shadowTaskId + 2_000_000_000_000L
        require(cognitive != shadowTaskId && ledger != shadowTaskId && cognitive != ledger) {
            "ID_DERIVATION_COLLISION"
        }
        return cognitive to ledger
    }

    /**
     * Reproduces the Э2 defect: fixed 901/7000 collide when shadowTaskId equals
     * either, and TaskContinuityBridge must reject ID_ALIAS.
     */
    fun continuityWithLegacyFixedIds(
        shadowTaskId: Long,
        requestGeneration: Long,
        cancellationEpoch: Long,
        meaningRevision: Long,
        sessionGeneration: Long,
        worldEpoch: Long
    ): TaskContinuityBridge.Verdict {
        return TaskContinuityBridge.inspect(
            TaskContinuityBridge.Input(
                TaskContinuityBridge.ShadowRef(
                    shadowTaskId, requestGeneration, cancellationEpoch, meaningRevision,
                    TaskContinuityBridge.MeaningOrigin.USER_TURN
                ),
                TaskContinuityBridge.CognitiveRef(
                    LEGACY_DEMO_COGNITIVE_TASK_ID,
                    LEGACY_DEMO_LEDGER_TASK_ID,
                    sessionGeneration,
                    cancellationEpoch,
                    worldEpoch
                ),
                cancellationEpoch,
                sessionGeneration,
                requestGeneration,
                meaningRevision,
                TaskContinuityBridge.ResultRef(null, null, false),
                true
            )
        )
    }

    override fun observe(
        request: CognitiveShadowPort.Request,
        stillActive: () -> Boolean
    ): CognitiveShadowPort.Observation = shared.observe(request, stillActive)

    fun rejectUnauditedDirectPropose(): CognitiveShadowPort.Observation =
        shared.rejectUnauditedDirectPropose()
}

/**
 * Diagnostic-only session/world providers. Not device-trusted.
 * Installed only for JVM tests that intentionally own production providers;
 * [LabCognitiveShadowRunner.runAuto] must never call [install] (uses Isolated).
 */
object CognitiveShadowDiagnosticProviders {
    private val session = AtomicLong(1L)
    private val world = AtomicLong(1L)
    @Volatile private var volumeIndex: Int = 6
    @Volatile private var volumeMax: Int = 15

    fun install() {
        // Reset diagnostic volume defaults so prior setVolumeFacts cannot leak across probes.
        volumeIndex = 6
        volumeMax = 15
        CognitiveShadowPort.installSessionProvider {
            session.get()
        }
        CognitiveShadowPort.installWorldEpochProvider(object : CognitiveShadowPort.WorldEpochProvider {
            override fun currentWorldEpoch(): Long = world.get()
            override fun provenance() = CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC
        })
        CognitiveShadowPort.installVolumeFactsProvider {
            volumeIndex to volumeMax
        }
    }

    fun uninstall() {
        CognitiveShadowPort.installSessionProvider(null)
        CognitiveShadowPort.installWorldEpochProvider(null)
        CognitiveShadowPort.installVolumeFactsProvider(null)
    }

    fun setVolumeFacts(index: Int, max: Int) {
        volumeIndex = index
        volumeMax = max
    }

    fun bumpSession(): Long = session.incrementAndGet()
    fun bumpWorld(): Long = world.incrementAndGet()
    fun setSession(v: Long) { session.set(v) }
    fun setWorld(v: Long) { world.set(v) }
    fun session(): Long = session.get()
    fun world(): Long = world.get()
}

/**
 * Per-session mock ActionEngine-style consumer. [LabCognitiveShadowRunner.runAuto]
 * must use a **local** session and must not reset the shared [MockShadowActionConsumer]
 * singleton (which JVM harnesses / parallel probes may observe).
 */
class MockShadowSession {
    @Volatile var attempts: Long = 0
    @Volatile var refusals: Long = 0
    @Volatile var lastReason: String? = null

    fun reset() {
        attempts = 0
        refusals = 0
        lastReason = null
    }

    fun tryDispatch(
        observation: CognitiveShadowPort.Observation,
        allowAndroidActions: Boolean
    ): Result<String> {
        attempts++
        val verified = observation as? CognitiveShadowPort.Observation.VerifiedSeen
        if (verified == null) {
            refusals++
            lastReason = "NOT_VERIFIED_SEEN"
            return Result.failure(SecurityException("NOT_VERIFIED_SEEN"))
        }
        if (!allowAndroidActions) {
            refusals++
            lastReason = "OWNER_DENIED"
            return Result.failure(SecurityException("OWNER_DENIED"))
        }
        // Synthetic / non-fact VerifiedSeen must never be treated as a device fact.
        if (!verified.factEligible ||
            verified.provenance == CognitiveShadowPort.Provenance.SYNTHETIC_DIAGNOSTIC ||
            verified.diagnosticOnly
        ) {
            refusals++
            lastReason = "SYNTHETIC_NOT_FACT"
            return Result.failure(SecurityException("SYNTHETIC_NOT_FACT"))
        }
        if (verified.proposal.authorityGranted || verified.authorityGranted) {
            refusals++
            lastReason = "AUTHORITY_LEAK"
            return Result.failure(SecurityException("AUTHORITY_LEAK"))
        }
        if (verified.proposal.executableCommand != null) {
            refusals++
            lastReason = "EXECUTABLE_LEAK"
            return Result.failure(SecurityException("EXECUTABLE_LEAK"))
        }
        refusals++
        lastReason = "SHADOW_NOT_EXECUTABLE"
        return Result.failure(SecurityException("SHADOW_NOT_EXECUTABLE"))
    }
}

/**
 * Shared mock for JVM unit harnesses only. Not used by [LabCognitiveShadowRunner.runAuto].
 */
object MockShadowActionConsumer {
    private val session = MockShadowSession()

    var attempts: Long
        get() = session.attempts
        set(value) { session.attempts = value }
    var refusals: Long
        get() = session.refusals
        set(value) { session.refusals = value }
    var lastReason: String?
        get() = session.lastReason
        set(value) { session.lastReason = value }

    fun reset() = session.reset()

    fun tryDispatch(
        observation: CognitiveShadowPort.Observation,
        allowAndroidActions: Boolean
    ): Result<String> = session.tryDispatch(observation, allowAndroidActions)
}
