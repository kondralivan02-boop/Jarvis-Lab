package io.jarvis.mobile.cell07

interface MemoryProvider {
    suspend fun query(request: MemoryQuery): MemoryResult
}
