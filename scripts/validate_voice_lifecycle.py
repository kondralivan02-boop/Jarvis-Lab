#!/usr/bin/env python3
"""Source contracts for the existing recognition callbacks; no device claims."""
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parents[1]
errors = []

def require(condition, message):
    if not condition:
        errors.append(message)

def method(source, name):
    parameters = r'error: Int' if name == 'onError' else r'[^\n]*'
    match = re.search(r'override fun ' + name + r'\(' + parameters + r'\)\s*(?:= Unit|\{)', source)
    if not match:
        return ''
    start = match.end()
    if match.group().endswith('= Unit'):
        return '= Unit'
    depth = 1
    for end in range(start, len(source)):
        depth += (source[end] == '{') - (source[end] == '}')
        if depth == 0:
            return source[start:end]
    return ''

for name, sink in [('VoiceController', 'onText(text)'),
                   ('VoiceForegroundService', 'handleRecognizedText(recognizedText)')]:
    source = (root / f'app/src/main/java/io/jarvis/mobile/voice/{name}.kt').read_text()
    partial = method(source, 'onPartialResults')
    final = method(source, 'onResults')
    error = method(source, 'onError')
    require(partial == '= Unit', f'{name}: ignore partial results, including blank partials')
    require('.trim()' in final, f'{name}: trim final result')
    blank = final.find('recognizedText.isBlank()' if name == 'VoiceForegroundService' else 'text.isBlank()')
    success = final.find('diagnostics.recordVoiceSuccess()')
    require(0 <= blank < success < final.find(sink), f'{name}: blank final must return before success and dispatch')
    require(final.count(sink) == 1 and final.count('recordVoiceSuccess()') == 1,
            f'{name}: final has one success and dispatch site')
    require('!recognitionActive' in final and 'recognitionActive = false' in final,
            f'{name}: consume recognition session before handling final')
    require('consecutiveNoMatch = 0' in final, f'{name}: successful final resets NO_MATCH streak')
    require('diagnostics.recordVoiceError(error)' in error, f'{name}: preserve all error telemetry')
    # Late Android SpeechRecognizer callbacks after cancel/destroy must not
    # inflate NO_MATCH totals or emit trace events for stopped sessions.
    stale_guard = error.find('if (!recognitionActive ||')
    deactivated = error.find('recognitionActive = false')
    recorded = error.find('diagnostics.recordVoiceError(error)')
    require(0 <= stale_guard < deactivated < recorded,
            f'{name}: stale callback must be ignored before error telemetry')
    require('SpeechRecognizer.ERROR_NO_MATCH' in error and 'consecutiveNoMatch' in error,
            f'{name}: handle NO_MATCH separately')
    for delay in ('750L', '1_500L', '2_500L'):
        require(delay in error, f'{name}: missing NO_MATCH delay {delay}')
    require('postDelayed' in source and 'removeCallbacks' in source,
            f'{name}: retry must use a cancellable Handler task')
    require('"ru-RU"' in source, f'{name}: preserve Russian recognition')
    require('pendingSpeech' in source,
            f'{name}: preserve speech requested before TTS initialization')
    init = method(source, 'onInit')
    require('pendingSpeech' in init and 'speak(' in init,
            f'{name}: drain pending speech after successful TTS initialization')
    # TTS.onInit is asynchronous: it must not touch a disposed TTS engine.
    expected_guard = 'if (destroyed) return' if name == 'VoiceController' else 'if (shuttingDown) return'
    require(expected_guard in init and 0 <= init.find(expected_guard) < init.find('tts.language'),
            f'{name}: late TTS init must return before accessing shut-down engine')
    require('Looper.myLooper() != Looper.getMainLooper()' in source and
            'mainHandler.post' in source,
            f'{name}: serialize TTS and recognizer lifecycle work on the main thread')

service_source = (root / 'app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt').read_text()
voice_stop = service_source[service_source.find('ACTION_STOP -> {'):service_source.find('ACTION_START -> {')]
voice_destroy = service_source[service_source.find('override fun onDestroy()'):service_source.find('override fun onInit(')]
require('shuttingDown = true' in voice_stop and 'shuttingDown = true' in voice_destroy
        and voice_destroy.find('shuttingDown = true') < voice_destroy.find('tts.shutdown()'),
        'Voice service STOP/destroy must flag shutdown before late TTS callbacks')
