package io.jarvis.mobile.cell07

/**
 * Bridge boundary between Jarvis and CELL.
 * CELL provides controlled context only.
 */
interface JarvisCellBridge {
    suspend fun requestContext(
        request: ContextRequest
    ): ContextResponse
}

data class ContextRequest(
    val scope: MemoryScope,
    val projectId: String? = null
)

data class ContextResponse(
    val status: MemoryResultStatus,
    val records: List<MemoryRecord> = emptyList()
)

/** Availability only; never an execution authorization. */
enum class MemoryResultStatus { AVAILABLE, EMPTY, OFF, UNAVAILABLE }
