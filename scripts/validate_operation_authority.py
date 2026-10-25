#!/usr/bin/env python3
"""Owned Lab call-path regressions. Source checks complement, never replace, runtime tests."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]
src=root/'app/src/main/java/io/jarvis/mobile'
def read(p): return (src/p).read_text()
gate=read('agent/ConfirmationTicketGate.kt')
authority=read('agent/AndroidOperationAuthority.kt')
engine=read('agent/ActionEngine.kt')
orch=read('agent/AgentOrchestrator.kt')
runtime=read('agent/runtime/AgentRuntime.kt')
service=read('accessibility/JarvisAccessibilityService.kt')
notifications=read('notifications/JarvisNotificationListenerService.kt')
assert engine.count('if (labSecurityEnabled) it.activityInfo.packageName == name else appNameMatches(') == 2
assert 'private fun dispatch(' in engine and 'AndroidOperationAuthority.execute(' in engine
assert 'AndroidOperationAuthority.requireNativeDispatch(context,action)' in engine
assert 'approvedPhoto -> dispatch(canonical,approvedPhoto)' in engine
# Native APIs reached after preparation/waiting must recheck immediately at their own call site.
lines=engine.splitlines()
for i,line in enumerate(lines):
 if any(token in line for token in ('context.startActivity(', 'clipboard.setPrimaryClip(', 'cameraManager.setTorchMode(', 'audio.setStreamVolume(', '.transportControls.play()', '.transportControls.pause()', 'if (next) target.transportControls.skipToNext()')):
  assert 'AndroidOperationAuthority.revalidateNative(context)' in lines[i-1], line
assert 'confirmationTicket = confirmationTicket' in runtime
assert 'expectedEpoch = confirmationTicket.cancellationEpoch' in runtime
assert orch.index('val confirmationBinding = engine.operationBinding(action)') < orch.index('val confirmation = engine.confirmationText(')
assert 'confirmationBinding != engine.operationBinding(action)' in orch
assert 'operationBinding = confirmationBinding' in orch
assert 'OperationPreflight.inspect(::active)' in orch
assert 'fun active() = shouldContinue() && AgentCommandCancellation.isActive(presentationEpoch)' in orch
assert 'operationPreflightDenied: OperationPreflight.Denial? = null' in orch
assert 'operationPreflightDenied = preflight.denial' in orch
assert 'if (confirmation != null && confirmationBinding != engine.operationBinding(action))' in orch
assert 'OperationPreflight.Decision.Cancelled' in orch
assert 'is OperationPreflight.Decision.Blocked -> return Outcome(' in orch
preflight=read('agent/OperationPreflight.kt')
assert 'if (!isActive()) return Decision.Cancelled' in preflight
assert '"OPERATION_NO_WINDOW" -> Denial.NO_WINDOW' in preflight and 'else -> Denial.OTHER' in preflight
assert 'catch (_: CancellationException)' in preflight
assert 'catch (_: SecurityException)' in preflight
assert 'catch (error: IllegalStateException)' in preflight
assert 'Decision.Blocked' in preflight and 'Decision.Cancelled' in preflight and 'enum class Denial(val traceCode: Int)' in preflight
assert 'val denial = when (error.message)' in preflight and 'else -> Denial.OTHER' in preflight
assert 'error.toString()' not in preflight and 'error.stackTrace' not in preflight
# Only exact allowlisted exception messages are mapped to fixed codes; none are persisted.
assert 'Decision.Blocked(denial)' in preflight
voice=read('voice/VoiceForegroundService.kt')
trace=read('diagnostics/VoiceTaskTrace.kt')
assert 'outcome.operationPreflightDenied' in voice and 'TaskEvidenceLedger.blocked(traceId)' in voice
assert 'VoiceTaskTrace.Event.PREFLIGHT_BLOCKED' in voice and 'PREFLIGHT_BLOCKED' in trace and 'code = preflightDenied?.traceCode ?: 0' in voice
assert 'CONFIRMATION_REQUIRED: " + confirmation' not in orch, 'Do not persist prompt arguments'
for p in ['MainActivity.kt','voice/VoiceForegroundService.kt']:
 assert 'outcome.confirmationText, outcome.operationBinding' in read(p)
assert 'current.ticket !== ticket' in gate and 'ticket.operation != operation' in gate
assert 'age in 0 until TICKET_TTL_NANOS' in gate
assert 'gate.requireAuthorized(session)' in authority
assert 'takeForDispatch(ticket, operation)' in authority
assert 'private val current = ThreadLocal<Lease?>()' in authority
assert 'current.remove(); dispatchLock.unlock()' in authority
assert 'lease.serviceUsed = true' in authority
assert 'sameLeaseContext(lease,snapshot(context,action))' in authority
assert 'fresh.revision - bound.revision == fresh.windowRevision - bound.windowRevision' in authority
assert 'intent.component = ' in authority and 'AndroidOperationAuthority.pinRecipientIntent(intent)' in engine
assert service.count('AndroidOperationAuthority.requireServiceDispatch(') >= 9
assert service.count('requireSelectedTarget(') >= 7
assert service.count('AndroidOperationAuthority.photoAuthorized()') >= 3
assert notifications.count('AndroidOperationAuthority.requireServiceDispatch(') == 3
assert notifications.count('AndroidOperationAuthority.requireBoundContext(') == 3
assert 'AndroidOperationAuthority.requireOwner(this)' in read('vision/ScreenCaptureService.kt')
assert 'ConfirmationTicketGate.invalidateAll()' in read('storage/TokenVault.kt')
print('OPERATION AUTHORITY SOURCE WIRING: PASS (not Android runtime)')
