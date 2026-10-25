import io.jarvis.mobile.openai.*

fun main() {
    var passed = 0
    for (kind in OpenAiStreamFailureKind.entries) {
        val failure = OpenAiStreamException(kind)
        check(failure.javaClass.superclass == IllegalStateException::class.java)
        check(failure.kind == kind)
        check(OpenAiStreamFailureDiagnostic.safeMarker(failure) == " stream=${kind.name}")
        check(OpenAiStreamFailureDiagnostic.safeMarker(RuntimeException("private server text", failure)) == " stream=${kind.name}")
        check(!OpenAiStreamFailureDiagnostic.safeMarker(failure).contains("private"))
        passed += 1
    }
    check(OpenAiStreamFailureDiagnostic.safeMarker(IllegalStateException("private server text")).isEmpty())
    check(OpenAiStreamFailureDiagnostic.safeMarker(IllegalStateException("outer", IllegalArgumentException("inner"))).isEmpty())
    passed += 2
    println("PASS: $passed stream failure diagnostic cases")
}
