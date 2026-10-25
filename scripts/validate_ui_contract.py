#!/usr/bin/env python3
from pathlib import Path
import sys
import re

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/io/jarvis/mobile/MainActivity.kt"
text = MAIN.read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require(
    "HorizontalScrollView" in text,
    "Advanced settings controls must remain horizontally scrollable",
)
require(
    'button("Настройки")' in text
    and 'settingsScreen.visibility = View.VISIBLE' in text
    and 'root.visibility = View.GONE' in text
    and 'settingsScreen.visibility = View.GONE' in text
    and 'visibility = View.GONE' in text,
    "Settings must open as a separate screen and hide the main interface",
)
require(
    'settingsPanel.addView(controlsScroll)' in text
    and 'settingsPanel.addView(modelRow)' in text
    and 'button("Диагностика")' in text
    and 'button("Accessibility")' in text,
    "Diagnostics and manual model choice must remain in advanced settings",
)
require(
    'button("Голосовой режим") { toggleVoiceMode() }' in text
    and "voiceModeButton = voiceToggle" in text
    and "VoiceForegroundService.ACTION_STOP" in text
    and "voiceModeStartRequested" in text,
    "Voice mode main control must toggle listening and support stop",
)
require(
    "override fun onResume()" in text
    and 'if (active || voiceModeStartRequested) "Остановить голос"' in text
    and 'if (voiceModeStopPending) {' in text,
    "Voice mode button must reflect foreground-service state after return",
)
dictation = text[text.index('button("🎙")'):text.index('contentDescription = "Продиктовать сообщение"')]
require(
    "if (VoiceForegroundService.serviceRunning || voiceModeStartRequested || voiceModeStopPending) {" in dictation
    and dictation.count("voice.listen()") == 1
    and re.search(r"else\s*\{\s*voice\.listen\(\)", dictation) is not None
    and "voice.cancelListening()" in text,
    "Chat dictation must not start a second recognizer while Voice mode is running",
)

require(
    "private fun updateRuntimeInfo()" in text
    and "settingsPanel.addView(runtimeInfo)" in text
    and "updateRuntimeInfo()" in text
    and "append(\"\\nOwnerGate: \")" in text,
    "Build and owner diagnostics must live in settings, not initial chat bubbles",
)
require(
    'append("Jarvis Mobile ${BuildConfig.VERSION_NAME}")' not in text
    and 'append("DEVICE FP: ${ownerGate.deviceFingerprint()}")' not in text,
    "Startup telemetry must not pollute the conversation",
)
require(
    "emptyChatHint = TextView(this)" in text
    and 'text = "Чем могу помочь?"' in text
    and "emptyChatHint.visibility = View.GONE" in text
    and "emptyChatHint.visibility = View.VISIBLE" in text,
    "Welcome state must show only for an empty chat and return on new chat",
)
require(
    'append("MODEL: " + picked.second)' not in text
    and 'append("MODELS: " + models.size)' not in text
    and 'append("SELECTED: " + models[selectedIndex].second)' not in text
    and 'append("\\nМодель: ").append(it)' in text,
    "Successful model setup must update settings without polluting chat",
)
require(
    "private fun dp(value: Int): Int" in text
    and "setPadding(dp(16), dp(12), dp(16), dp(16))" in text
    and "setPadding(dp(14), dp(12), dp(14), dp(12))" in text
    and "cornerRadius = dp(20).toFloat()" in text,
    "Chat dimensions and spacing must be density-independent",
)
require(
    "isAllCaps = false" in text
    and "minHeight = dp(44)" in text
    and "setStroke(dp(1), Color.rgb(62, 62, 62))" in text
    and "MessageKind.ASSISTANT -> Color.TRANSPARENT" in text
    and "MessageKind.SYSTEM -> Color.TRANSPARENT" in text,
    "Chat-first buttons and flat assistant messages must stay styled",
)
require(
    'text = ""\n            visibility = View.GONE' in text
    and "attachmentStatus.visibility = View.VISIBLE" in text
    and text.count("attachmentStatus.visibility = View.GONE") >= 3,
    "Attachment badge must be hidden when idle and shown only during loading or selection",
)
require(
    'contentDescription = "Прикрепить файл"' in text
    and 'contentDescription = "Продиктовать сообщение"' in text
    and 'contentDescription = "Отправить сообщение"' in text,
    "Icon composer actions must have accessible descriptions",
)
require(
    'runCatching {\n            startForegroundService(intent)' in text
    and 'voiceModeStartRequested = false\n            voiceModeButton?.text = "Голосовой режим"' in text
    and 'append("VOICE MODE ERROR: " + (error.message ?: "start failed"))' in text,
    "Voice mode launch failure must recover the main toggle and report error",
)
require(
    'startService(\n                    Intent(this, VoiceForegroundService::class.java)' in text
    and 'append("VOICE MODE ERROR: " + (error.message ?: "stop failed"))' in text,
    "Voice mode stop failure must not falsely claim success",
)
require(
    'append("ACCOUNT FP: ${ownerGate.accountFingerprint(it)}")' not in text
    and 'append("OWNER STATUS: ${ownerGate.authorizationStatus(it)}")' not in text,
    "Successful sign-in must not print identity diagnostics into the conversation",
)
require(
    'append("OPENAI: opening sign-in…")' not in text
    and 'append("OPENAI: подключено")' not in text
    and 'updateRuntimeInfo()' in text
    and 'append("OPENAI ERROR: ${it.message}")' in text,
    "Routine sign-in status must stay in settings, but auth errors remain visible",
)
require(
    "voiceModeStopPending = true" in text
    and 'voiceModeButton?.text = "Останавливаю…"' in text
    and "waitForVoiceModeStop(16)" in text
    and "remainingChecks - 1" in text,
    "Voice stop must gate dictation during asynchronous service shutdown",
)
startup = text[text.index("private fun waitForVoiceModeStart("):text.index("private fun waitForVoiceModeStop(")]
start_calls = re.findall(r"waitForVoiceModeStart\((\d+)\)", text)
require(
    bool(start_calls) and all(1 <= int(n) <= 100 for n in start_calls)
    and "if (!voiceModeStartRequested || voiceModeStopPending) return@postDelayed" in startup
    and "VoiceForegroundService.serviceRunning && VoiceStartupTrace.isListeningReady() -> {" in startup
    and "remainingChecks == 0 -> {" in startup
    and "voiceModeStartRequested = false" in startup.split("remainingChecks == 0 -> {", 1)[-1]
    and "waitForVoiceModeStart(remainingChecks - 1)" in startup
    and '"Запуск голосового режима не подтверждён"' in startup,
    "Voice start must time out its pending UI state if Android never starts the service",
)