main = (root / 'app/src/main/java/io/jarvis/mobile/MainActivity.kt').read_text()
service = (root / 'app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt').read_text()
require('append("VOICE: $status")' not in main, 'Voice status must not append conversation messages')
controller = (root / 'app/src/main/java/io/jarvis/mobile/voice/VoiceController.kt').read_text()
require(
    "fun cancelListening()" in controller
    and "mainHandler.removeCallbacks(retryListening)" in controller
    and "recognitionActive = false" in controller
    and "recognizer.cancel()" in controller
    and "voice.cancelListening()" in main,
    "One-shot recognizer must be cancelled before the foreground voice recognizer starts",
)
# One-shot mic has a finite NO_MATCH retry budget; the background voice service
# intentionally has a different persistent listening policy.
one_shot_error = method(controller, 'onError')
require(
    "consecutiveNoMatch = (consecutiveNoMatch + 1).coerceAtMost(4)" in one_shot_error
    and "mainHandler.removeCallbacks(retryListening)" in one_shot_error
    and "if (consecutiveNoMatch >= 4)" in one_shot_error
    and 'onStatus("Не расслышала. Нажмите микрофон ещё раз.")' in one_shot_error
    and one_shot_error.index("if (consecutiveNoMatch >= 4)") <
        one_shot_error.index("mainHandler.postDelayed(retryListening, delay)"),
    "One-shot NO_MATCH retries must stop after a bounded attempt count",
)
require('if (VoiceForegroundService.serviceRunning)' in main
        and main.find('if (VoiceForegroundService.serviceRunning)') < main.find('startForegroundService(intent)'),
        'Voice mode start must be idempotent and avoid duplicate service starts/messages')
require("commandGeneration" in service and "commandIsActive" in service
        and "shouldContinue = commandIsActive" in service,
        "Voice stop/destroy must invalidate in-flight agent commands")
require("activeUtteranceId" in service
        and "speechGeneration" in service
        and "status == TextToSpeech.SUCCESS" in service
        and "Озвучивание недоступно; продолжаю слушать" in service,
        "TTS failure and stale callbacks must not stop or corrupt the listen loop")
listen_now = service[service.find('private fun listenNow()'):service.find('private fun stopListening()')]
# A failed TTS initialization has no later success callback to drain pendingSpeech.
# Queueing another reply in that state would permanently block scheduleListen.
tts_init = method(service, 'onInit')
speak = service[service.find('private fun speak(text: String)'):service.find('private fun startAsForeground(')]
unready = speak[speak.find('if (!ttsReady) {'):speak.find('val utteranceId =')]
require(
    'private var ttsInitializationFailed = false' in service
    and 'ttsInitializationFailed = status != TextToSpeech.SUCCESS' in tts_init
    and tts_init.find('if (shuttingDown) return') < tts_init.find('ttsInitializationFailed ='),
    'Remember terminal TTS init failure without reviving a stopped service',
)
require(
    'if (ttsInitializationFailed) {' in unready
    and 'scheduleListen(500L)' in unready
    and 'else {' in unready
    and unready.find('scheduleListen(500L)') < unready.find('pendingSpeech = clean'),
    'After failed TTS init, resume hearing instead of queueing an undrainable reply',
)
require('activeUtteranceId != null' in listen_now,
        'SpeechRecognizer must not restart while Jarvis TTS is still speaking')
