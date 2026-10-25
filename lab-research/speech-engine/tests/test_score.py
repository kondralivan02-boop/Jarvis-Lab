import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from score import distance, normalized, read_jsonl, score_asr, score_tts


class ScoreTest(unittest.TestCase):
    def test_normalization_and_edit_distance(self):
        self.assertEqual(normalized("Ёж, ВКЛЮЧИ! Фонарик."), "еж включи фонарик")
        self.assertEqual(distance("абв", "аб"), 1)
        self.assertEqual(distance(["a", "b"], ["a", "c"]), 1)

    def test_empty_tts_reviews_allowed(self):
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as directory:
            path = Path(directory) / "reviews.jsonl"
            path.write_text("", encoding="utf-8")
            self.assertEqual(read_jsonl(path, allow_empty=True), [])
            with self.assertRaises(ValueError):
                read_jsonl(path)

    def test_asr_mismatch_and_metrics(self):
        refs = [{"id": "1", "text": "Джарвис, включи фонарик", "wake": True, "condition": "quiet"},
                {"id": "2", "text": "Не нужно ничего делать", "wake": False, "condition": "noise"}]
        hyp = [{"id": "1", "text": "джарвис включи фонарик", "wake": True, "decode_ms": 100, "pss_mb": 111},
               {"id": "2", "text": "не нужно делать", "wake": True, "decode_ms": 200}]
        result = score_asr(refs, hyp)
        self.assertEqual(result["total"]["samples"], 2)
        self.assertEqual(result["total"]["wer"], 0.1429)
        self.assertEqual(result["wake"]["false_positive_rate"], 1.0)
        self.assertEqual(result["decode_p90_ms"], 200)
        self.assertEqual(result["max_pss_mb"], 111)
        self.assertIsNone(result["end_to_end_p90_ms"])
        with self.assertRaises(ValueError):
            score_asr(refs, hyp[:1])
        with self.assertRaises(ValueError):
            score_asr(refs, hyp + hyp[:1])
        with self.assertRaises(ValueError):
            score_asr(refs, [{**hyp[0], "wake": "true"}, hyp[1]])

    def test_tts_ratings_and_latency(self):
        runs = [{"model": "v1", "sample_id": "1", "audio_ms": 5000, "synthesis_ms": 500, "pss_mb": 120},
                {"model": "v1", "sample_id": "2", "audio_ms": 8000, "synthesis_ms": 1600}]
        reviews = [{"model": "v1", "sample_id": "1", "reviewer": "r1", "naturalness": 4, "intelligibility": 5}]
        result = score_tts(runs, reviews)["by_model"]["v1"]
        self.assertEqual(result["samples"], 2)
        self.assertEqual(result["rtf_p90"], 0.2)
        self.assertEqual(result["naturalness_mean"], 4)
        self.assertEqual(result["pss_coverage"], 1)
        self.assertIsNone(score_tts(runs, [])["by_model"]["v1"]["naturalness_mean"])
        with self.assertRaises(ValueError):
            score_tts(runs, reviews + reviews)
        with self.assertRaises(ValueError):
            score_tts(runs, [{**reviews[0], "naturalness": 6}])
        with self.assertRaises(ValueError):
            score_tts(runs + runs[:1], reviews)


if __name__ == "__main__":
    unittest.main()
