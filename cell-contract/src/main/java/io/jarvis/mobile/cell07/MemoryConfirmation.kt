package io.jarvis.mobile.cell07

/**
 * Confirmation boundary for CELL memory.
 *
 * A candidate is not usable memory until confirmed through a trusted user path.
 * AI may create candidates but cannot confirm them autonomously.
 */
interface MemoryConfirmation {
    suspend fun createCandidate(
        content: String,
        type: MemoryType,
        scope: MemoryScope
    ): MemoryCandidate

    /** Called only by a trusted user adapter; implementations reject version mismatch. */
    suspend fun confirm(candidateId: String, expectedVersion: Long): MemoryRecord

    suspend fun revoke(recordId: String)
}

/**
 * Temporary proposal before user confirmation.
 */
data class MemoryCandidate(
    val id: String,
    val content: String,
    val type: MemoryType,
    val scope: MemoryScope,
    val version: Long = 1
)
