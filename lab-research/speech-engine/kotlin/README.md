# Jarvis Speech Engine E2 — isolated Kotlin/JVM coordinator

Originally outside Android source sets; E3.2 now compiles this single implementation
into **Lab only**. `enabled` defaults to `false`; no Activity/service constructs
this coordinator. No models, Android
actions, permissions, CELL or production components are added or changed.

## Execution and resource contract

- One accepted turn follows `IDLE → LISTENING → PROCESSING → SPEAKING → IDLE`.
  There is no task queue, executor, polling or retry loop in the coordinator.
- `SpeechAsr`, advisory-only `SpeechResponder` and `SpeechTts` create typed,
  unstarted `SpeechTask` objects. Construction must be bounded and acquire no
  audio resource. `start`, `cancel` and port `close` must return promptly.
- A terminal result begins release of the current task. The next phase starts
  **only after** `cancel(released)` acknowledges actual resource release, including
  completion of any in-flight start/native use. Cancel-before-start must prevent
  that task from starting. Adapters own these guarantees; the coordinator cannot
  forcibly terminate native inference.
- STOP invalidates the generation before requesting cancellation. Late, duplicate
  and reentrant callbacks are ignored. `STOPPING` rejects new turns until release.
  A failed cancel retains the lease; another explicit STOP can retry it.
- `SpeechAudioGate` owns the entire half-duplex cycle, including processing. The
  default gate is process-shared among these experimental coordinators. No new
  listening starts during TTS, and a replacement instance cannot overlap a turn
  still releasing its resources. The gate is separate from Android `PcmCapture`.
- `close()` blocks new work immediately. It reaches `CLOSED` only after task
  release and successful closure of all three owned ports. Failed cancellation
  or port closure leaves `STOPPING`; another `close()` retries only unfinished
  cleanup. Share the gate, not adapter instances. No transcript is logged or
  interpreted as authorization.

Adapter code is never invoked under the state monitor. A pending factory/start
cannot block STOP from invalidating the turn. If an adapter never acknowledges
release, the experiment remains blocked with one outstanding turn rather than
allowing another microphone/playback owner or accumulating tasks.

## Relationship to current Android code

The existing `HearingEngine` already provides worker-confined native ASR and
generation-bound cancellation; `PcmCapture` owns its actual microphone lease.
`VoiceController` and `VoiceForegroundService` own Android TextToSpeech,
utterance IDs, Handler callbacks and lifecycle shutdown. Their contracts are not
direct substitutes for a typed, unstarted task with release acknowledgement:
notably HearingEngine cancellation can precede completion of native work.

This stage does not wrap or duplicate their model/capture implementations.
Future Lab adapters must bridge actual completion to `released`, respect Android
thread affinity and coordinate with the existing microphone lease. They require
separate integration tests. The Python E1 prototype and scorer remain unchanged.

## Reproduce JVM verification

With already installed JDK 17+ and Kotlin compiler (no downloads/installation):

```powershell
./lab-research/speech-engine/kotlin/run-tests.ps1 -Kotlinc /path/to/kotlinc.bat -Java /path/to/java.exe
```

Set `JAVA_HOME` for that shell to the intended JDK if the compiler launcher needs
it. The script writes only `speech-coordinator-tests.jar` next to itself; the JAR
is ignored by Git. Compilation and test failures produce a nonzero exit.

Equivalent commands on a prepared Unix host:

```bash
kotlinc lab-research/speech-engine/kotlin/src/SpeechCoordinator.kt lab-research/speech-engine/kotlin/tests/SpeechCoordinatorJvmTest.kt -jvm-target 17 -include-runtime -d /tmp/speech-coordinator-tests.jar
java -jar /tmp/speech-coordinator-tests.jar
```

Verified on Windows with Kotlin 2.4.21 and Temurin JDK 17.0.20.1: **26 JVM
scenarios PASS**. Tests use explicit result/release callbacks, latches and bounded
future waits; correctness does not depend on `sleep`. They cover full/cancelled
cycles, all STOP stages, stale generations, asynchronous release, multiple
instances, duplicate/reentrant/synchronous results, errors, cleanup retries,
concurrent START, and STOP/close racing factory/start.

