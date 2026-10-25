package io.jarvis.mobile.cell07

/**
 * Controls CELL availability.
 *
 * CELL can be disabled without disabling Jarvis.
 * Disabled memory must not provide context.
 */
interface MemoryModuleControl {
    suspend fun enable()
    suspend fun disable()
    suspend fun status(): MemoryModuleStatus
}

enum class MemoryModuleStatus {
    ENABLED,
    DISABLED,
    UNAVAILABLE
}
