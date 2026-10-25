package io.jarvis.mobile.cell07

/**
 * Lifecycle boundary for Jarvis <-> CELL bridge.
 *
 * A bridge result is valid only for the lifecycle generation in which
 * it was requested. OFF, DELETE or WIPE must invalidate pending results.
 */
interface MemoryBridgeLifecycle {
    fun currentGeneration(): Long

    fun isContextAvailable(): Boolean

    fun invalidateContext()
}
