package io.jarvis.mobile.cell07

/**
 * Boundary between Jarvis reasoning and CELL memory.
 *
 * CELL provides controlled context only.
 */
interface MemoryBridgeContract {
    suspend fun requestContext(query: MemoryQuery): MemoryResult
}