require(
    "logView" not in text,
    "Legacy monolithic logView must not return",
)
require(
    "messageContainer" in text
    and "conversationScroll" in text,
    "Conversation must use a scrollable message container",
)
for kind in ("USER", "ASSISTANT", "SYSTEM"):
    require(
        kind in text,
        "Missing message presentation kind: " + kind,
    )
require(
    'button("＋")' in text
    and 'button("🎙")' in text
    and 'button("↑")' in text,
    "Bottom composer must keep file, microphone and send controls",
)
require(
    "conversationStore.clear()" in text,
    "New conversation must clear local history",
)
require(
    "pendingConfirmation = null" in text
    and "pendingAttachment = null" in text,
    "New conversation must clear pending action and attachment state",
)
require(
    'button("Новый чат")' in text,
    "New conversation control is missing",
)
require(
    "MAX_VISIBLE_MESSAGES" in text
    and "messageContainer.removeViewAt(0)" in text,
    "Rendered conversation history must remain bounded",
)
require(
    'if (outcome.reply.isNotBlank())' in text
    and 'if (outcome.reply.isNotBlank()) store.append("assistant", outcome.reply)' in
        (ROOT / "app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt").read_text(encoding="utf-8"),
    "Blank planner replies must not create empty assistant bubbles or history entries",
)

require("commandGeneration" in text
        and "commandGeneration.incrementAndGet()" in text
        and "shouldContinue = commandIsActive" in text,
        "New-chat lifecycle must invalidate stale in-flight UI agent results")

require(
    'button("Копировать ошибку")' in text
    and "copyLastError()" in text,
    "Explicit one-tap error copy control is missing",
)
require(
    "lastCopyableError" in text
    and "COPYABLE_ERROR_MARKERS" in text
    and 'ClipData.newPlainText(\n                "Jarvis error",\n                error' in text,
    "Latest runtime error must be retained and copied to the clipboard",
)

if errors:
    print("\n".join(errors), file=sys.stderr)
    raise SystemExit(1)

print("UI contract OK")
