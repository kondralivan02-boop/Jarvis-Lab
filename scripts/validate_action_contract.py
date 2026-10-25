#!/usr/bin/env python3
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
ACTION = ROOT / "app/src/main/java/io/jarvis/mobile/agent/Action.kt"
ENGINE = ROOT / "app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt"
ORCH = ROOT / "app/src/main/java/io/jarvis/mobile/agent/AgentOrchestrator.kt"
CLIENT = ROOT / "app/src/main/java/io/jarvis/mobile/openai/OpenAiClient.kt"

action_text = ACTION.read_text(encoding="utf-8")
engine_text = ENGINE.read_text(encoding="utf-8")
orch_text = ORCH.read_text(encoding="utf-8")
client_text = CLIENT.read_text(encoding="utf-8")

action_names = re.findall(r"(?:data class|data object)\s+([A-Z][A-Za-z0-9_]*)", action_text)
parser_types = sorted(set(re.findall(r'"([a-z_]+)"\s*->\s*Action\.', orch_text)))
schema_types = sorted(set(re.findall(r'\badd\(\s*"([a-z_]+)"', client_text)))

missing_engine = [name for name in action_names if f"Action.{name}" not in engine_text]
missing_schema = sorted(set(parser_types) - set(schema_types))
extra_schema = sorted(set(schema_types) - set(parser_types))

errors = []
if missing_engine:
    errors.append("Actions missing from ActionEngine: " + ", ".join(missing_engine))
if missing_schema:
    errors.append("Planner action types missing from strict schema: " + ", ".join(missing_schema))
if extra_schema:
    errors.append("Strict schema action types missing from parser: " + ", ".join(extra_schema))


if "Alarm setup request sent for" not in engine_text:
    errors.append("Alarm action must report dispatch, not unverified creation")
if "Timer start request sent for" not in engine_text:
    errors.append("Timer action must report dispatch, not unverified start")
if "No alarm app can handle ACTION_SET_ALARM" not in engine_text:
    errors.append("Alarm action must verify an intent handler exists")
if "No alarm app can handle ACTION_SET_TIMER" not in engine_text:
    errors.append("Timer action must verify an intent handler exists")
if "For set_alarm and set_timer" not in client_text:
    errors.append("Planner must preserve alarm/timer dispatch-only semantics")
if "Создание пока не подтверждено." not in orch_text:
    errors.append("Orchestrator must not convert alarm dispatch into confirmed creation")
if "Запуск пока не подтвержден." not in orch_text:
    errors.append("Orchestrator must not convert timer dispatch into confirmed start")


if "Call request sent to" not in engine_text:
    errors.append("Call action must report dispatch, not unverified call state")
if "No phone app can handle ACTION_CALL" not in engine_text:
    errors.append("Call action must verify an intent handler exists")
if "A Call request sent result confirms only" not in client_text:
    errors.append("Planner must preserve call dispatch-only semantics")
if "Состояние вызова пока не подтверждено." not in orch_text:
    errors.append("Orchestrator must not convert call dispatch into confirmed call state")

if errors:
    print("\n".join(errors), file=sys.stderr)
    raise SystemExit(1)

print(
    f"Action contract OK: {len(action_names)} Action classes, "
    f"{len(parser_types)} planner types, {len(schema_types)} schema types"
)
