package io.jarvis.mobile.cell07

interface MemoryLifecycle {
    fun state(): MemoryState
}

enum class MemoryState {
    ON,
    OFF,
    DELETING
}