# Regression contract: Android SpeechRecognizer rate limiting must remain
# in force even when a command worker or TTS callback requests a faster retry.
foreground_error = method(service, 'onError')
schedule = service[service.find('private fun scheduleListen('):service.find('private fun speakIfActive(')]
require(
    'recognitionCooldownUntilMs = SystemClock.elapsedRealtime() + 5_000L' in foreground_error
    and foreground_error.index('recognitionCooldownUntilMs =') <
        foreground_error.index('if (processing.get())')
    and 'ERROR_TOO_MANY_REQUESTS' in foreground_error,
    'Voice rate-limit cooldown must be set before processing-mode retry shortcut',
)
require(
    'recognitionCooldownUntilMs - SystemClock.elapsedRealtime()' in schedule
    and 'maxOf(delayMs, cooldownRemaining)' in schedule
    and 'mainHandler.removeCallbacks(listenRunnable)' in schedule,
    'Every foreground recognition restart must respect the existing rate-limit deadline',
)
cancel = service[service.find('private fun cancelCurrentCommand()'):service.find('private fun executeCommand(')]
require(
    'AgentCommandCancellation.cancel()' in cancel
    and 'commandGeneration.incrementAndGet()' in cancel
    and 'scheduleListen(250L)' in cancel
    and 'if (!processing.get())' not in cancel
    and 'AgentExecutionGate.release()' not in cancel,
    'Cancellation must resume listening without prematurely releasing the command execution gate',
)
# Active cancellation of network calls must remain scoped to the command's
# actual worker thread. A cancelled stream must not leave the execution gate
# permanently occupied, nor may cancellation release a gate it does not own.
client = (root / 'app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt').read_text()
auth = (root / 'app/src/main/java/io/jarvis/mobile/openai/OpenAiAuthManager.kt').read_text()
connections = (root / 'app/src/main/java/io/jarvis/mobile/openai/ActiveHttpConnections.kt').read_text()
require(
    'class ActiveHttpConnections' in connections
    and 'ConcurrentHashMap<Thread, HttpURLConnection>()' in connections
    and 'worker.interrupt()' in connections
    and 'active[worker]?.disconnect()' in connections
    and 'active.remove(worker, conn)' in connections
    and 'if (worker.isInterrupted)' in connections,
    'Shared network registry must cancel only the worker connection and reject pre-cancelled calls',
)
require(
    'fun cancelRequestsFor(worker: Thread)' in client
    and 'activeConnections.cancel(worker)' in client
    and client.count('activeConnections.register(conn)') == 2
    and client.count('activeConnections.close(worker, conn)') == 2,
    'OpenAI model discovery and Responses connections must use the cancellation registry',
)
require(
    'fun cancelRequestsFor(worker: Thread)' in auth
    and 'activeConnections.cancel(worker)' in auth
    and 'activeConnections.register(conn)' in auth
    and 'activeConnections.close(worker, conn)' in auth
    and 'Thread.currentThread().isInterrupted' in auth,
    'OpenAI session refresh must use the registry and reject cancelled workers',
)
require(
    'private fun interruptActiveCommand()' in service
    and 'openAiClient.cancelRequestsFor(worker)' in service
    and 'auth.cancelRequestsFor(worker)' in service
    and service.count('commandWorker = worker') == 2
    and service.count('if (commandWorker === Thread.currentThread()) commandWorker = null') == 2,
    'Both voice command worker paths must have ownership-scoped cancellation and cleanup',
)
require(
    'interruptActiveCommand()' in cancel
    and 'AgentExecutionGate.release()' not in cancel
    and 'commandGeneration.incrementAndGet()' in cancel,
    'Cancelling a voice command must abort in-flight work without prematurely releasing execution gate',
)
stop = service[service.find('ACTION_STOP -> {'):service.find('ACTION_START -> {')]
require(
    'interruptActiveCommand()' in stop
    and 'running = false' in stop,
    'Stopping voice mode must terminate its active network worker',
)
# Wake word must be a direct address, not a substring inside another word
# or a phrase that merely mentions Jarvis. Preserve WAKE_ONLY and wake-window.
wake = (root / 'app/src/main/java/io/jarvis/mobile/voice/VoiceWakePhrase.kt').read_text()
require(
    service.count('VoiceWakePhrase.commandAfterWake(raw, selectedWakeName())') == 2
    and 'stripWakePhrase(' not in service,
    'Both pending-confirmation replacement and normal voice path must use strict wake parsing',
)
require(
    'fun commandAfterWake(raw: String, customName: String? = null): String?' in wake
    and 'val prefix = invocation(customName).find(text) ?: return null' in wake
    and '"""^' in wake
    and 'indexOf("джарвис")' not in wake,
    'Wake parser must reject incidental word and mid-sentence matches',
)
require(
    'COMMAND_WINDOW_MS = 10_000L' in service
    and 'if (awaitingCommand)' in service
    and 'VoiceStopPhrases.matches(text, selectedWakeName())' in service,
    'Wake-only follow-up and exact STOP path must be preserved',
)
# A post-wake command window must be measured by elapsed time, not wall clock:
# NTP/manual time changes must not extend the window or expire it prematurely.
window_checks = re.findall(r'SystemClock\.elapsedRealtime\(\)\s*<=\s*commandDeadlineMs', service)
window_sets = re.findall(
    r'commandDeadlineMs\s*=\s*SystemClock\.elapsedRealtime\(\)\s*\+\s*COMMAND_WINDOW_MS',
    service,
)
require(
    len(window_checks) == 3 and len(window_sets) == 4
    and 'System.currentTimeMillis()' not in service,
    'All wake follow-up deadline reads and writes must use monotonic elapsedRealtime',
)
# A single guarded helper now handles normal TTS completion, interruption
# and an idle-TTS recovery. Every callback must use that same owner/epoch-safe
# rearm; the window must still be refreshed before the next listen request.
speech_end = service[service.find('private fun finishActiveReply('):service.find('private var usingOnDeviceRecognizer')]
speech_callbacks = service[service.find('setOnUtteranceProgressListener('):service.find('override fun onStartCommand(')]
require(
    'private fun finishActiveReply(' in service
    and 'SpeechTurnRecoveryGate.matchesActiveReply' in speech_end
    and 'if (awaitingCommand) {' in speech_end
    and 'commandDeadlineMs = SystemClock.elapsedRealtime() + COMMAND_WINDOW_MS' in speech_end
    and 'scheduleListen(rearmDelayMs)' in speech_end
    and 'override fun onDone(utteranceId: String?)' in speech_callbacks
    and 'finishActiveReply(utteranceId, 500L)' in speech_callbacks
    and 'override fun onStop(utteranceId: String?, interrupted: Boolean)' in speech_callbacks
    and 'VoiceTaskTrace.Event.TTS_STOPPED_REARMED' in speech_callbacks,
    'TTS completion and interruption must rearm via the same guarded monotonic wake window',
)
require(
    'mainHandler.postDelayed(speechWatchdog, 5_000L)' in service
    and 'runCatching { tts.isSpeaking }.getOrDefault(true)' in service
    and 'VoiceTaskTrace.Event.TTS_WATCHDOG_REARMED' in service
    and 'SpeechTurnRecoveryGate.idleTerminalDetected' in service
    and 'mainHandler.removeCallbacks(speechWatchdog)' in voice_stop
    and 'mainHandler.removeCallbacks(speechWatchdog)' in cancel,
    'Lost-TTS callback recovery must be bounded and suppressed after STOP',
)

