#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v python3 >/dev/null || { echo 'BLOCKED: missing python3' >&2; exit 2; }
command -v kotlinc >/dev/null || { echo 'BLOCKED: missing kotlinc' >&2; exit 2; }
command -v java >/dev/null || { echo 'BLOCKED: missing java' >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
python3 - "$repo_root/app/src/lab/java/io/jarvis/mobile/agent/runtime/CognitiveRuntimeFeature.kt" "$tmp/Contract.kt" <<'PY'
from pathlib import Path
import sys
source = Path(sys.argv[1]).read_text(encoding='utf-8')
start = '                val nextIndex = sample.actualIndex + if (sample.targetIndex > sample.actualIndex) 1 else -1'
end = '                val key = "audio.media.volume.index"'
if source.count(start) != 1 or source.count(end) != 1:
    raise SystemExit('BLOCKED: CG-05 volume step source anchors changed')
fragment = source[source.index(start):source.index(end)]
if ('val percent = kotlin.math.ceil(nextIndex * 100.0 / sample.maximum).toInt()' not in fragment or
    'sample.maximum * percent.toLong() / 100 != nextIndex.toLong()' not in fragment or
    'Decision.Stop("UNREPRESENTABLE_VOLUME_STEP")' not in fragment):
    raise SystemExit('BLOCKED: CG-05 volume step contract changed')
# Compile the verbatim proposal arithmetic from production source, not a copied implementation.
fixture = '''
data class Sample(val actualIndex: Int, val targetIndex: Int, val maximum: Int)
sealed interface Verdict {
    data object GoalObserved : Verdict
    data class Stop(val reason: String) : Verdict
    data class Step(val percent: Int) : Verdict
}
object CognitivePlanSource {
    object Decision {
        fun Stop(reason: String): Verdict = Verdict.Stop(reason)
    }
}
fun propose(sample: Sample): Verdict {
    require(sample.maximum > 0 && sample.actualIndex in 0..sample.maximum && sample.targetIndex in 0..sample.maximum)
    if (sample.actualIndex == sample.targetIndex) return Verdict.GoalObserved
''' + fragment + '''
    return Verdict.Step(percent)
}
fun main() {
    var checks = 0
    fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    for (max in listOf(1, 2, 3, 7, 15, 16, 31, 100, 101, 300, 301, 1000)) {
        for (index in 0..max) {
            for (target in listOf(0, max, index)) {
                val verdict = propose(Sample(index, target, max))
                if (index == target) {
                    verify(verdict == Verdict.GoalObserved, "already observed max=$max index=$index")
                    continue
                }
                val next = index + if (target > index) 1 else -1
                val representable = (0..100).any { max.toLong() * it / 100L == next.toLong() }
                when (verdict) {
                    is Verdict.Step -> verify(representable && verdict.percent in 0..100 &&
                        max.toLong() * verdict.percent / 100L == next.toLong(),
                        "step skips an index max=$max index=$index target=$target")
                    is Verdict.Stop -> verify(!representable && verdict.reason == "UNREPRESENTABLE_VOLUME_STEP",
                        "unexpected refusal max=$max index=$index target=$target")
                    else -> error("unexpected observed verdict max=$max index=$index target=$target")
                }
            }
        }
    }
    val extreme = Int.MAX_VALUE
    for (index in listOf(0, 1, extreme - 1, extreme)) {
        for (target in listOf(0, extreme)) {
            val verdict = propose(Sample(index, target, extreme))
            if (index == target) verify(verdict == Verdict.GoalObserved, "extreme already observed")
            else if (verdict is Verdict.Step) {
                val next = index + if (target > index) 1 else -1
                verify(extreme.toLong() * verdict.percent / 100L == next.toLong(), "extreme index skipped")
            } else verify(verdict is Verdict.Stop, "extreme unexpected verdict")
        }
    }
    println("CG05 VOLUME STEP CONTRACT: PASS checks=$checks; source=verbatim-extracted; Android=NOT_RUN")
}
'''
Path(sys.argv[2]).write_text(fixture, encoding='utf-8')
PY
kotlinc "$tmp/Contract.kt" -include-runtime -d "$tmp/contract.jar"
java -jar "$tmp/contract.jar"
