import sys
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Barrier

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from speech_coordinator import SpeechCoordinator, State


class AudioLease:
    def __init__(self):
        self.owner = None

    def acquire(self, owner):
        if self.owner is not None:
            raise AssertionError(f"audio overlap: {self.owner} and {owner}")
        self.owner = owner

    def release(self, owner):
        if self.owner != owner:
            raise AssertionError(f"wrong audio owner: {self.owner} vs {owner}")
        self.owner = None


class FakePort:
    def __init__(self, lease=None, owner=None):
        self.lease = lease
        self.owner = owner
        self.active = False
        self.closed = False
        self.starts = 0
        self.cancels = 0
        self.fail_start = False
        self.fail_cancel = False
        self.callback_during_cancel = False
        self.callbacks = []

    def start(self, *args):
        if self.closed or self.active:
            raise AssertionError("port already active or closed")
        if self.lease:
            self.lease.acquire(self.owner)
        self.active = True
        self.starts += 1
        self.callbacks.append(args[-2:])
        if self.fail_start:
            raise RuntimeError("start failed")

    def cancel(self):
        self.cancels += 1
        if self.fail_cancel:
            raise RuntimeError("cancel failed")
        if self.active:
            self.active = False
            if self.lease:
                self.lease.release(self.owner)
        if self.callback_during_cancel and self.callbacks:
            self.callbacks[-1][1]()

    def close(self):
        self.cancel()
        self.closed = True

    def result(self, value=None, index=-1):
        callback = self.callbacks[index][0]
        if value is None:
            callback()
        else:
            callback(value)

    def error(self, index=-1):
        self.callbacks[index][1]()


