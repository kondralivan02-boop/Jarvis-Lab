# JarvisLab Cognitive Core: shadow intent evaluation (offline prototype)

**Status:** isolated, **disabled in production**. No `app/` edits, Android permissions, model or network calls, persistence, background services or changes to `scripts/build_lab.sh`. No execution of Android actions. Does not touch CELL.

This implements a deliberately small piece of Cognitive Core Roadmap Stage 04: compare a frozen baseline's *precomputed typed* intents against a candidate and synthetic expected outcomes, without feeding any result back into the actual command path. It deliberately does **not** classify speech, collect history or run a planner. Only counts and safety flags are returned, not raw speech or names. A favorable score means **eligible for human review**, not permission to enable an experiment or to override `OwnerGate`.

The comparator rejects empty or >128-case batches. A candidate is not eligible for review if it changes any previously correct case into an error, removes any camera/screenshot negation or ambiguous capture marker from baseline or expected policy, or fails to improve at least one case. Such aggregate comparisons are deterministic and intentionally stricter than statistical acceptance; they cannot prove correctness for unseen inputs or device behavior.

### Host verification

From repository root:

```bash
bash lab-research/shadow-intent/test-shadow-intent-jvm.sh
```

The script compiles the **real** production `CommandIntent.kt` types plus this isolated evaluator and synthetic fixture cases on a regular JVM. It never launches the Android app. JVM PASS is not `assembleLab` or an A52 device test.

### Next integration gate

Before considering any candidate in Lab: capture a privacy-reviewed, non-secret, manually labelled regression corpus; freeze and review expected outcomes; include false-positive negatives; perform policy review and isolated Gradle build. Do not automatically collect user speech or pull it from diagnostic storage. Do not enable new candidate routes or Android actions on the strength of shadow scores.

### Synthetic, manually labelled baseline corpus

Run `bash lab-research/shadow-intent/test-shadow-intent-jvm.sh` for both the
original typed-intent evaluator tests and the 32-case synthetic classifier
baseline test.

This small, fixed set of **fictional** Russian instructions is author-created
and contains no user speech, names, transcripts, logs, device data or private
messages. Its expected `CommandIntent` values are manually specified test cases,
**not** reviewed by the owner, permissions or model-generated predictions. It compiles against the
real production `CommandIntent.kt`/`IntentClassifier` but does not change them.

Baseline on the fixed fixture set: **27/32 correctly typed**, **5/32**
false-positive action classifications where a person is **asking about** a
command or term instead of **issuing** that command. All seven expected
capture ambiguity/negation safety markers are preserved in this small fixture
set. The failure count is a characteristic of a *hand-picked synthetic suite*,
**not** a real-world accuracy rate, probability estimate, or measured safety
of the Android action path. The baseline is deliberately compared with itself
so the evaluator cannot pretend a better candidate exists; it always reports
`eligibleForHumanReview=false`. The test prints aggregate counts only, not
spoken text. The case labels and sample strings are in the source test by
design, not harvested from user or device logs.

The five known false-positive fixture IDs are `knowledge-alarm`,
`knowledge-timer`, `quote-call`, `discussion-timer`, and
`knowledge-screenshot`. The fixture snapshot intentionally detects drift in
this **unmodified baseline**; when a future classifier change is explicitly
proposed, review and update the expected known-mismatch snapshot separately.
This does **not** authorize automatic routing or a production fix. A future
candidate must be evaluated on a frozen, consented corpus, including wider
negative controls and safety-policy review before any integration.

### Logical speech-act candidate (research only)

`src/LogicalIntentCandidate.kt` implements a small, deterministic decision graph:

1. Normalize a bounded utterance (4,096 characters maximum) without persisting it.
2. Reuse the existing intent classifier's *restrictions* (ambiguous camera/screenshot capture, camera prohibition, screen prohibition). Never drop them.
3. Distinguish an informational request, a direct action request, a prohibition, an ambiguous capture request, a mixed informational/action request, and an unclassified utterance.
4. For information and prohibitions, return `GENERIC_AGENT_TASK` with the original safety markers, never an Android action intent. For ambiguous or mixed statements, request clarification. For direct requests, return the old typed intent for **consideration**, not execution or authorization. For unknown expressions, defer to a separately authorized agent.
5. Emit only typed `SpeechAct`, `NextStep`, `Reason` and `CommandIntent`. No transcript, audio, history, model call, notification, file write or permission authority is exposed.

