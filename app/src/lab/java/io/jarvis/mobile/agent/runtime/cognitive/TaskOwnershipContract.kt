package io.jarvis.mobile.agent.runtime.cognitive

/**
 * Lab-only owner binding for one user task. Consistency envelope only — not
 * authentication, permission, a planner, or an Android execution gate.
 *
 * A2 stabilization: ownership state lives in a [Store]. The [production] store is
 * the sole live production realm (exactly one live owner). Diagnostic Isolated
 * adapters receive a **separate** [Store] passed **explicitly** into the gate /
 * [CognitiveCoreRuntimeContract] path — never chosen via ThreadLocal or silent
 * fallback. Model / CELL / reasoning still grant no Android authority.
 *
 * Within one store: at most one binding is live; re-issue supersedes; cancel drops
 * that store's slot. [restart] clears the live slot but never rewinds
 * [Identity.ownerGeneration].
 */
object TaskOwnershipContract {
    const val LIVE_INTEGRATION_ENABLED: Boolean = false

    data class Identity(
        val shadowTaskId: Long,
        val cognitiveTaskId: Long,
        val ledgerTaskId: Long,
        val sessionGeneration: Long,
        /** TaskContext freshness token. Distinct from sessionGeneration. */
        val requestGeneration: Long,
        val cancellationEpoch: Long,
        val meaningRevision: Long,
        val worldEpoch: Long,
        val ownerGeneration: Long
    ) {
        init {
            require(shadowTaskId > 0 && cognitiveTaskId > 0 && ledgerTaskId > 0)
            require(
                shadowTaskId != cognitiveTaskId && shadowTaskId != ledgerTaskId &&
                    cognitiveTaskId != ledgerTaskId
            )
            require(
                sessionGeneration >= 0 && requestGeneration > 0 &&
                    cancellationEpoch >= 0 && meaningRevision > 0 && worldEpoch > 0
            )
            require(ownerGeneration > 0)
        }
    }

    /**
     * Per-realm ownership slot. Open so JVM test fixtures may subclass to add
     * synchronization hooks — production [Store] instances used by Lab runtime
     * carry **no** issue-blocking latches.
     */
    open class Store {
        private var nextOwnerGeneration = 0L
        private var live: Binding? = null
        private val gate = Any()

        fun liveOwner(): Binding? = synchronized(gate) { live }

        open fun issue(
            shadowTaskId: Long,
            cognitiveTaskId: Long,
            ledgerTaskId: Long,
            sessionGeneration: Long,
            requestGeneration: Long,
            cancellationEpoch: Long,
            meaningRevision: Long,
            worldEpoch: Long
        ): Binding {
            check(!LIVE_INTEGRATION_ENABLED) { "LIVE_INTEGRATION_DISABLED" }
            synchronized(gate) {
                val generation = ++nextOwnerGeneration
                val binding = Binding.create(
                    Identity(
                        shadowTaskId, cognitiveTaskId, ledgerTaskId,
                        sessionGeneration, requestGeneration, cancellationEpoch,
                        meaningRevision, worldEpoch, generation
                    ),
                    this
                )
                live = binding
                return binding
            }
        }

        fun cancel(binding: Binding) {
            synchronized(gate) {
                if (live === binding) live = null
            }
        }

        fun restart() {
            synchronized(gate) { live = null }
        }
    }

    /** Sole production ownership realm (user / [CognitiveShadowLabAdapter]). */
    val production: Store = Store()

    class Binding private constructor(
        val identity: Identity,
        internal val store: Store
    ) {
        val authorityGranted: Boolean get() = false
        val deviceEffectVerified: Boolean get() = false
        val taskCompleted: Boolean get() = false
        val androidDispatched: Boolean get() = false

        fun current(
            active: Boolean,
            sessionGeneration: Long,
            requestGeneration: Long,
            cancellationEpoch: Long,
            meaningRevision: Long,
            worldEpoch: Long
        ): Boolean {
            val live = store.liveOwner() ?: return false
            return live === this &&
                active &&
                sessionGeneration == identity.sessionGeneration &&
                requestGeneration == identity.requestGeneration &&
                cancellationEpoch == identity.cancellationEpoch &&
                meaningRevision == identity.meaningRevision &&
                worldEpoch == identity.worldEpoch
        }

        companion object {
            internal fun create(identity: Identity, store: Store): Binding =
                Binding(identity, store)
        }
    }

    // --- Production-realm convenience (explicit production only; not a fallback) ---

    fun liveOwner(): Binding? = production.liveOwner()

    fun issue(
        shadowTaskId: Long,
        cognitiveTaskId: Long,
        ledgerTaskId: Long,
        sessionGeneration: Long,
        requestGeneration: Long,
        cancellationEpoch: Long,
        meaningRevision: Long,
        worldEpoch: Long
    ): Binding = production.issue(
        shadowTaskId, cognitiveTaskId, ledgerTaskId,
        sessionGeneration, requestGeneration, cancellationEpoch,
        meaningRevision, worldEpoch
    )

    fun cancel(binding: Binding) {
        binding.store.cancel(binding)
    }

    fun restart() {
        production.restart()
    }
}
