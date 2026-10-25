#!/usr/bin/env python3
"""Offline, aggregate-only speech benchmark scorer. No audio or text in output."""
import argparse
import json
import math
import re
import sys
from collections import defaultdict
from pathlib import Path


def read_jsonl(path, allow_empty=False):
    rows = []
    for line_number, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        try:
            item = json.loads(line)
        except json.JSONDecodeError as exc:
            raise ValueError(f"{path}:{line_number}: invalid JSON") from exc
        if not isinstance(item, dict):
            raise ValueError(f"{path}:{line_number}: expected object")
        rows.append(item)
    if not rows and not allow_empty:
        raise ValueError(f"{path}: empty dataset")
    return rows


def indexed(rows, key):
    result = {}
    for row in rows:
        value = row.get(key)
        if not isinstance(value, str) or not value.strip() or value in result:
            raise ValueError(f"missing or duplicate {key}: {value!r}")
        result[value] = row
    return result


def normalized(text):
    if not isinstance(text, str):
        raise ValueError("text must be a string")
    return " ".join(re.findall(r"[^\W_]+", text.lower().replace("ё", "е"), re.UNICODE))


def distance(a, b):
    prev = list(range(len(b) + 1))
    for i, token in enumerate(a, 1):
        cur = [i]
        for j, other in enumerate(b, 1):
            cur.append(min(cur[-1] + 1, prev[j] + 1, prev[j - 1] + (token != other)))
        prev = cur
    return prev[-1]


def metric(values, p):
    if not values:
        return None
    ordered = sorted(values)
    return round(ordered[max(0, math.ceil(len(ordered) * p) - 1)], 3)


def number(row, field, required=False, positive=False):
    value = row.get(field)
    if value is None and not required:
        return None
    if type(value) not in (int, float) or not math.isfinite(value) or value < 0 or (positive and value == 0):
        raise ValueError(f"invalid {field} for id {row.get('id', row.get('sample_id'))!r}")
    return float(value)


def score_asr(manifest, predictions):
    expected = indexed(manifest, "id")
    observed = indexed(predictions, "id")
    if expected.keys() != observed.keys():
        raise ValueError(f"sample IDs mismatch: missing={len(expected.keys()-observed.keys())} extra={len(observed.keys()-expected.keys())}")
    groups = defaultdict(lambda: {"count": 0, "word_errors": 0, "words": 0, "char_errors": 0, "chars": 0})
    wake = {"tp": 0, "fn": 0, "fp": 0, "tn": 0}
    decode, end_to_end, pss = [], [], []
    for sample_id, ref in expected.items():
        hyp = observed[sample_id]
        condition = ref.get("condition", "unspecified")
        if not isinstance(condition, str) or not condition or len(condition) > 64:
            raise ValueError("invalid condition")
        reference, transcript = normalized(ref.get("text")), normalized(hyp.get("text"))
        if not reference:
            raise ValueError(f"empty reference: {sample_id}")
        row = groups[condition]
        row["count"] += 1
        words = reference.split()
        row["words"] += len(words)
        row["word_errors"] += distance(words, transcript.split())
        row["chars"] += len(reference.replace(" ", ""))
        row["char_errors"] += distance(reference.replace(" ", ""), transcript.replace(" ", ""))
        if type(ref.get("wake")) is not bool or type(hyp.get("wake")) is not bool:
            raise ValueError(f"wake must be boolean: {sample_id}")
        wake[("tp" if hyp["wake"] else "fn") if ref["wake"] else ("fp" if hyp["wake"] else "tn")] += 1
        for field, dest in (("decode_ms", decode), ("end_to_end_ms", end_to_end), ("pss_mb", pss)):
            value = number(hyp, field)
            if value is not None:
                dest.append(value)
    total = {k: sum(row[k] for row in groups.values()) for k in ("count", "word_errors", "words", "char_errors", "chars")}
    def summary(row):
        return {"samples": row["count"], "wer": round(row["word_errors"] / row["words"], 4),
                "cer": round(row["char_errors"] / row["chars"], 4)}
    return {"kind": "ASR", "total": summary(total), "by_condition": {k: summary(v) for k, v in sorted(groups.items())},
            "wake": {**wake, "recall": round(wake["tp"] / (wake["tp"] + wake["fn"]), 4) if wake["tp"] + wake["fn"] else None,
                     "false_positive_rate": round(wake["fp"] / (wake["fp"] + wake["tn"]), 4) if wake["fp"] + wake["tn"] else None},
            "decode_p50_ms": metric(decode, .5), "decode_p90_ms": metric(decode, .9),
            "end_to_end_p90_ms": metric(end_to_end, .9), "max_pss_mb": max(pss) if pss else None,
            "timing_coverage": {"decode": len(decode), "end_to_end": len(end_to_end), "pss": len(pss)}}


def score_tts(runs, reviews):
    unique = {}
    for row in runs:
        key = (row.get("model"), row.get("sample_id"))
        if not all(isinstance(x, str) and x.strip() for x in key) or key in unique:
            raise ValueError("missing/duplicate TTS model+sample_id")
        unique[key] = row
    scores = defaultdict(list)
    seen = set()
    for row in reviews:
        key = (row.get("model"), row.get("sample_id"))
        reviewer = row.get("reviewer")
        if key not in unique or not isinstance(reviewer, str) or not reviewer.strip() or (*key, reviewer) in seen:
            raise ValueError("invalid/duplicate TTS review")
        seen.add((*key, reviewer))
        for field in ("naturalness", "intelligibility"):
            if type(row.get(field)) is not int or not 1 <= row[field] <= 5:
                raise ValueError(f"{field} must be integer 1..5")
        scores[key].append(row)
    result = {}
    for model in sorted({k[0] for k in unique}):
        samples = [row for (name, _), row in unique.items() if name == model]
        durations, latencies, pss = [], [], []
        for row in samples:
            duration = number(row, "audio_ms", required=True, positive=True)
            synth = number(row, "synthesis_ms", required=True)
            durations.append(synth / duration)
            latencies.append(synth)
            mem = number(row, "pss_mb")
            if mem is not None:
                pss.append(mem)
        rated = [r for key, group in scores.items() if key[0] == model for r in group]
        result[model] = {"samples": len(samples), "synthesis_p50_ms": metric(latencies, .5),
                         "synthesis_p90_ms": metric(latencies, .9), "rtf_p90": metric(durations, .9),
                         "max_pss_mb": max(pss) if pss else None, "pss_coverage": len(pss),
                         "reviews": len(rated), "naturalness_mean": round(sum(r["naturalness"] for r in rated) / len(rated), 3) if rated else None,
                         "intelligibility_mean": round(sum(r["intelligibility"] for r in rated) / len(rated), 3) if rated else None}
    return {"kind": "TTS", "by_model": result, "note": "Ratings are subjective; no automatic voice quality claim."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", choices=["asr", "tts"])
    parser.add_argument("manifest", help="ASR reference JSONL or TTS runs JSONL")
    parser.add_argument("observations", help="ASR predictions JSONL or TTS review JSONL")
    parser.add_argument("--device", default="unspecified", help="self-reported test device; not independently verified")
    args = parser.parse_args()
    try:
        manifest = read_jsonl(args.manifest)
        observations = read_jsonl(args.observations, allow_empty=args.kind == "tts")
        result = score_asr(manifest, observations) if args.kind == "asr" else score_tts(manifest, observations)
    except (ValueError, OSError) as exc:
        parser.error(str(exc))
    result["self_reported_device"] = args.device
    result["privacy"] = "aggregate only; source audio and transcripts not included"
    print(json.dumps(result, ensure_ascii=False, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
