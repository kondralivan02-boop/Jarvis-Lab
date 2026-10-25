package io.jarvis.mobile.cell07

/**
 * Management boundary for user-confirmed instructions.
 * Read access and modification access remain separated.
 */
interface MemoryInstructionManager {
    suspend fun propose(content: String): String
    suspend fun confirm(candidateId: String, expectedVersion: Long)
    suspend fun revoke(instructionId: String)
}
