package io.jarvis.mobile.diagnostics

fun main() {
    VoiceDiagnosticSession.cancel()
    VoiceDiagnosticSession.recordSpeech(
        VoiceDiagnosticSession.Source.FOREGROUND,
        listOf("не должно сохраниться"), null, true
    )
    check(!VoiceDiagnosticSession.isActive())
    check(!VoiceDiagnosticSession.finishAndConsume().contains("не должно сохраниться"))

    VoiceDiagnosticSession.begin()
    check(VoiceDiagnosticSession.isActive())
    VoiceDiagnosticSession.recordSpeech(
        VoiceDiagnosticSession.Source.FOREGROUND,
        listOf("Джарвис, выключи фонарик", "жарвис выключи фонарик"),
        floatArrayOf(0.8f, 0.3f),
        true
    )
    VoiceDiagnosticSession.recordRoute(9L, "выключи фонарик", true)
    VoiceDiagnosticSession.recordStage(
        VoiceDiagnosticSession.Stage.ACTION_RESULT, "action=SetFlashlight evidence=STATE_CONFIRMED"
    )
    val report = VoiceDiagnosticSession.finishAndConsume()
    check(report.contains("Джарвис, выключи фонарик"))
    check(report.contains("rank=2"))
    check(report.contains("confidence=0.8"))
    check(report.contains("route=LOCAL"))
    check(report.contains("STATE_CONFIRMED"))
    check(!VoiceDiagnosticSession.isActive())
    check(!VoiceDiagnosticSession.hasReport())
    check(!VoiceDiagnosticSession.finishAndConsume().contains("Джарвис"))

    // On failure to create/copy the passive report the private capture must
    // remain available for a retry; only an acknowledged copy clears it.
    VoiceDiagnosticSession.begin()
    VoiceDiagnosticSession.recordSpeech(
        VoiceDiagnosticSession.Source.FOREGROUND,
        listOf("сохрани при ошибке экспорта"), null, false
    )
    VoiceDiagnosticSession.stopForExport()
    check(!VoiceDiagnosticSession.isActive())
    check(VoiceDiagnosticSession.hasReport())
    val retryOne = VoiceDiagnosticSession.snapshotForExport()
    val retryTwo = VoiceDiagnosticSession.snapshotForExport()
    check(retryOne == retryTwo)
    check(retryOne.contains("сохрани при ошибке экспорта"))
    check(retryOne.contains("reason=manual_export"))
    VoiceDiagnosticSession.cancel()
    check(!VoiceDiagnosticSession.hasReport())

    VoiceDiagnosticSession.begin()
    VoiceDiagnosticSession.recordSpeech(
        VoiceDiagnosticSession.Source.FOREGROUND,
        listOf("проверка после двух минут"), null, false
    )
    VoiceDiagnosticSession.expireCaptureForTest()
    check(!VoiceDiagnosticSession.isActive())
    check(VoiceDiagnosticSession.hasReport())
    val lateReport = VoiceDiagnosticSession.finishAndConsume()
    check(lateReport.contains("проверка после двух минут"))
    check(lateReport.contains("CAPTURE_STOPPED"))
    VoiceDiagnosticSession.begin()
    VoiceDiagnosticSession.recordSpeech(
        VoiceDiagnosticSession.Source.FOREGROUND,
        listOf("не должно оставаться после срока"), null, false
    )
    VoiceDiagnosticSession.expireReportForTest()
    check(!VoiceDiagnosticSession.hasReport())
    check(!VoiceDiagnosticSession.finishAndConsume().contains("не должно оставаться после срока"))

    VoiceDiagnosticSession.begin()
    repeat(100) {
        VoiceDiagnosticSession.recordStage(VoiceDiagnosticSession.Stage.PLANNER_ROUND, "round=$it")
    }
    val bounded = VoiceDiagnosticSession.finishAndConsume()
    check(bounded.lines().size <= 56)
    check(!bounded.contains("round=0"))
    check(bounded.contains("round=99"))
    VoiceDiagnosticSession.begin()
    VoiceDiagnosticSession.recordSpeech(
        VoiceDiagnosticSession.Source.ONE_SHOT,
        listOf("PRIVATE EXAMPLE"), null, null
    )
    VoiceDiagnosticSession.cancel()
    check(!VoiceDiagnosticSession.finishAndConsume().contains("PRIVATE EXAMPLE"))
    // Observe raw state: calling hasReport/isActive would hide lazy expiry.
    val linesField = VoiceDiagnosticSession.javaClass.getDeclaredField("lines").apply { isAccessible = true }
    val activeField = VoiceDiagnosticSession.javaClass.getDeclaredField("active").apply { isAccessible = true }
    fun rawEmpty(): Boolean = synchronized(VoiceDiagnosticSession) {
        (linesField.get(VoiceDiagnosticSession) as java.util.ArrayDeque<*>).isEmpty()
    }
    fun waitForRawClear() {
        val timeout = System.nanoTime() + 2_000_000_000L
        while (!rawEmpty() && System.nanoTime() < timeout) Thread.sleep(10)
        check(rawEmpty()) { "speech retained without further production calls" }
    }
    VoiceDiagnosticSession.beginForTest(50, 120)
    VoiceDiagnosticSession.recordSpeech(VoiceDiagnosticSession.Source.ONE_SHOT,listOf("AUTO PRIVATE"),null,null)
    Thread.sleep(80)
    check(!synchronized(VoiceDiagnosticSession) { activeField.getBoolean(VoiceDiagnosticSession) })
    check(!rawEmpty()) // automatic stop preserves the review window
    waitForRawClear()
    VoiceDiagnosticSession.beginForTest(500,120)
    VoiceDiagnosticSession.recordSpeech(VoiceDiagnosticSession.Source.ONE_SHOT,listOf("MANUAL PRIVATE"),null,null)
    VoiceDiagnosticSession.stopForExport()
    Thread.sleep(40);check(!rawEmpty())
    waitForRawClear()
    VoiceDiagnosticSession.beginForTest(50,80)
    VoiceDiagnosticSession.begin() // stale timer must not erase a replacement capture
    Thread.sleep(180);check(!rawEmpty())
    VoiceDiagnosticSession.cancel()
    VoiceDiagnosticSession.begin()
    val oldExport = VoiceDiagnosticSession.captureGeneration()
    VoiceDiagnosticSession.stopForExport()
    VoiceDiagnosticSession.cancel()
    VoiceDiagnosticSession.begin()
    VoiceDiagnosticSession.recordSpeech(VoiceDiagnosticSession.Source.ONE_SHOT,listOf("NEW PRIVATE CAPTURE"),null,null)
    check(VoiceDiagnosticSession.snapshotForExportIfCurrent(oldExport).isEmpty())
    VoiceDiagnosticSession.cancelIfCurrent(oldExport)
    check(VoiceDiagnosticSession.hasReport())
    check(VoiceDiagnosticSession.snapshotForExport().contains("NEW PRIVATE CAPTURE"))
    VoiceDiagnosticSession.cancel()
    println("VoiceDiagnosticSessionTest PASS: opt-in, alternatives, bounds, capture expiry, retention expiry, consume, cancel")
}
