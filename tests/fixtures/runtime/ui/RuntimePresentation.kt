package io.jarvis.mobile.ui
import io.jarvis.mobile.diagnostics.VoiceTaskTrace
object RuntimePresentation {
    var commands = 0
    var results = 0
    var replies = 0
    fun thinking(epoch: Long) = Unit
    fun command(text: String, epoch: Long, valid: () -> Boolean) { commands++ }
    fun result(evidence: VoiceTaskTrace.Evidence, reply: String, epoch: Long) { results++ }
    fun response(reply: String, epoch: Long) { replies++ }
    fun cloudResult(reply: String, results: List<String>, epoch: Long) { replies++ }
}
