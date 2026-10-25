#!/usr/bin/env python3
"""Static Android wiring checks; does not claim device verification."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
ui = (root / 'app/src/main/java/io/jarvis/mobile/MainActivity.kt').read_text()
offer = ui.split('private fun offerConversationAfterUpdate()', 1)[1].split('private fun updateRuntimeInfo()', 1)[0]
assert 'BuildConfig.BUILD_REF' in offer and 'BuildConfig.VERSION_CODE' in offer
assert 'jarvis_build_acknowledgement' in offer
assert 'conversationStore.load(1).isNotEmpty()' in offer
for choice in ('CLEAR', 'KEEP', 'DISMISS'):
    assert f'gate.respond(ConversationUpdateGate.Choice.{choice}) {{ newConversation() }}' in offer
assert 'conversationStore.clear' not in offer
assert 'auth.' not in offer and 'ownerGate.' not in offer and 'modelPreference.' not in offer
assert 'restoreConversationPreview()\n        offerConversationAfterUpdate()' in ui
clear = ui.split('private fun newConversation()', 1)[1].split('private fun pickAttachment()', 1)[0]
assert 'AgentCommandCancellation.cancel()' in clear
assert 'ConfirmationTicketGate.discard(pendingConfirmationTicket)' in clear
assert 'conversationStore.clear()' in clear
assert 'auth.' not in clear and 'ownerGate.' not in clear and 'modelPreference.' not in clear
assert '.delete' not in clear and 'getSharedPreferences' not in clear
print('CONVERSATION UPDATE CONTRACT: PASS (static wiring only)')
