package io.jarvis.mobile.cell07

/**
 * In-memory epoch for the isolated harness; not a persistence or authorization gate.
 * Requests must capture their epoch before querying and recheck before publication.
 */
class MemoryContextGenerationGuard(
    private var generation: Long = 0L
) : MemoryBridgeLifecycle {
    private var state: MemoryState = MemoryState.OFF

    @Synchronized override fun currentGeneration(): Long = generation
    @Synchronized override fun isContextAvailable(): Boolean = state == MemoryState.ON
    @Synchronized override fun invalidateContext() { generation = Math.addExact(generation, 1L) }

    @Synchronized fun disable() {
        state = MemoryState.OFF
        invalidateContext()
    }

    @Synchronized fun beginDelete() {
        state = MemoryState.DELETING
        invalidateContext()
    }

    @Synchronized fun beginWipe() { beginDelete() }

    /** Storage deletion must complete before the trusted adapter calls this. */
    @Synchronized fun finishDeletion() {
        check(state == MemoryState.DELETING)
        state = MemoryState.OFF
    }

    @Synchronized fun enable() {
        check(state != MemoryState.DELETING) { "Deletion is still in progress" }
        if (state != MemoryState.ON) {
            invalidateContext()
            state = MemoryState.ON
        }
    }

    @Synchronized fun isGenerationValid(requestGeneration: Long): Boolean =
        requestGeneration == generation && state == MemoryState.ON
}
