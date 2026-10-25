package io.jarvis.mobile.cell07

/**
 * Validates context before it leaves the CELL boundary.
 *
 * CELL can provide context only.
 * Validation does not grant permission and does not execute actions.
 */
class MemoryBridgeValidator(
    private val lifecycle: MemoryBridgeLifecycle,
    private val policy: MemoryBridgePolicy
) {
    fun validate(
        record: MemoryRecord,
        requestGeneration: Long
    ): Boolean {
        if (!lifecycle.isContextAvailable()) {
            return false
        }

        if (requestGeneration != lifecycle.currentGeneration()) {
            return false
        }

        return record.status == MemoryStatus.CONFIRMED &&
            policy.canExpose(record) &&
            lifecycle.isContextAvailable() &&
            requestGeneration == lifecycle.currentGeneration()
    }
}