# A confirmed action can throw outside a Result<>: the worker must catch
# it, record failure without leaking command contents, and always release gates.
confirmation_start = service.find('if (pending != null && normalized in CONFIRM_WORDS)')
confirmation_end = service.find('if (pending != null && normalized in CANCEL_WORDS)', confirmation_start)
confirmation_flow = service[confirmation_start:confirmation_end]
confirmation_worker_start = confirmation_flow.find('val worker = Thread {')
confirmation_worker = confirmation_flow[confirmation_worker_start:]
confirmation_catch = confirmation_worker.find('} catch (error: Throwable) {')
confirmation_finally = confirmation_worker.find('} finally {')
require(
    confirmation_start >= 0 and confirmation_end > confirmation_start
    and confirmation_worker_start >= 0 and 0 <= confirmation_catch < confirmation_finally
    and confirmation_worker.find('AgentRuntime.confirm(') < confirmation_catch,
    'Confirmed-action worker must catch exceptions before cleanup',
)
confirmation_catch_body = confirmation_worker[confirmation_catch:confirmation_finally]
require(
    'if (commandIsActive()) {' in confirmation_catch_body
    and 'diagnostics.recordAgentFailure(' in confirmation_catch_body
    and 'RuntimeDiagnostics.AgentFailureStage.VOICE' in confirmation_catch_body
    and 'VoiceTaskTrace.Event.WORKER_FAILED' in confirmation_catch_body
    and 'TaskEvidenceLedger.failed(evidenceTaskId)' in confirmation_catch_body
    and 'speakIfActive(' in confirmation_catch_body,
    'Confirmed-action failure must record sanitized diagnostics only for active work',
)
require(
    'processing.set(false)' in confirmation_worker[confirmation_finally:]
    and 'AgentExecutionGate.release()' in confirmation_worker[confirmation_finally:],
    'Confirmed-action cleanup must always release processing and execution gate',
)

# A cancelled SpeechRecognizer may deliver late status callbacks. Do not
# recreate the foreground notification after STOP or mislabel a stopped session.
for callback in ('onReadyForSpeech', 'onBeginningOfSpeech', 'onEndOfSpeech'):
    body = method(service, callback)
    guard = 'if (!running || !recognitionActive || microphoneMuted()) return'
    require(guard in body
            and body.find(guard) < body.find('updateNotification('),
            f'{callback}: ignore stale status before updating notification')
notify = service[service.find('private fun updateNotification('):service.find('private fun buildNotification(')]
require('if (!running) return' in notify
        and notify.find('if (!running) return') < notify.find('manager.notify('),
        'STOP must block all late notification posts')

if errors:
    print('VOICE LIFECYCLE CONTRACT: FAIL\n' + '\n'.join(errors))
    sys.exit(1)
print('VOICE LIFECYCLE CONTRACT: PASS')
