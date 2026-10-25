#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

def read(path: str) -> str:
    target = ROOT / path
    if not target.exists():
        return ""
    return target.read_text(encoding="utf-8")

checks = []

def require(condition: bool, message: str) -> None:
    if not condition:
        checks.append(message)

diagnostics = read("app/src/main/java/io/jarvis/mobile/diagnostics/RuntimeDiagnostics.kt")
voice = read("app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt")
controller = read("app/src/main/java/io/jarvis/mobile/voice/VoiceController.kt")
main = read("app/src/main/java/io/jarvis/mobile/MainActivity.kt")

require("class RuntimeDiagnostics" in diagnostics, "RuntimeDiagnostics must exist")
require("IntentClassifier.classify(\"привет\")" in diagnostics and '"IntentClassifier"' in diagnostics,
        "Android self-test must include passive IntentClassifier initialization check")
for token in ["PASS", "FAIL", "BLOCKED", "NOT_CONFIGURED"]:
    require(token in diagnostics, f"Diagnostics must support {token}")
for token in ["RECORD_AUDIO", "JarvisAccessibilityService", "JarvisNotificationListenerService", "ScreenCaptureService", "ENROLLMENT_ONLY", "OpenAI"]:
    require(token in diagnostics, f"Diagnostics must inspect {token}")
require("ERROR_NO_MATCH" in diagnostics or "NO_MATCH" in diagnostics, "Diagnostics must name SpeechRecognizer error 7 / NO_MATCH")
require("recordVoiceError" in diagnostics, "Diagnostics must record voice errors")
require("recordVoiceError" in voice, "VoiceForegroundService must feed errors into diagnostics")
for name, source in [("VoiceController", controller), ("VoiceForegroundService", voice)]:
    require("diagnostics.recordVoiceError(error)" in source, f"{name} must record recognition errors")
    require("diagnostics.recordVoiceSuccess()" in source, f"{name} must record nonempty recognition success")
require("KEY_NO_MATCH" in diagnostics and "error == SpeechRecognizer.ERROR_NO_MATCH" in diagnostics,
        "NO_MATCH must increment a separate counter")
require('"Agent failure trace"' in diagnostics and "KEY_LAST_AGENT_FAILURE" in diagnostics,
        "Self-test must report the latest sanitized worker exception type")
require("fun recordAgentFailure(" in diagnostics and "error.stackTrace.firstOrNull" in diagnostics,
        "Agent failure diagnostic must record exception classes and a sanitized app call site")
require("prefs.edit().putString(KEY_LAST_AGENT_FAILURE" in diagnostics
        and "error.message" not in diagnostics and "error.toString()" not in diagnostics,
        "Agent diagnostic must never persist exception messages, which may contain private data")
safe_operation = read("app/src/main/java/io/jarvis/mobile/diagnostics/OperationFailureDiagnostic.kt")
require("OperationFailureDiagnostic.safeMarker(error, frame)" in diagnostics
        and "frame.methodName != \"operationFingerprintForTarget\"" in safe_operation
        and 'else -> "OTHER"' in safe_operation
        and '"OPERATION_SENSITIVE_WINDOW"' in safe_operation
        and '"OPERATION_NO_WINDOW"' in safe_operation
        and '"OPERATION_UNKNOWN_TARGET"' in safe_operation
        and '"OPERATION_WINDOW_CHANGED"' in safe_operation,
        "UI operation failure reporting must allowlist fixed reason codes, never raw exception text")
require("diagnostics.recordAgentFailure(RuntimeDiagnostics.AgentFailureStage.VOICE, error, traceId)" in voice,
        "Voice cloud failures must retain sanitized diagnostics")
require("RuntimeDiagnostics.AgentFailureStage.TEXT, error" in main,
        "Text cloud failures must retain sanitized diagnostics")
require("file.writeText(report)" in diagnostics, "Diagnostics must test internal report storage")
for forbidden in ["requestPermissions(", "createScreenCaptureIntent(", "startActivity(",
                  "engine.execute(", "accessToken", "session.subject", "Log."]:
    require(forbidden not in diagnostics, f"Passive diagnostics must not use {forbidden}")
require("RuntimeDiagnostics" in main, "MainActivity must expose runtime diagnostics")
require("BuildConfig.BUILD_REF" in diagnostics, "Self-test must expose the exact APK build ref")
require('append("\\nСборка: ").append(BuildConfig.BUILD_REF)' in main, "Main UI must expose the exact build ref")
require('"Runtime load"' in diagnostics and "Debug.getPss()" in diagnostics,
        "Self-test must report passive process memory telemetry")
