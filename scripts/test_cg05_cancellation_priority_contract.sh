#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
command -v python3 >/dev/null || { echo 'BLOCKED: missing python3' >&2; exit 2; }
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
python3 - "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/CognitiveRuntimeFeature.kt" \
    "$repo_root/app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt" "$tmp/Contract.kt" <<'PY'
from pathlib import Path
import sys
feature = Path(sys.argv[1]).read_text(encoding='utf-8')
runtime = Path(sys.argv[2]).read_text(encoding='utf-8')
start_finish = '    fun finish(source: CognitivePlanSource, outcome: AgentOrchestrator.Outcome) {'
end_finish = '    fun match(command:'
start_mapping = '                CognitiveRuntimeFeature.finish(cognitive, outcome)\n                when {'
end_mapping = '                }\n            }\n        }\n        val result = if (stagedInLab()) {'
for label, source, start, end in (
    ('finish', feature, start_finish, end_finish),
    ('mapping', runtime, start_mapping, end_mapping),
):
    if source.count(start) != 1 or source.count(end) != 1:
        raise SystemExit(f'BLOCKED: {label} source anchors changed')
finish = feature[feature.index(start_finish):feature.index(end_finish)]
block = runtime[runtime.index(start_mapping) + len('                CognitiveRuntimeFeature.finish(cognitive, outcome)\n'):runtime.index(end_mapping)] + '                }'
fixture = '''
import java.util.concurrent.CancellationException
interface CognitivePlanSource { val taskId: Long; fun active(): Boolean }
object AgentOrchestrator {
    data class Outcome(val results: List<String>, val reply: String = "observed", val pendingConfirmation: Any? = null)
}
object TaskEvidenceLedger {
    enum class Status { NONE, CANCELLED, RETURNED_UNVERIFIED, PENDING, FAILED, BLOCKED }
    data class ActionReceipts(val failed: Int = 0)
    data class Snapshot(val actionReceipts: ActionReceipts)
    var status = Status.NONE
    var failures = 0
    fun modelReturned(id: Long) { status = Status.RETURNED_UNVERIFIED }
    fun cancelled(id: Long) { status = Status.CANCELLED }
    fun pendingConfirmation(id: Long) { status = Status.PENDING }
    fun failed(id: Long) { status = Status.FAILED }
    fun blocked(id: Long) { status = Status.BLOCKED }
    fun get(id: Long): Snapshot = Snapshot(ActionReceipts(failures))
}
''' + finish + '''
fun mapResult(cognitive: CognitivePlanSource, outcome: AgentOrchestrator.Outcome): Result<String> =
''' + block + '''
fun main() {
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    fun scenario(active: Boolean, results: List<String>, expected: TaskEvidenceLedger.Status,
                 cancelled: Boolean, failures: Int = 0, pending: Boolean = false) {
        TaskEvidenceLedger.status = TaskEvidenceLedger.Status.NONE
        TaskEvidenceLedger.failures = failures
        val source = object : CognitivePlanSource {
            override val taskId = 17L
            override fun active() = active
        }
        val outcome = AgentOrchestrator.Outcome(results, pendingConfirmation = if (pending) Any() else null)
        finish(source, outcome)
        val result = mapResult(source, outcome)
        verify(TaskEvidenceLedger.status == expected, "ledger mismatch active=$active results=$results")
        verify(if (cancelled) result.exceptionOrNull() is CancellationException else
            (if (expected == TaskEvidenceLedger.Status.RETURNED_UNVERIFIED) result.isSuccess else result.isFailure),
            "result mismatch active=$active results=$results")
    }
    scenario(false, listOf("GOAL_OBSERVED_UNATTRIBUTED"), TaskEvidenceLedger.Status.CANCELLED, true)
    scenario(true, listOf("CANCELLED_STOP", "GOAL_OBSERVED_UNATTRIBUTED"), TaskEvidenceLedger.Status.CANCELLED, true)
    scenario(true, listOf("GOAL_OBSERVED_UNATTRIBUTED"), TaskEvidenceLedger.Status.RETURNED_UNVERIFIED, false)
    scenario(true, listOf("STOPPED: EXECUTION_FAILED"), TaskEvidenceLedger.Status.FAILED, false, failures=1)
    scenario(true, listOf("WAITING_CONFIRMATION"), TaskEvidenceLedger.Status.PENDING, false, pending=true)
    scenario(true, emptyList(), TaskEvidenceLedger.Status.BLOCKED, false)
    println("CG05 CANCELLATION PRIORITY CONTRACT: PASS checks=$checks; source=verbatim-extracted; Android=NOT_RUN")
}
'''
Path(sys.argv[3]).write_text(fixture, encoding='utf-8')
PY
kotlinc "$tmp/Contract.kt" -include-runtime -d "$tmp/contract.jar"
java -jar "$tmp/contract.jar"
