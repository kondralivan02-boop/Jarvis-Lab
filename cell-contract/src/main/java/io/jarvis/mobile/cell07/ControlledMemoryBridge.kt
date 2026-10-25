package io.jarvis.mobile.cell07

/**
 * Research-only read bridge. No management, permission or Android dependencies.
 * The consumer must still recheck the captured epoch at its publication boundary.
 */
class ControlledMemoryBridge(
    private val provider: MemoryProvider,
    private val lifecycle: MemoryBridgeLifecycle,
    policy: MemoryBridgePolicy = DefaultMemoryBridgePolicy
) : MemoryBridgeContract {
    private val validator = MemoryBridgeValidator(lifecycle, policy)

    override suspend fun requestContext(query: MemoryQuery): MemoryResult {
        require(query.limit > 0)
        val generation = lifecycle.currentGeneration()
        if (!lifecycle.isContextAvailable()) return MemoryResult.Off
        val result = try { provider.query(query) } catch (_: Exception) { MemoryResult.Unavailable }
        if (!lifecycle.isContextAvailable()) return MemoryResult.Off
        if (generation != lifecycle.currentGeneration()) return MemoryResult.Unavailable
        if (result !is MemoryResult.Available) return result
        val records = result.records.filter { validator.validate(it, generation) }.take(query.limit)
        if (!lifecycle.isContextAvailable()) return MemoryResult.Off
        if (generation != lifecycle.currentGeneration()) return MemoryResult.Unavailable
        return if (records.isEmpty()) MemoryResult.Empty else MemoryResult.Available(records.toList())
    }
}