Android BUILD: **NOT RUN**. DEVICE TEST: **NOT RUN**. Native model quality,
process death, Android lifecycle, battery/latency and licensing of future weights
remain outside this JVM result. A model that cannot be stopped cannot safely be
replaced before its task acknowledges release.

## E3: gate before real ASR/TTS adapters

A JVM compatibility probe uses the **existing repository HearingEngine**, fake
PCM/model providers, and three isolated processes. It verifies concrete release
ordering, rather than claiming native speech integration:

- Normal ASR completion occurs after microphone release, but before native model close.
- close() during native acquisition suppresses completion callbacks while cleanup
  continues on the worker.
- cancel() during blocked native acquisition emits a cancelled Result **before**
  the loader returns and native model is closed. The callback and isBusy()/
  PcmCapture.anyBusy() alone therefore **cannot** acknowledge release.

Commands from repository root (requires installed Kotlin/JDK, no Android SDK):

```bash
bash lab-research/speech-engine/kotlin/run-hearing-probe.sh
```

On Windows use `lab-research/speech-engine/kotlin/run-hearing-probe.ps1`
with the `-Kotlinc` and `-Java` arguments if needed. Each scenario gets its
own JVM to avoid cross-scenario races on global native acquisition.

**STOP / integration blocker:** Do not connect HearingEngine.cancel() directly
to SpeechTask.cancel(released) by acknowledging its cancellation callback.
Before real Lab wiring, a worker-drained/native-release completion witness (or
equivalent proven method) and an utterance-specific TTS stop/playback release
witness are needed. Existing android runtime, native models, security, and
production code are untouched here. An adapter that cannot prove release must
fail closed in STOPPING, not overlap a second microphone/model owner.

These are source-level integration contract tests, not Android BUILD, DEVICE
TEST or E3 DONE. In the initial authoring environment the probe was smoke-run
against a manually transcribed copy of HearingEngine with a PCM-lease stub;
the checked-in script must be run against original repository sources before
claiming verified compatibility.

## E3.1: native ASR turn release witness (isolated branch)

`HearingEngine.whenCurrentTurnWorkerReleased(callback)` is an additive, opt-in,
turn-specific completion witness: unlike an early cancelled recognition Result,
it fires after the active worker has completed backend load, capture release,
decode and reset (including abandoned native acquisition). Multiple callbacks
are associated with the accepted turn generation, including reentrant starts.
Production callers do not register it. No Lab or stable voice service has been
rewired. The witness does **not** mean the recognizer backend is disposed or that
an Android utterance/TTS player has released playback: those are separate gates.

The actual `HearingReleaseProbe` now asserts the ordering for early cancellation,
normal recognition and close-during-load against repository HearingEngine source.
At E3.1 the next gate was an utterance-specific Android TTS release witness and
a Lab-only adapter joining both interfaces to SpeechCoordinator. E3.2 adds that
prepared bridge; A52 STOP/restart tests remain required before live wiring.

**Model/speed decision:** continue to use the already installed Sherpa ONNX
1.12.14 and RU Zipformer INT8 as a control. Benchmark streaming T-one RU as a
challenger with the same PCM, not as a forced upgrade. Keep system Android TTS as
fallback. Piper Ruslan is preview-only with non-commercial dataset terms; Irina
has unverified voice-data licensing. Neither can be bundled as an approved
commercial voice. Latency, memory, battery and voice quality on A52 remain **NOT
MEASURED**. No new weights, dependencies or Android services are introduced.

## E3.2: utterance-specific playback witness and prepared Lab adapter

See [E3.2 contract and device gate](E3_2_LAB_ADAPTER.md). Unix verification:

```bash
bash lab-research/speech-engine/kotlin/run-tests.sh
bash lab-research/speech-engine/kotlin/run-hearing-probe.sh
bash scripts/test_speech_playback_host.sh
```

`run-tests.ps1` and `run-hearing-probe.ps1` have equivalent updated source lists;
the PowerShell runners themselves have not been executed in the Linux environment.
