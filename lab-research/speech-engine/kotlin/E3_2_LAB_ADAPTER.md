# E3.2 — TTS release witness and prepared Lab-only speech cycle

Base: `8719f320cc299efbd8a7a9ec7f8feb33173d74a5`.

## Implemented contract

Reuse the existing SpeechCoordinator, HearingEngine and pinned LabHearingBackend.
The coordinator source directory is added only to the Lab source set; debug,
release and diagnosticsLab do not acquire the new adapter. No existing Activity
or service constructs it. No manifest, permissions, OwnerGate, command router,
action authority, CELL or production voice behavior is changed.

- `HearingSpeechAsr` serializes start/cancel and forwards an ASR result only once.
  Its cancellation acknowledgement uses `whenCurrentTurnWorkerReleased`, not
  the early cancelled Result, isBusy, or microphone state. Private engine ownership
  prevents another turn from changing the subscription's identity. Native load,
  inference/reset/close continue on HearingEngine's worker.
- `AcknowledgedSpeechTts` owns one task and a unique utterance ID; no reply queue.
  Cancel-before-start suppresses submission. STOP keeps the coordinator in
  STOPPING until DONE/STOPPED for that exact ID. Other IDs and duplicate callbacks
  cannot release or complete another utterance. Release observers are bounded.
- `AndroidSpeechPlayback` uses a dedicated system TextToSpeech instance on the
  main Handler and AudioFocus. Calls are serialized; inference is owned by the
  external Android TTS service. `stop()` return, isSpeaking and a timeout are not
  release witnesses. ERROR reports failure but retains the audio lease until a
  matching onStop/onDone. An engine omitting those callbacks intentionally blocks
  another cycle. No fake acknowledgement or automatic retry loop exists.
  AudioFocus-loss callbacks are also bound to their original utterance ID, so a
  delayed loss from a completed turn cannot stop playback of the next turn.
- Requests cancelled before submission, failed initialization/focus, unsupported
  input length and rejected speak calls can release without onStop because no
  playback was submitted. The 10-second timer bounds initialization, not audible
  playback. Late init cannot resurrect a cancelled request.
- The dedicated client requires an installed Russian voice marked by Android
  as not requiring network. No voice/model download is initiated. This is a check
  of the installed provider's metadata, not a network audit of that provider.
- `LabSpeechCycleAdapter` is OFF by default and requires both an explicit enable
  and a thread-safe host `mayUseAudio` predicate (also false by default). OFF and
  denied admission construct no models, recorder, TTS instance or coordinator.
  Package must equal io.jarvis.mobile.lab; microphone mute, legacy voice service
  and an existing PCM owner reject admission. Actual microphone permission remains
  checked by AndroidPcmSource. STOP/close are posted without joining native work.

The optional responder returns advisory text only. It is not AgentRuntime and
cannot confer permissions or dispatch Android actions. No audio/transcripts are
persisted, logged or uploaded by these adapters. Pending speech is cleared after
submission/cancellation; no history is accumulated.

## Honest boundary / remaining integration gate

This prepares an executable adapter and compiles it into Lab, but does not switch
the live voice runtime. A future host must prove exclusive suspension of the
legacy one-shot SpeechRecognizer **and** legacy TTS, supply its visible/foreground
microphone lifecycle, and call stop/close on lifecycle/mute/permission revocation.
The existing PcmCapture lease does not describe legacy system SpeechRecognizer
or other applications. A boolean host opt-in is not an Android audio ownership
proof or an authorization permit. No new foreground service is started here.

The ASR witness covers completion of a turn's native use/stream/reset, including
abandoned loaders. It does not assert disposal of a reusable cached model. Close
requests HearingEngine's orderly worker teardown; cached-model destruction is not
an acknowledgement of physical TTS playback release. A callback likewise does
not measure acoustic echo-tail or prove speaker silence on a physical phone.

## Model decision

Keep `scripts/hearing_models.lock.json` unchanged: sherpa-onnx **1.12.14**, Silero
v5.1 and streaming Zipformer small Russian INT8 2025-08-16, with the existing
SHA-256 checks. No new native binary or weights are introduced. System TTS is a
fallback, not a bundled approved neural Russian voice.

Streaming T-one RU remains a separate challenger study: confirm exact weights,
their license/provenance, compatibility with 1.12.14, same-PCM phrase/wake accuracy,
A52 PSS/CPU/latency and cancellation before considering a model change. Nothing
in these synthetic/fake-backend tests evaluates that model or speech quality.

Android API references (not new libraries):
- https://developer.android.com/reference/android/speech/tts/UtteranceProgressListener#onStop(java.lang.String,boolean)
- https://developer.android.com/reference/android/speech/tts/TextToSpeech#stop()
- https://developer.android.com/reference/android/speech/tts/Voice#isNetworkConnectionRequired()
- https://developer.android.com/reference/android/media/AudioFocusRequest

## Checks and next device procedure

Run the coordinator suite, native-release probes, playback/admission host tests,
existing hearing engine and speech-turn recovery regressions, then assembleLab.
Host Android API fakes and fake ASR data are explicitly not Android runtime,
native model accuracy, device latency, memory or battery results.

After a separately reviewed host opt-in: enable JarvisAccessibilityService for
any later action-dependent test; leave the new adapter OFF for the first launch.
With legacy audio owners proven stopped, explicitly enable the isolated cycle,
check natural finish, STOP while loading/listening/responding/speaking, rapid
STOP/start, missing voice/focus and lifecycle loss. Capture technical state only.
PASS requires no new listening before matching playback/native-turn release and
no stale result after STOP. DEVICE TEST remains NOT RUN until an actual session.
