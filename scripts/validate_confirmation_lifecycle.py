#!/usr/bin/env python3
"""Static confirmation lifecycle contract; host and device tests still required."""
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "app/src/main/java/io/jarvis/mobile"
gate = (root / "agent/ConfirmationTicketGate.kt").read_text(encoding="utf-8")
cancel = (root / "agent/AgentCommandCancellation.kt").read_text(encoding="utf-8")
ui = (root / "MainActivity.kt").read_text(encoding="utf-8")
voice = (root / "voice/VoiceForegroundService.kt").read_text(encoding="utf-8")

assert "fun issue(action: Action, expectedEpoch: Long, confirmationText: String? = null," in gate
assert "operation: OperationBinding? = null" in gate
assert 'confirmationText == "Подтвердить съёмку фотографии"' in gate
assert "val cameraCaptureAuthorized: Boolean = false" in gate
assert "if (!AgentCommandCancellation.isActive(expectedEpoch)) return null" in gate
assert "TICKET_TTL_NANOS = 120_000_000_000L" in gate, "Confirmation expiry must be two minutes"
assert "age >= 0L && age < TICKET_TTL_NANOS" in gate, "Expired confirmation must be rejected"
assert "consumeAt(ticket, action, System.nanoTime())" in gate, "Consumption must check monotonic age"
assert "fun consume(ticket: Ticket?, action: Action): Boolean" in gate
assert "pending = null" in gate and "@Synchronized" in gate
assert "AgentCommandCancellation.isActive(ticket.cancellationEpoch)" in gate
assert "ConfirmationTicketGate.invalidateAll()" in cancel, "Global cancellation must revoke confirmation"
for name, source in (("text", ui), ("voice", voice)):
    assert "ConfirmationTicketGate.issue(it, cancellationEpoch, outcome.confirmationText, outcome.operationBinding)" in source, (
        f"{name}: ticket must be bound to the command epoch and actual approval prompt")
    assert "val confirmationTicket = pendingConfirmationTicket" in source
    assert "ConfirmationTicketGate.consume(confirmationTicket, pending)" in source, (
        f"{name}: stale confirmation must not execute")
    assert "ConfirmationTicketGate.discard(pendingConfirmationTicket)" in source, (
        f"{name}: abandoned confirmation must be invalidated")
    approve_start = source.index("ConfirmationTicketGate.consume(confirmationTicket, pending)")
    approve_end = source.index("AgentRuntime.confirm(", approve_start)
    assert approve_start < approve_end, f"{name}: consumption must precede Android execution"
    approval = source[approve_start:approve_end]
    assert "val cancellationEpoch = confirmationTicket.cancellationEpoch" in approval, (
        f"{name}: confirmed action must retain original ticket epoch across STOP")
    assert "confirmationTicket = confirmationTicket" in source[approve_end:], (
        f"{name}: confirmed execution must carry the consumed ticket, not a blanket camera privilege")
    assert "val cancellationEpoch = AgentCommandCancellation.snapshot()" not in approval, (
        f"{name}: confirmation must not refresh its cancellation epoch")
    assert "pendingConfirmationTicket = null" in source
    assert "ConfirmationTicketGate.invalidateAll()" in source, (
        f"{name}: a new user command must invalidate older cross-channel approvals")
assert "ConfirmationTicketGate.discard(pendingConfirmationTicket)" in ui[
    ui.index("if (pending != null) {"):ui.index("val localMatch = AgentRuntime.matchLocal")
], "Replacing a pending text command must revoke its ticket"
new_chat = ui[ui.index("private fun newConversation()"):ui.index("private fun pickAttachment()")]
assert "AgentCommandCancellation.cancel()" in new_chat, (
    "New chat must invalidate voice/text approvals and reject late worker results")
assert new_chat.index("AgentCommandCancellation.cancel()") < new_chat.index("conversationStore.clear()"), (
    "Cancel the previous epoch before clearing the conversation")
assert "late model response cannot create fresh approval" in (
    Path(__file__).resolve().parents[1] / "tests/kotlin/ConfirmationTicketGateTest.kt"
).read_text(encoding="utf-8")
assert "fun resetForTest()" in gate
print("CONFIRMATION LIFECYCLE CONTRACT: PASS (static source check)")
