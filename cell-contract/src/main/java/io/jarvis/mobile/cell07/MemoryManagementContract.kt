package io.jarvis.mobile.cell07

/**
 * Privileged memory management boundary.
 *
 * Separate from read access.
 */
interface MemoryManagementContract {
    /** Confirmation is always compare-and-swap; callers must supply the version they saw. */
    suspend fun confirm(candidateId: String, expectedVersion: Long): Boolean
    suspend fun revoke(recordId: String): Boolean
    suspend fun delete(recordId: String): Boolean
    suspend fun wipe(): Boolean
}
