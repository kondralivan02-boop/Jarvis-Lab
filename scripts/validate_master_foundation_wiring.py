#!/usr/bin/env python3
"""Narrow source checks, not a claim that master authorization is implemented."""
from pathlib import Path
import re
r=Path(__file__).resolve().parents[1]
s=(r/'app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt').read_text()
e=(r/'app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt').read_text()
walk=s[s.index('fun hasPassword('):s.index('val hasPasswordField =')]
children=walk[walk.index('for (index in 0 until node.childCount)'):]
checks={
    'Lab-only engine guards': 'if (labSecurityEnabled && SensitiveUiActionPolicy.isUiAutomation(action)' in e,
    'non-Lab retains old Accessibility behavior': 'if (!io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) return false' in s,
    'window transitions invalidate pending approvals': 'AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED' in s and 'AccessibilityEvent.TYPE_WINDOWS_CHANGED' in s and 'ConfirmationTicketGate.invalidateAll()' in s,
    'Lab subscribes to windows-changed events': 'info.eventTypes = info.eventTypes or AccessibilityEvent.TYPE_WINDOWS_CHANGED' in s and 'serviceInfo = info' in s,
    'disconnect interrupts invalidate approvals': all(re.search(r'override\s+fun\s+' + method + r'\s*\([^)]*\)[^{]*\{\s*invalidatePendingLabConfirmation\(\)', s) for method in ('onInterrupt', 'onUnbind', 'onDestroy')) and s.count('invalidatePendingLabConfirmation()') >= 4 and 'invalidatePendingLabConfirmation(windowChange=true)' in s and 'ConfirmationTicketGate.invalidateForWindowChange()' in s,
    'unknown traversal fails closed': 'if (node == null) { truncated = true; return false }' in s and 'catch (_: Exception) { true }' in s,
    'direct global screenshot checks sensitivity': 'action == GLOBAL_ACTION_TAKE_SCREENSHOT && isSensitiveWindowActive()' in s,
    'window events do not cancel ordinary commands': 'AgentCommandCancellation.cancel()' not in s,
    'node budget checked before child IPC and propagated': 'if (inspected >= MAX_SENSITIVE_WINDOW_NODES)' in children and children.index('if (inspected >= MAX_SENSITIVE_WINDOW_NODES)') < children.index('node.getChild(index)') and 'if (truncated) return false' in children,
}
for name, ok in checks.items(): print(('PASS' if ok else 'FAIL')+' | '+name)
if not all(checks.values()): raise SystemExit(1)
print('MASTER FOUNDATION: static subset PASS; full authority acceptance still HOLD')
