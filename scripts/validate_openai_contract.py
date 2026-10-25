#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
errors = []

def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

auth = read("app/src/main/java/io/jarvis/mobile/openai/OpenAiAuthManager.kt")
client = read("app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt")
jwks = read("app/src/main/java/io/jarvis/mobile/openai/JwksValidator.kt")
session = read("app/src/main/java/io/jarvis/mobile/openai/OpenAiSession.kt")
loopback = read("app/src/main/java/io/jarvis/mobile/openai/LoopbackCallbackServer.kt")

# Sign in with ChatGPT dynamic-registration contract.
for required in (
    '"dynamic_agent_client"',
    '"ext_agent_host_id"',
    '"openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"',
    '"https://api.openai.com/v1"',
    '"https://auth.openai.com/api/accounts/authorize',
    '"https://auth.openai.com/api/accounts/oauth/token"',
):
    require(required in auth, "OpenAI auth contract missing: " + required)

require(
    "exchangeCode(" in auth
    and "clientId = issuedClientId" in auth
    and '"client_id" to clientId' in auth,
    "Authorization-code exchange must use the issued client_id",
)
require(
    '"client_id" to session.clientId' in auth,
    "Refresh must reuse the saved issued client_id",
)
require(
    'tokenJson.optString("refresh_token")' in auth,
    "Refresh-token rotation must be persisted",
)
require(
    '"chatgpt.tokens.use.direct"' in auth
    and "canUseChatGptPlan" in session,
    "ChatGPT plan permission must be checked",
)

# ID-token validation contract.
for required in (
    'private const val JWKS_URL = "https://auth.openai.com/.well-known/jwks.json"',
    'private const val ISSUER = "https://auth.openai.com"',
    'require(alg == "RS256")',
    'audienceContains(payload.opt("aud"), expectedAudience)',
    'payload.optString("nonce") == expectedNonce',
    'payload.optLong("exp") > now',
):
    require(required in jwks, "ID-token validation contract missing: " + required)

# Account-specific model catalog.
require(
    'URL("https://api.openai.com/v1/models")' in client,
    "Model list must use the public /v1/models endpoint",
)
for required in ('optJSONArray("models")', '"visibility"', '"list"', '"slug"', '"display_name"'):
    require(required in client, "Model-list contract missing: " + required)

# Direct ChatGPT-plan Responses requirements.
require(
    'URL("https://api.openai.com/v1/responses")' in client,
    "Inference must use the public /v1/responses endpoint",
)
require(
    '.put("store", false)' in client,
    "ChatGPT-plan Responses requests must set store=false",
)
require(
    '.put("stream", true)' in client,
    "ChatGPT-plan Responses requests must set stream=true",
)
require(
    '.put("input", input)' in client,
    "Responses request must carry explicit input history",
)
require(
    '.put("text", JSONObject().put("format", actionPlanFormat()))' in client,
    "Structured output must use Responses text.format",
)
require(
    "backend-api" not in client and "backend-api" not in auth,
    "Private ChatGPT backend-api endpoints must never be used",
)

unsupported_fields = (
    "background",
    "conversation",
    "max_output_tokens",
    "max_tool_calls",
    "metadata",
    "moderation",
    "multi_agent",
    "prompt",
    "prompt_cache_retention",
    "safety_identifier",
    "temperature",
    "top_logprobs",
    "top_p",
    "truncation",
    "user",
)
for field in unsupported_fields:
    require(
        f'.put("{field}"' not in client,
        "Unsupported ChatGPT-plan Responses field present: " + field,
    )

# Stream must terminate only on a documented terminal condition.
for event in (
    '"response.output_text.delta"',
    '"response.completed"',
    '"response.failed"',
    '"response.incomplete"',
    '"error"',
):
    require(event in client, "Responses stream handling missing: " + event)

require(
    'require(completed)' in client,
    "Interrupted Responses streams must not be treated as success",
)
require(
    'getHeaderField("x-request-id")' in client,
    "HTTP failures should preserve the OpenAI request ID when available",
)

require("socket.soTimeout" in loopback
        and "CALLBACK_READ_TIMEOUT_MS" in loopback,
        "Accepted OAuth callback sockets must have a bounded read timeout")
if errors:
    print("\n".join(errors), file=sys.stderr)
    raise SystemExit(1)

print("OpenAI contract OK")