The candidate is **not wired into the app** and has no permission to invoke the executor. It does not learn autonomously or use memory. The limited Russian patterns are a falsifiable starting point, not a full language-understanding model. `CONSIDER_ACTION` is explicitly **not** permission to act: OwnerGate, IntentActionGuard, local confirmation and completion evidence must remain in the actual application.

The unchanged baseline classifies 27/32 of the synthetic snapshot as expected; this candidate classifies 32/32 on the **same manually authored snapshot**, with zero regressions or losses of the seven captured safety markers. A separate **24-case** scenario suite checks information, prohibition, mixed intent, ambiguous photo, explicit command and unknown intent (50 JVM assertions). Both suites run via `bash lab-research/shadow-intent/test-shadow-intent-jvm.sh`. These tests do not establish real-user performance and may overfit the small synthetic corpus. The evaluator reports eligibility for **human review**, never automatic promotion. The cases are authored by the engineering agent; owner/independent annotation remains pending.

Before production consideration, add counterexamples for polite requests, indirect speech, negations in clauses, embedded quotes, non-Russian queries, adversarial prompts, and compound commands. Review the decision graph with real consented (redacted) test prompts. Then run Android Gradle and A52 acceptance in a **separately approved Lab integration**, while keeping stable Mobile, NeuroVoice and CELL unchanged.

### Current-task logical context + completion evidence (offline research only)

`ReasonedTaskContext.kt` adds an **immutable, in-process value model for a single
current task**, building on `LogicalIntentCandidate.Decision`. This is not CELL,
not persistent memory, not a background agent and not Android code.

A typed task identity consists of positive `taskId` and `epoch`. Information,
prohibition, ambiguity, mixed statements and unknown expressions start with
**zero action steps** and cannot be promoted into an action by late callbacks.
A direct request may contain **1–4 proposed steps**; each step starts without
a receipt. A model's response is **not execution evidence** and is recorded
only as `RESULT_UNVERIFIED`. The model cannot set `STATE_CONFIRMED` through a
receipt tagged `MODEL`. A typed `EXECUTION_ADAPTER` receipt can update one
step; all steps must be confirmed before reaching
`EVIDENCE_READY_FOR_REVIEW`, which is only an **advisory status**, not
permission, an assertion that the screen changed, or final completion.

Out-of-identity/stale-epoch/invalid-step and late terminal receipts are ignored.
Unknown or unverified steps block promotion. Failure, blocked actions, explicit
stop, and cancellation remain terminal. Owner confirmation pauses the
advisory state and **cannot be cleared through a model reply**. No Android
signals are dispatched. Events retain only a typed outcome, no transcript,
reply, token, audio, contact, screenshot or action arguments.

**Security limitation:** `Origin.EXECUTION_ADAPTER` is a supplied data label,
**not cryptographic authentication**. A future integration must create this
receipt exclusively from the existing trusted `LocalActionEvidence` /
`TaskEvidenceLedger` flow. The prototype itself cannot validate the physical
Android state, and it must never be used to bypass `OwnerGate`,
`IntentActionGuard`, confirmation or permission gates. Its `Snapshot` can be
constructed in tests and must not be treated as a source of authority.

`bash lab-research/shadow-intent/test-shadow-intent-jvm.sh` now runs the
independent `ReasonedTaskContextTest.kt` along with the existing baseline,
classifier and speech-act suites. The new test covers model-only "success",
partial evidence, replayed/stale epochs, duplicated and out-of-order receipts,
step count bounds, terminal block/failure/cancellation, pending confirmation,
non-command input and preserved photo prohibitions. A JVM PASS is **not** an
Android build, actual execution receipt, process-death test or device result.

Next: independent review of evidence provenance, explicitly model multi-step
plan revisions and contradictory receipts, then richer negative contexts; only
then consider an opt-in Lab integration with a separate gate and A52 runtime
acceptance. NeuroVoice, CELL, Android service, current APK and stable Mobile
stay untouched.