class Fixture(unittest.TestCase):
    def setUp(self):
        self.audio = AudioLease()
        self.asr = FakePort(self.audio, "microphone")
        self.processor = FakePort()
        self.tts = FakePort(self.audio, "playback")
        self.engine = SpeechCoordinator(self.asr, self.processor, self.tts)

    def tearDown(self):
        self.engine.close()

    def to_processing(self):
        self.assertTrue(self.engine.start())
        self.assertEqual(self.engine.state, State.LISTENING)
        self.assertEqual(self.audio.owner, "microphone")
        self.asr.result("тест")
        self.assertEqual(self.engine.state, State.PROCESSING)
        self.assertIsNone(self.audio.owner)

    def to_speaking(self):
        self.to_processing()
        self.processor.result("ответ")
        self.assertEqual(self.engine.state, State.SPEAKING)
        self.assertEqual(self.audio.owner, "playback")

    def test_complete_cycle_and_no_self_recognition(self):
        self.to_speaking()
        self.assertFalse(self.asr.active)
        self.assertFalse(self.engine.start())
        self.tts.result()
        self.assertEqual(self.engine.state, State.IDLE)
        self.assertIsNone(self.audio.owner)
        self.assertTrue(self.engine.start())
        self.assertEqual(self.asr.starts, 2)
        self.assertTrue(self.engine.stop())

    def test_stop_at_each_stage_and_late_results(self):
        for stage in (State.LISTENING, State.PROCESSING, State.SPEAKING):
            with self.subTest(stage=stage):
                if stage is State.LISTENING:
                    self.engine.start()
                elif stage is State.PROCESSING:
                    self.to_processing()
                else:
                    self.to_speaking()
                asr_starts, processor_starts, tts_starts = (
                    self.asr.starts, self.processor.starts, self.tts.starts
                )
                self.assertTrue(self.engine.stop())
                self.assertTrue(self.engine.stop())
                self.assertEqual(self.engine.state, State.IDLE)
                self.assertIsNone(self.audio.owner)
                self.assertFalse(self.processor.active)
                self.asr.result("late")
                if self.processor.callbacks:
                    self.processor.result("late")
                if self.tts.callbacks:
                    self.tts.result()
                self.assertEqual(self.engine.state, State.IDLE)
                self.assertEqual((self.asr.starts, self.processor.starts, self.tts.starts),
                                 (asr_starts, processor_starts, tts_starts))

    def test_old_callback_cannot_advance_new_turn(self):
        self.engine.start()
        self.engine.stop()
        self.engine.start()
        self.asr.result("obsolete", index=0)
        self.assertEqual(self.engine.state, State.LISTENING)
        self.assertEqual(self.processor.starts, 0)
        self.asr.result("current", index=1)
        self.assertEqual(self.engine.state, State.PROCESSING)
        self.engine.stop()

    def test_close_ignores_callbacks_and_new_instance_is_independent(self):
        self.to_speaking()
        self.engine.close()
        self.engine.close()
        self.assertFalse(self.engine.start())
        self.assertFalse(self.engine.stop())
        self.assertIsNone(self.audio.owner)
        fresh_asr = FakePort(self.audio, "microphone")
        fresh = SpeechCoordinator(fresh_asr, FakePort(), FakePort(self.audio, "playback"))
        self.assertTrue(fresh.start())
        self.tts.result()
        self.asr.result("late")
        self.assertEqual(fresh.state, State.LISTENING)
        self.assertEqual(self.audio.owner, "microphone")
        fresh.close()

    def test_errors_release_resources(self):
        for stage, port in ((State.LISTENING, self.asr),
                            (State.PROCESSING, self.processor),
                            (State.SPEAKING, self.tts)):
            with self.subTest(stage=stage):
                if stage is State.LISTENING:
                    self.engine.start()
                elif stage is State.PROCESSING:
                    self.to_processing()
                else:
                    self.to_speaking()
                port.error()
                self.assertEqual(self.engine.state, State.IDLE)
                self.assertIsNone(self.audio.owner)
                self.assertIsNotNone(self.engine.last_error)
        self.assertTrue(self.engine.start())
        self.engine.stop()

    def test_invalid_results_and_downstream_start_failures(self):
        self.engine.start()
        self.asr.result(" ")
        self.assertEqual((self.engine.state, self.engine.last_error), (State.IDLE, "empty_asr"))
        self.assertIsNone(self.audio.owner)

        self.engine.start()
        self.asr.result("request")
        self.processor.result("")
        self.assertEqual((self.engine.state, self.engine.last_error), (State.IDLE, "empty_response"))

        self.engine.start()
        self.processor.fail_start = True
        self.asr.result("request")
        self.assertEqual((self.engine.state, self.engine.last_error), (State.IDLE, "response_start"))
        self.processor.fail_start = False

        self.engine.start()
        self.asr.result("request")
        self.tts.fail_start = True
        self.processor.result("answer")
        self.assertEqual((self.engine.state, self.engine.last_error), (State.IDLE, "tts_start"))
        self.assertIsNone(self.audio.owner)
        self.tts.fail_start = False

    def test_duplicate_callbacks_do_not_start_duplicate_work(self):
        self.to_speaking()
        self.asr.result("duplicate")
        self.processor.result("duplicate")
        self.assertEqual(self.processor.starts, 1)
        self.assertEqual(self.tts.starts, 1)
        self.tts.result()
        self.tts.result()
        self.assertEqual(self.engine.state, State.IDLE)
        self.assertIsNone(self.audio.owner)

    def test_start_failure_and_cancel_failure(self):
        self.asr.fail_start = True
        self.assertTrue(self.engine.start())
        self.assertEqual(self.engine.state, State.IDLE)
        self.assertEqual(self.engine.last_error, "asr_start")
        self.assertIsNone(self.audio.owner)
        self.asr.fail_start = False
        self.engine.start()
        self.asr.fail_cancel = True
        self.assertFalse(self.engine.stop())
        self.assertEqual(self.engine.state, State.STOPPING)
        self.assertFalse(self.engine.start())
        self.asr.result("late")
        self.assertEqual(self.processor.starts, 0)
        self.asr.fail_cancel = False
        self.assertTrue(self.engine.stop())
        self.assertIsNone(self.audio.owner)
        self.assertTrue(self.engine.start())
        self.engine.stop()

    def test_cancel_callback_is_ignored(self):
        self.asr.callback_during_cancel = True
        self.tts.callback_during_cancel = True
        self.to_speaking()
        self.tts.result()
        self.assertEqual(self.engine.state, State.IDLE)
        self.assertIsNone(self.audio.owner)

    def test_concurrent_starts_admit_one_turn(self):
        barrier = Barrier(12)

        def attempt(_):
            barrier.wait()
            return self.engine.start()

        with ThreadPoolExecutor(max_workers=12) as pool:
            accepted = list(pool.map(attempt, range(12)))
        self.assertEqual(sum(accepted), 1)
        self.assertEqual(self.asr.starts, 1)
        self.assertEqual(self.audio.owner, "microphone")
        self.engine.stop()

    def test_second_instance_cannot_start_until_first_releases(self):
        other_asr = FakePort(self.audio, "microphone")
        other = SpeechCoordinator(other_asr, FakePort(), FakePort(self.audio, "playback"))
        try:
            self.engine.start()
            self.assertFalse(other.start())
            self.assertEqual(other_asr.starts, 0)
            self.engine.stop()
            self.assertTrue(other.start())
            self.assertEqual(other.state, State.LISTENING)
        finally:
            other.close()


if __name__ == "__main__":
    unittest.main()
