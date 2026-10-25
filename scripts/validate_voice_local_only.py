#!/usr/bin/env python3
from pathlib import Path

root = Path(__file__).resolve().parent.parent
def read(path):
    return (root / path).read_text(encoding="utf-8")

voice = read("app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt")
main = read("app/src/main/java/io/jarvis/mobile/MainActivity.kt")
trace = read("app/src/main/java/io/jarvis/mobile/diagnostics/VoiceTaskTrace.kt")
engine = read("app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt")
runtime = voice.split("private fun executeCommand(command: String)", 1)[1]
startup = voice.split("override fun onCreate()", 1)[1].split("override fun onStartCommand", 1)[0]

assert "if (!isVoiceLocalOnly()) loadModelIfPossible()" in startup
assert 'BuildConfig.APPLICATION_ID.endsWith(".lab")' in voice
assert 'getBoolean("local_only", false)' in voice
assert runtime.index("if (localMatch == null && isVoiceLocalOnly())") < runtime.index("auth.existingSession()")
assert runtime.index("if (localMatch == null && isVoiceLocalOnly())") < runtime.index("AgentRuntime.plan(")
assert "TaskEvidenceLedger.blocked(traceId)" in runtime
assert "VoiceTaskTrace.Event.CLOUD_DISABLED" in runtime
assert "CLOUD_DISABLED" in trace
assert 'putBoolean("local_only", enabled)' in main
assert "Только локальные голосовые команды" in main
assert 'name.trim().equals("Настройки", ignoreCase = true)' in engine
assert "Intent(Settings.ACTION_SETTINGS)" in engine
assert engine.index('name.trim().equals("Настройки"') < engine.index("val pm = context.packageManager", engine.index("private fun openApp("))
assert "val labLocalOnly = BuildConfig.APPLICATION_ID.endsWith(\".lab\")" in main
assert 'getBoolean("local_only", false)' in main
on_create = main.split("override fun onCreate(", 1)[1].split("private fun offerConversationAfterUpdate", 1)[0]
assert "it.subject.isNotBlank() && !labLocalOnly" in on_create
assert "loadModels(it)" in on_create
# Neural voice proposals remain read-only until an operation-bound owner confirmation.
brain = read("app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainFeature.kt")
review = brain.split("fun reviewVoiceTorchCandidate(", 1)[1].split(
    "/** Shared bounded integrity-checked weight load", 1)[0]
torch = read("app/src/lab/java/io/jarvis/mobile/agent/runtime/cognitive/CognitiveAndroidTorchObservation.kt")
assert 'BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED && enabled' in brain
assert "fun voiceReviewStamp(): Long?" in brain
assert "fun voiceReviewCurrent(stamp: Long)" in brain
assert "if (!on) io.jarvis.mobile.agent.ConfirmationTicketGate.invalidateAll()" in brain
assert "Looper.myLooper() == Looper.getMainLooper()" in review
assert "text.length > 128" in review
assert "inferModel(context, text)" in review
assert "candidate.decision != LocalBrainContract.Decision.CANDIDATE_ONLY" in review
assert "candidate.slots != LocalBrainContract.Slots(enabled = requested)" in review
assert "CognitiveAndroidTorchObservation.inspectReadOnly(" in review
assert "LocalBrainGoalAdapter.inspectHandoffReadOnly(" in review
assert "CognitiveAndroidTorchObservation.readback(context, preview)" in review
assert "VoiceTorchReview.GoalAlreadyObserved" in review
assert "VoiceTorchReview.RequiresConfirmation" in review
assert "voiceReviewCurrent" in runtime
assert "reviewVoiceTorchCandidate(" in runtime
assert runtime.index("if (deferredLocalReview)") < runtime.index("val cloudSession = fresh")
assert "ConfirmationTicketGate.issue(proposed, cancellationEpoch, prompt, binding)" in runtime
assert "AndroidOperationAuthority.snapshot(this@VoiceForegroundService, proposed)" in runtime
assert "pendingConfirmation = proposed" in runtime and "TaskEvidenceLedger.pendingConfirmation(traceId)" in runtime
assert "VoiceTaskTrace.Event.CONFIRMATION_REQUIRED" in runtime
assert "val allowConfirmedAction = ownerGate.canExecuteAndroidActions(activeSession)" in voice
assert "val localLabConfirmation =" in voice and "if (localLabConfirmation) null else" in voice
assert "TaskEvidenceLedger.localResult(evidenceTaskId, pending, result)" in voice
assert "TaskEvidenceLedger.meaningOrigin(traceId, TaskEvidenceLedger.MeaningOrigin.LOCAL_BRAIN)" in runtime
assert "TaskEvidenceLedger.goalObserved(traceId)" in runtime
assert "VoiceTaskTrace.Event.GOAL_OBSERVED" in runtime
assert "VoiceTaskTrace.Event.PREFLIGHT_BLOCKED" in runtime
assert "CognitiveAndroidTorchObservation" in torch and "camera.unregisterTorchCallback(callback)" in torch
for forbidden in ("ActionEngine(", "executeConfirmed(", "AgentRuntime.confirm(", "ConfirmationTicketGate.issue(",
                  "setTorchMode(", "LocalCommandRouter.Match(", "CognitiveRuntimeFeature.setEnabled("):
    assert forbidden not in review, "model review must not authorize or dispatch: " + forbidden
print("VOICE LOCAL-BRAIN REVIEW WIRING: PASS (static only)")
print("VOICE LOCAL-ONLY WIRING: PASS")
