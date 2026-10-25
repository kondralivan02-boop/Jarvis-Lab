package io.jarvis.mobile.storage
class ConversationStore {
    val entries = mutableListOf<Pair<String, String>>()
    fun append(role: String, text: String) { entries.add(role to text) }
    fun asPairs(max: Int) = entries.takeLast(max)
}
