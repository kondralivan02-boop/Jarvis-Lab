#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export OPENBLAS_NUM_THREADS=1
python3 - "$root" "$tmp/cases.tsv" <<'PY'
import base64,json,sys
from pathlib import Path
root=Path(sys.argv[1]);sys.path.insert(0,str(root/'lab-research/local-brain'))
import brain_v1 as b
import brain_v2 as v
d=json.loads((v.OUT/'model-int8.json').read_text());m=v.Network.from_export(d)
with open(sys.argv[2],'w') as f:
 for split in ['dev','frozen','safety','regression']:
  for r in b.read(split):
   p=b.predict(m,r['text'],d['threshold'],d['margin_threshold'])
   f.write('\t'.join([base64.b64encode(r['text'].encode()).decode(),p['speech_act'],p['decision'],p['capability_id'] or 'null',str(p['score'])])+'\n')
PY
kotlinc "$root/app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainContract.kt" \
 "$root/app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainModel.kt" \
 "$root/lab-research/local-brain/LocalBrainModelTest.kt" -include-runtime -d "$tmp/brain.jar"
java -jar "$tmp/brain.jar" "$root/lab-research/local-brain/v2/model-int8.bin" "$tmp/cases.tsv"

# Strict Cyrillic veto regression uses the same checked-in INT8 weights.
kotlinc "$root/app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainContract.kt" \
 "$root/app/src/lab/java/io/jarvis/mobile/localbrain/LocalBrainModel.kt" \
 "$root/lab-research/local-brain/LocalBrainVetoUnicodeTest.kt" -include-runtime -d "$tmp/brain-veto.jar"
java -jar "$tmp/brain-veto.jar" "$root/lab-research/local-brain/v2/model-int8.bin"
