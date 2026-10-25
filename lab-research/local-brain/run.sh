#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1
case "${1:-test}" in
 train) python3 lab-research/local-brain/brain_v2.py train ;;
 verify) node lab-research/local-brain/train.mjs --verify; python3 lab-research/local-brain/brain_v2.py verify ;;
 eval) python3 lab-research/local-brain/brain_v2.py eval; python3 lab-research/local-brain/evaluate_challenges.py ;;
 benchmark) python3 lab-research/local-brain/brain_v2.py benchmark ;;
 test) python3 -m unittest discover -s lab-research/local-brain -p 'test_v*.py'; python3 lab-research/local-brain/test-integration.py; bash lab-research/local-brain/test-kotlin.sh; bash lab-research/local-brain/test-boundary.sh ;;
 *) echo 'usage: bash run.sh train|verify|eval|benchmark|test' >&2; exit 2 ;;
esac
