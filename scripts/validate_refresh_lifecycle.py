#!/usr/bin/env python3
"""Refresh lifecycle source contracts; live OAuth verification requires a device."""
from pathlib import Path
import sys

root = Path(__file__).resolve().parents[1]
base = root / 'app/src/main/java/io/jarvis/mobile'
auth = (base / 'openai/OpenAiAuthManager.kt').read_text()
vault = (base / 'storage/TokenVault.kt').read_text()
client = (base / 'openai/OpenAiClient.kt').read_text()
diag = (base / 'diagnostics/RuntimeDiagnostics.kt').read_text()
agent = (base / 'agent/AgentOrchestrator.kt').read_text()
errors = []
def require(ok, message):
    if not ok:
        errors.append(message)
require('synchronized(SESSION_LOCK)' in vault,
        'TokenVault load/save/clear must remain serialized')
require('REFRESH_LOCK = Any()' in auth
        and 'fun refresh(session: OpenAiSession): OpenAiSession = synchronized(REFRESH_LOCK)' in auth,
        'Refresh requests must be single-flight without holding TokenVault storage lock')
require('current.accessToken != session.accessToken' in auth and 'vault.load()' in auth,
        'Concurrent refresh must reuse the latest persisted session')
require('withFreshSession' in auth and 'refreshAttempted' in auth,
        'Each request must have a bounded proactive/fallback refresh budget')
require('EXPIRY_SAFETY_SECONDS = 60L' in auth and
        auth.count('System.currentTimeMillis() / 1000L + EXPIRY_SAFETY_SECONDS') >= 2,
        'Proactive and concurrent refresh must share a 60-second expiry window')
require('error.oauthError == "invalid_grant"' in auth and 'error.statusCode in 400..403' not in auth,
        'OAuth permanent failures must be classified by code, not generic 4xx status')
require('catch (_: JwksFetchException)' in auth and 'throw SessionRefreshException()' in auth,
        'JWKS transport failure must preserve the vault')
require('throw AuthAfterRefreshException()' in auth and 'invalidateRefresh(active)' not in auth,
        'A second expired API response must not clear the rotated refresh token')
require('shouldRetryWithoutVision' in agent and
        'error !is OpenAiHttpException' in agent,
        'Vision fallback must reject auth/network exceptions and preserve exhausted request budgets')
require('tokenExpired' in client and 'statusCode == 401' in auth,
        'Fallback must recognize typed HTTP 401 token_expired only')
require('expectedSubject = session.subject' in auth and 'validateRefreshedIdToken' in auth,
        'Refreshed ID token must validate its signature and original subject')
require('reauthRequired' in auth and 'refreshToken = null' in auth,
        'Rejected refresh must require manual sign-in without losing identity binding')
require('putString("session", encrypt(json)).commit()' in vault,
        'Rotated token bundle must be encrypted and durably saved in one commit')
for source, name in [(client, 'client'), (auth, 'auth')]:
    require('$body' not in source and '$text' not in source and '$event' not in source,
            f'{name}: raw OAuth/API error payloads must not be logged')
for token in ('EXPIRED_REFRESH_AVAILABLE', 'REAUTH_REQUIRED'):
    require(token in diag, f'Passive diagnostic must distinguish {token}')
require('auth.refresh(' not in diag and 'withFreshSession(' not in diag,
        'Runtime self-test must never refresh')
require('latest.accessToken != current.accessToken' in auth
        and 'return@sessionCommit latest' in auth,
        'Refresh completion must not overwrite a newer persisted session')
if errors:
    print('REFRESH LIFECYCLE CONTRACT: FAIL\n' + '\n'.join(errors))
    sys.exit(1)
print('REFRESH LIFECYCLE CONTRACT: PASS')
