"""Negative controls for migrated safety validators; production files stay untouched."""
from contextlib import redirect_stdout, redirect_stderr
from io import StringIO
from pathlib import Path
import runpy
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
READ = Path.read_text
MAIN = 'app/src/main/java/io/jarvis/mobile/MainActivity.kt'
ORCH = 'app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt'
ACCESS = 'app/src/main/java/io/jarvis/mobile/accessibility/JarvisAccessibilityService.kt'

def accepted(script, target=None, old=None, new=None):
    def read(path, *args, **kwargs):
        content = READ(path, *args, **kwargs)
        if target and path.resolve() == (ROOT / target).resolve():
            if old not in content:
                raise RuntimeError('mutation no longer matches production source')
            content = content.replace(old, new, 1)
        return content
    with patch.object(Path, 'read_text', read), redirect_stdout(StringIO()), redirect_stderr(StringIO()):
        try:
            runpy.run_path(str(ROOT / 'scripts' / script), run_name='__main__')
        except (AssertionError, ValueError):
            return False
        except SystemExit as error:
            return error.code in (None, 0)
    return True

scripts = ['validate_agent_navigation.py', 'validate_master_foundation_wiring.py',
           'validate_ui_contract.py', 'validate_voice_startup.py']
for script in scripts:
    assert accepted(script), script + ' rejected unchanged source'
cases = [
    ('validate_agent_navigation.py', ORCH, 'val pendingAppOpenVerification =', 'val removedAppGate ='),
    ('validate_agent_navigation.py', ORCH, 'val pendingNotificationOpenVerification =', 'val removedNotificationGate ='),
    ('validate_agent_navigation.py', ORCH, 'val obj = actions?.optJSONObject(0)', 'val obj = null'),
    ('validate_master_foundation_wiring.py', ACCESS,
     'override fun onInterrupt() {\n        invalidatePendingLabConfirmation()', 'override fun onInterrupt() {'),
    ('validate_master_foundation_wiring.py', ACCESS,
     'override fun onDestroy() {\n        invalidatePendingLabConfirmation()', 'override fun onDestroy() {'),
    ('validate_ui_contract.py', MAIN,
     'if (VoiceForegroundService.serviceRunning || voiceModeStartRequested || voiceModeStopPending) {',
     'if (VoiceForegroundService.serviceRunning || voiceModeStartRequested) {'),
    ('validate_ui_contract.py', MAIN, 'waitForVoiceModeStart(50)', 'waitForVoiceModeStart(1000)'),
    ('validate_ui_contract.py', MAIN,
     'remainingChecks == 0 -> {\n                    voiceModeStartRequested = false',
     'remainingChecks == 0 -> {\n                    voiceModeStartRequested = true'),
    ('validate_voice_startup.py', MAIN,
     'if (!ownerGate.canExecuteAndroidActions(session)) return', 'if (false) return'),
    ('validate_voice_startup.py', 'scripts/build_lab.sh',
     '    bash scripts/test_hearing_warmup.sh\n', ''),
]
for case in cases:
    assert not accepted(*case), 'unsafe mutation accepted: ' + str(case[:3])
try:
    accepted(scripts[0], ORCH, 'NONEXISTENT_MUTATION_TARGET_20261025', 'removed')
except RuntimeError as error:
    assert str(error) == 'mutation no longer matches production source'
else:
    raise AssertionError('missing mutation target was counted as a rejected unsafe mutation')
print(f'MIGRATION VALIDATORS: {len(scripts)} positive + {len(cases)} negative controls PASS')
