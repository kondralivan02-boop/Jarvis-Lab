package io.jarvis.mobile.storage

/** Build acknowledgement is independent of conversation, auth and owner storage. */
class ConversationUpdateGate(
    private val readBuild: () -> String?,
    private val writeBuild: (String) -> Unit
) {
    enum class Choice { CLEAR, KEEP, DISMISS }

    fun onLaunch(build: String, hasHistory: Boolean): Boolean {
        if (readBuild() == build) return false
        // Acknowledge before showing so recreation/dismissal cannot repeat it.
        writeBuild(build)
        return hasHistory
    }

    fun respond(choice: Choice, clearConversation: () -> Unit) {
        if (choice == Choice.CLEAR) clearConversation()
    }
}