require('"Voice mode"' in diagnostics and "VoiceForegroundService.serviceRunning" in diagnostics,
        "Self-test must report whether persistent voice mode is active")
require("AgentExecutionGate.isBusy()" in diagnostics,
        "Self-test must report whether an agent execution is in flight")
require('"OpenAI telemetry"' in diagnostics and "OpenAiCommandMetrics.snapshot()" in diagnostics,
        "Self-test must report OpenAI request telemetry")
runtime = read("app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt")
require("AgentRuntime.plan(" in main and "AgentRuntime.executeLocal(" in main and "OpenAiCommandMetrics.record" in runtime,
        "MainActivity must record per-command OpenAI request metrics")
require("AgentRuntime.plan(" in voice and "AgentRuntime.executeLocal(" in voice and "OpenAiCommandMetrics.record" in runtime,
        "VoiceForegroundService must record per-command OpenAI request metrics")
require('button("Диагностика") { showDiagnosticMenu() }' in main, "UI must expose Russian diagnostics control")
require("VoiceDiagnosticSession.hasReport()" in main, "Completed bounded speech captures must be exportable after two minutes")
diagnostic_menu = main.partition("private fun showDiagnosticMenu()")[2].partition("private fun runSelfTest(")[0]
choice_builder = diagnostic_menu.partition("AlertDialog.Builder(this)")[2].partition(".setItems(choices)")[0]
require(".setMessage(" not in choice_builder and ".setItems(choices)" in diagnostic_menu,
        "Diagnostic choice dialog must not combine setMessage and setItems: Samsung hides list choices")
require(".setMessage(speechNotice)" in diagnostic_menu
        and '.setPositiveButton("Начать")' in diagnostic_menu
        and '.setNegativeButton("Отмена", null)' in diagnostic_menu,
        "Opt-in speech recording must explain private transcription and require confirmation")
require(diagnostic_menu.index('.setPositiveButton("Начать")') < diagnostic_menu.index("VoiceDiagnosticSession.begin()"),
        "Voice diagnostic recording must start only after explicit confirmation")
require("diagnosticVoiceTaskId = traceId" in voice, "Voice planner diagnostics must carry their originating task ID")
orchestrator = read("app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt")
require("SetFlashlight(enabled=" in voice and "SetFlashlight(enabled=" in orchestrator,
        "Both voice routes must distinguish flashlight ON from OFF in diagnostic evidence")
require("if (diagnosticVoiceTaskId != null) VoiceDiagnosticSession.recordStage(" in orchestrator,
        "Text-chat planner must not create misleading voice diagnostic entries")
ledger = read("app/src/main/java/io/jarvis/mobile/agent/runtime/TaskEvidenceLedger.kt")
require("TaskEvidenceLedger.recordActionResult(evidenceTaskId, action, execution)" in orchestrator
        and "val evidenceTaskId = diagnosticVoiceTaskId ?: stepSource?.taskId" in orchestrator
        and "fun recordActionResult(id: Long, action: Action, result: Result<String>)" in ledger,
        "Voice cloud actions must write actual typed receipts to the passive task ledger")
require("actions_total=" in ledger and "actions_state_confirmed=" in ledger
        and "actions_blocked=" in ledger and "actions_failed=" in ledger,
        "Diagnostic report must distinguish action receipts from task-level model return")
require('button("Self-test")' not in main and 'button("Полный отчёт")' not in main,
        "Diagnostic UI must not contain duplicate buttons")
self_test = main.partition("private fun runSelfTest(includeSpeechTrace: Boolean = false)")[2].partition("private fun newConversation()")[0]
require("Thread {" in self_test and "RuntimeDiagnostics(this).runDetailed()" in self_test,
        "Self-test must run outside the UI thread")
require("runOnUiThread" in self_test and "clipboard.setPrimaryClip" in self_test
        and 'ClipData.newPlainText("Диагностика Jarvis", report + speechTrace)' in self_test,
        "Self-test must copy the full report to Clipboard")
require('append("ДИАГНОСТИКА: расширенный отчёт скопирован в буфер")' in self_test
        and "append(report)" not in self_test,
        "Self-test UI must show only the completion message")

if checks:
    print("RUNTIME DIAGNOSTICS CONTRACT: FAIL")
    for item in checks:
        print(" - " + item)
    sys.exit(1)

print("RUNTIME DIAGNOSTICS CONTRACT: PASS")
