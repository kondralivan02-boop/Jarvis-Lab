"""Lab-only speech-cycle coordinator; no Android action or model integration."""

from enum import Enum, auto
from threading import Lock, RLock
from typing import Callable, Protocol


class State(Enum):
    IDLE = auto()
    LISTENING = auto()
    PROCESSING = auto()
    SPEAKING = auto()
    STOPPING = auto()


class Recognizer(Protocol):
    def start(self, result: Callable[[str], None], error: Callable[[], None]) -> None: ...
    def cancel(self) -> None: ...
    def close(self) -> None: ...


class Responder(Protocol):
    """Returns response text only; it has no Android action authority."""

    def start(self, transcript: str, result: Callable[[str], None], error: Callable[[], None]) -> None: ...
    def cancel(self) -> None: ...
    def close(self) -> None: ...


class Speaker(Protocol):
    def start(self, text: str, complete: Callable[[], None], error: Callable[[], None]) -> None: ...
    def cancel(self) -> None: ...
    def close(self) -> None: ...


class SpeechCoordinator:
    """One bounded turn; callbacks are guarded by instance-local generation.

    Adapters must make start/cancel/close bounded and release their resource on
    cancel. Callbacks may arrive synchronously or from another thread. The lock
    serializes transitions and resource handoff, so the microphone is released
    before processing and playback begins. No requests are queued.
    """

    _owner_lock = Lock()
    _owner = None

    def __init__(self, recognizer: Recognizer, responder: Responder, speaker: Speaker):
        self._recognizer = recognizer
        self._responder = responder
        self._speaker = speaker
        self._lock = RLock()
        self._generation = 0
        self._closed = False
        self._state = State.IDLE
        self._active = None
        self.last_error = None

    @property
    def state(self) -> State:
        with self._lock:
            return self._state

    def start(self) -> bool:
        with self._lock:
            if self._closed or self._state is not State.IDLE:
                return False
            with SpeechCoordinator._owner_lock:
                if SpeechCoordinator._owner is not None:
                    return False
                SpeechCoordinator._owner = self
            self._generation += 1
            generation = self._generation
            self.last_error = None
            self._state = State.LISTENING
            self._active = self._recognizer
            try:
                self._recognizer.start(
                    lambda text: self._recognized(generation, text),
                    lambda: self._error(generation, State.LISTENING, "asr"),
                )
            except Exception:
                self._error(generation, State.LISTENING, "asr_start")
            return self._state is not State.STOPPING

    def _current(self, generation: int, state: State) -> bool:
        return not self._closed and self._generation == generation and self._state is state

    def _recognized(self, generation: int, text: str) -> None:
        with self._lock:
            if not self._current(generation, State.LISTENING):
                return
            if not isinstance(text, str) or not text.strip():
                self._error(generation, State.LISTENING, "empty_asr")
                return
            self._state = State.PROCESSING
            if not self._release_active():
                return
            self._active = self._responder
            try:
                self._responder.start(
                    text,
                    lambda response: self._responded(generation, response),
                    lambda: self._error(generation, State.PROCESSING, "response"),
                )
            except Exception:
                self._error(generation, State.PROCESSING, "response_start")

    def _responded(self, generation: int, text: str) -> None:
        with self._lock:
            if not self._current(generation, State.PROCESSING):
                return
            if not isinstance(text, str) or not text.strip():
                self._error(generation, State.PROCESSING, "empty_response")
                return
            self._state = State.SPEAKING
            if not self._release_active():
                return
            self._active = self._speaker
            try:
                self._speaker.start(
                    text,
                    lambda: self._spoken(generation),
                    lambda: self._error(generation, State.SPEAKING, "tts"),
                )
            except Exception:
                self._error(generation, State.SPEAKING, "tts_start")

    def _spoken(self, generation: int) -> None:
        with self._lock:
            if self._current(generation, State.SPEAKING):
                self._state = State.IDLE
                if self._release_active():
                    self._release_owner()

    def _error(self, generation: int, state: State, reason: str) -> None:
        with self._lock:
            if self._current(generation, state):
                self.last_error = reason
                self._generation += 1
                self._state = State.STOPPING
                if self._release_active():
                    self._state = State.IDLE
                    self._release_owner()

    def _release_owner(self) -> None:
        with SpeechCoordinator._owner_lock:
            if SpeechCoordinator._owner is self:
                SpeechCoordinator._owner = None

    def _release_active(self) -> bool:
        active = self._active
        if active is None:
            return True
        self._active = None
        try:
            active.cancel()
        except Exception:
            self._active = active
            self.last_error = "cancel"
            self._state = State.STOPPING
            return False
        return True

    def stop(self) -> bool:
        """Invalidate callbacks first; stay STOPPING if release fails."""
        with self._lock:
            if self._closed:
                return False
            if self._state is State.IDLE:
                return True
            self._generation += 1
            self._state = State.STOPPING
            if not self._release_active():
                return False
            self._state = State.IDLE
            self._release_owner()
            return True

    def close(self) -> None:
        with self._lock:
            if self._closed:
                return
            self._closed = True
            self._generation += 1
            self._state = State.STOPPING
            released = self._release_active()
            for adapter in (self._recognizer, self._responder, self._speaker):
                try:
                    adapter.close()
                except Exception:
                    self.last_error = "close"
                    released = False
            if released:
                self._active = None
                self._state = State.IDLE
                self._release_owner()
