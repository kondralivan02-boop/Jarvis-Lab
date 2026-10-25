package io.jarvis.mobile.cell07

/**
 * Policy boundary before context reaches Jarvis reasoning.
 */
interface MemoryBridgePolicy {
    fun canExpose(record: MemoryRecord): Boolean
}

object DefaultMemoryBridgePolicy : MemoryBridgePolicy {
    override fun canExpose(record: MemoryRecord): Boolean {
        return record.status == MemoryStatus.CONFIRMED
    }
}
