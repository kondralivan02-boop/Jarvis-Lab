package io.jarvis.mobile.cell07

/**
 * Explicit user instructions are separated from general memory.
 * They require their own controlled path.
 */
interface UserInstructionProvider {
    suspend fun listInstructions(): List<UserInstruction>
}

data class UserInstruction(
    val id: String,
    val content: String,
    val confirmed: Boolean
)
