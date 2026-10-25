package io.jarvis.mobile.agent

import java.util.concurrent.CancellationException

/**
 * Fail-closed inspection of the current Android target before an action or approval.
 * This is not an operation permit, retry or confirmation. No exception text,
 * screen data or action arguments are persisted; reason codes are allowlisted.
 */
object OperationPreflight {
    enum class Denial(val traceCode: Int) {
        SECURITY(1), SENSITIVE_WINDOW(2), NO_WINDOW(3),
        UNKNOWN_TARGET(4), WINDOW_CHANGED(5), OTHER(6)
    }

    sealed class Decision<out T> {
        data class Ready<T>(val value: T) : Decision<T>()
        data class Blocked(val denial: Denial) : Decision<Nothing>()
        object Cancelled : Decision<Nothing>()
    }

    fun <T> inspect(isActive: () -> Boolean, snapshot: () -> T): Decision<T> {
        if (!isActive()) return Decision.Cancelled
        return try {
            val value = snapshot()
            if (isActive()) Decision.Ready(value) else Decision.Cancelled
        } catch (_: CancellationException) {
            Decision.Cancelled
        } catch (_: SecurityException) {
            if (isActive()) Decision.Blocked(Denial.SECURITY) else Decision.Cancelled
        } catch (error: IllegalStateException) {
            if (!isActive()) return Decision.Cancelled
            val denial = when (error.message) {
                "OPERATION_SENSITIVE_WINDOW" -> Denial.SENSITIVE_WINDOW
                "OPERATION_NO_WINDOW" -> Denial.NO_WINDOW
                "OPERATION_UNKNOWN_TARGET" -> Denial.UNKNOWN_TARGET
                "OPERATION_WINDOW_CHANGED" -> Denial.WINDOW_CHANGED
                else -> Denial.OTHER
            }
            Decision.Blocked(denial)
        }
    }
}
