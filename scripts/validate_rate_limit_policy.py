#!/usr/bin/env python3
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

client = (ROOT / "app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt").read_text(encoding="utf-8")
auth = (ROOT / "app/src/main/java/io/jarvis/mobile/openai/OpenAiAuthManager.kt").read_text(encoding="utf-8")
orch = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt").read_text(encoding="utf-8")
main = (ROOT / "app/src/main/java/io/jarvis/mobile/MainActivity.kt").read_text(encoding="utf-8")
voice = (ROOT / "app/src/main/java/io/jarvis/mobile/voice/VoiceForegroundService.kt").read_text(encoding="utf-8")
metrics = (ROOT / "app/src/main/java/io/jarvis/mobile/diagnostics/OpenAiCommandMetrics.kt").read_text(encoding="utf-8")

errors = []

def require(ok: bool, message: str) -> None:
    if not ok:
        errors.append(message)

require("retryAfterMillis" in client, "HTTP errors must preserve Retry-After")
require('getHeaderField("Retry-After")' in client, "Responses must read Retry-After")
require("MAX_RATE_LIMIT_RETRIES" in client, "429 retries must be bounded")
require("RATE_LIMIT_BACKOFF_BASE_MS" in client, "429 retry must use exponential backoff")
require("Random.nextLong" in client, "429 retry must include jitter")
require("MAX_RATE_LIMIT_TOTAL_WAIT_MS" in client, "429 retry total wait must be bounded")
require("isRetryableRateLimit()" in client, "429 retryability must distinguish quota/spend failures")
require("credit_balance_exhausted" in client, "credit exhaustion must not be retried")
require("organization_spend_limit_exceeded" in client, "organization spend limit must not be retried")
require("project_spend_limit_exceeded" in client, "project spend limit must not be retried")
require("statusCode == 429" in auth, "auth refresh wrapper must preserve 429 metadata")
require("shouldRetryWithoutVision" in orch, "vision fallback policy must be explicit")
require("error.statusCode == 400" in orch and "error.statusCode == 422" in orch,
        "vision fallback must be limited to request-shape/image failures")
require("OPENAI_RATE_LIMIT" in orch, "429 must produce an explicit truthful command outcome")
require("openAiRequestCount" in orch, "agent outcome must expose per-command request count")
require("onHttpAttempt = recordOpenAiRequest" in orch, "actual HTTP attempts must be counted")
require("MAX_ANDROID_ACTIONS = 4" in orch,
        "Android action budget must be capped at four actions")
require("MAX_PLANNER_ROUNDS" in orch and "MAX_ANDROID_ACTIONS + 1" in orch,
        "Planner may use only one extra completion-verification round")
require("SYSTEM: OpenAI requests: " in main, "UI must expose per-command OpenAI request count")
require("AtomicInteger" in metrics and "AtomicLong" in metrics,
        "OpenAI command metrics must be process-safe")
runtime = (ROOT / "app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt").read_text(encoding="utf-8")
require("AgentRuntime.plan(" in main and "AgentRuntime.executeLocal(" in main and "OpenAiCommandMetrics.record" in runtime,
        "UI commands must record OpenAI request counts")
require("AgentRuntime.plan(" in voice and "AgentRuntime.executeLocal(" in voice and "OpenAiCommandMetrics.record" in runtime,
        "Voice commands must record OpenAI request counts")

if errors:
    print("RATE LIMIT POLICY CONTRACT: FAIL")
    for item in errors:
        print(" - " + item)
    sys.exit(1)

print("RATE LIMIT POLICY CONTRACT: PASS")
