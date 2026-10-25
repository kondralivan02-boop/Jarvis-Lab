package io.jarvis.mobile.localbrain

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.Looper
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.jarvis.mobile.BuildConfig
import io.jarvis.mobile.agent.Action
import io.jarvis.mobile.agent.AgentCommandCancellation
import io.jarvis.mobile.agent.AndroidOperationAuthority
import io.jarvis.mobile.agent.runtime.LocalBrainShadowObserver
import io.jarvis.mobile.agent.runtime.TaskContext
import io.jarvis.mobile.agent.runtime.ShadowTaskQueue
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveAndroidVolumeObservation
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveAndroidTorchObservation
import io.jarvis.mobile.agent.runtime.cognitive.GoalReasoningCore as Core
import io.jarvis.mobile.agent.runtime.cognitive.CognitiveStepHandoff as Handoff
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Explicit session opt-in, diagnostics ONLY. No ActionEngine/Android mutation/cloud. */
object LocalBrainFeature {
    private const val MODEL_SHA="ff7cd0f3b4db55fdc55593988f3240d06e6696ae91a20563dfe755b07ca1518c"
    @Volatile private var enabled=false // never persisted; process restart is OFF
    private val generation=AtomicLong()
    private val captureSequence=AtomicLong()
    private val attempts=AtomicLong();private val candidates=AtomicLong();private val failures=AtomicLong();private val inspected=AtomicLong()
    private val pool=ThreadPoolExecutor(0,1,10,TimeUnit.SECONDS,ArrayBlockingQueue(1),
        { r -> Thread(r,"Jarvis-LB-shadow").apply { isDaemon=true } },ThreadPoolExecutor.AbortPolicy())

    fun attach(context:Context,panel:LinearLayout) {
        if(!BuildConfig.APPLICATION_ID.endsWith(".lab") || !BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED) return
        val app=context.applicationContext
        panel.addView(TextView(context).apply { text="Локальная модель: цели и наблюдения; действия только через подтверждение и Android-проверки." })
        panel.addView(Switch(context).apply {
            text="Локальная модель — shadow (сброс OFF после перезапуска)"
            isChecked=enabled
            setOnCheckedChangeListener { _,on ->
                enabled=on;generation.incrementAndGet();pool.queue.clear()
                // An experiment opt-out revokes any unconsumed voice ticket.
                // The existing native gate remains the only dispatch authority.
                if (!on) io.jarvis.mobile.agent.ConfirmationTicketGate.invalidateAll()
                if(!on) LocalBrainShadowObserver.install(null)
                else LocalBrainShadowObserver.install(object : LocalBrainShadowObserver.Sink {
                    override fun enqueue(text: String, task: TaskContext.Task, active: () -> Boolean) =
                        enqueue(app, text, task, active)

                    override fun observeAcceptedMeaning(
                        text: String, meaning: TaskContext.MeaningSnapshot, active: () -> Boolean
                    ) = enqueueBorrowed(app, text, meaning, active)
                })
            }
        })
        panel.addView(android.widget.Button(context).apply {
            text="Отчёт локальной модели"
            setOnClickListener {
                android.app.AlertDialog.Builder(context).setTitle("LB shadow: не доказательство исполнения")
                    .setMessage("Включено: $enabled\nПроверок: ${attempts.get()}\nКандидатов: ${candidates.get()}\nNative preview: ${inspected.get()}\nОшибок/отказов: ${failures.get()}\nAndroid-действия из модели: 0")
                    .setPositiveButton("Закрыть",null).show()
            }
        })
    }
    private fun enqueue(context:Context,text:String,task:TaskContext.Task,active:()->Boolean) {
        val epoch=task.cancellationEpoch
        val ownGeneration=generation.get()
        fun valid()=enabled && ownGeneration==generation.get() && active() &&
            AgentCommandCancellation.isActive(epoch) && TaskContext.isFresh(task)
        if(!valid()) { TaskContext.cancel(task); return }
        // Reject overflow explicitly. The newest shadow task must not remain QUEUED
        // when a saturated one-slot worker silently discards its Runnable.
        ShadowTaskQueue.submit(pool,task) {
            try {
                if(!valid()) return@submit
                // Loading, JNI-free inference and release all happen on this worker.
                check(Looper.myLooper()!=Looper.getMainLooper())
                val lock=context.getSystemService(KeyguardManager::class.java) ?: return@submit
                if(lock.isDeviceLocked || lock.isKeyguardLocked) return@submit
                AndroidOperationAuthority.requireOwner(context)
                if(!valid()) return@submit
                attempts.incrementAndGet()
                val result=inferModel(context,text)
                if(!valid()) return@submit
                if(result.decision==LocalBrainContract.Decision.CANDIDATE_ONLY) candidates.incrementAndGet()
                val wantsVolume=result.capability in setOf(
                    LocalBrainContract.Capability.VOLUME_UP, LocalBrainContract.Capability.VOLUME_DOWN)
                val wantsTorch=result.capability in setOf(
                    LocalBrainContract.Capability.FLASHLIGHT_ON, LocalBrainContract.Capability.FLASHLIGHT_OFF)
                if((wantsVolume || wantsTorch) && valid()) {
                    // taskId stays the shadow identity. captureSequence below is only
                    // the Android observation number and must not be reused as either.
                    val inspecting=TaskContext.advance(task,TaskContext.Stage.INSPECTING) ?: return@submit
                    if(wantsVolume) {
                        val audio=context.getSystemService(AudioManager::class.java) ?: return@submit
                        val index=audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        val max=audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        if(max<=0 || index !in 0..max || !valid()) return@submit
                        val now=SystemClock.elapsedRealtime()
                        val world=Core.World(captureSequence.incrementAndGet(),listOf(
                            Core.Observation(Core.Fact("audio.media.volume.index",index.toString()),now,Core.Source.DEVICE_ADAPTER),
                            Core.Observation(Core.Fact("audio.media.volume.max",max.toString()),now,Core.Source.DEVICE_ADAPTER)))
                        val symbolic=LocalBrainGoalAdapter.inspect(result,world,epoch,AgentCommandCancellation.snapshot(),now,
                            ownerReady=true,unlocked=!lock.isDeviceLocked && !lock.isKeyguardLocked,isActive=::valid)
                        if(symbolic is LocalBrainGoalAdapter.Verdict.Hypothesis && symbolic.proposal is Core.Proposal.Plan && valid()) {
                            val target=symbolic.proposal.steps.first().expectedEffects.single().value.toInt()
                            val percent=kotlin.math.ceil(target*100.0/max).toInt().coerceIn(0,100)
                            // Reuse native owner/epoch/context checks; NEVER execute the returned Action.
                            val preview=CognitiveAndroidVolumeObservation.inspectReadOnly(context,inspecting.taskId,epoch,percent)
                            if(preview.isSuccess && valid() &&
                                TaskContext.publish(inspecting,AgentCommandCancellation.snapshot())!=null) inspected.incrementAndGet()
                        }
                    } else {
                        // The Android system reports the actual torch state via a short-lived
                        // CameraManager callback. Never write torch state from model output.
                        val requested = result.capability == LocalBrainContract.Capability.FLASHLIGHT_ON
                        val preview = CognitiveAndroidTorchObservation.inspectReadOnly(
                            context, inspecting.taskId, epoch, requested
                        )
                        if(preview.isSuccess && valid() &&
                            TaskContext.publish(inspecting,AgentCommandCancellation.snapshot())!=null) inspected.incrementAndGet()
                    }
                }
            } catch (_:Exception) { if(valid()) failures.incrementAndGet() }
            finally {
                if(AgentCommandCancellation.isActive(epoch)) TaskContext.close(task) else TaskContext.cancel(task)
            }
        }
    }
    /**
     * Borrowed, read-only model observation. The voice owner retains TaskContext:
     * no TaskContext.begin/advance/publish/cancel/close from this worker or rejection.
     * Its prediction is diagnostic and never overrides the typed two-turn meaning.
     */
    private fun enqueueBorrowed(
        context: Context, text: String, meaning: TaskContext.MeaningSnapshot, active: () -> Boolean
    ) {
        val token=meaning.token
        val ownGeneration=generation.get()
        fun valid()=enabled && ownGeneration==generation.get() && active() &&
            AgentCommandCancellation.isActive(token.epoch) &&
            TaskContext.meaning(token,token.epoch)==meaning
        if(!valid()) return
        try {
            pool.execute {
                try {
                    if(!valid()) return@execute
                    check(Looper.myLooper()!=Looper.getMainLooper())
                    val lock=context.getSystemService(KeyguardManager::class.java) ?: return@execute
                    if(lock.isDeviceLocked || lock.isKeyguardLocked) return@execute
                    AndroidOperationAuthority.requireOwner(context)
                    if(!valid()) return@execute
                    attempts.incrementAndGet()
                    val result=inferModel(context,text)
                    if(!valid()) return@execute
                    if(result.decision==LocalBrainContract.Decision.CANDIDATE_ONLY)
                        candidates.incrementAndGet()
                    // No native preview here: the accepted task belongs to Voice.
                    // Core's existing structured shadow handles separate read-only facts.
                } catch (_: Exception) {
                    if(valid()) failures.incrementAndGet()
                }
            }
        } catch (_: RejectedExecutionException) {
            // A rejected diagnostic must never cancel the live voice meaning.
        }
    }

    /**
     * Existing voice worker may request a bounded, reviewed torch hypothesis.
     * The model never executes Android actions, issues tickets or supplies authority.
     * This is only usable from the active Lab voice worker after explicit opt-in.
     */
    fun voiceReviewEnabled(): Boolean =
        BuildConfig.APPLICATION_ID == "io.jarvis.mobile.lab" &&
            BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED && enabled

    fun voiceReviewStamp(): Long? = if (voiceReviewEnabled()) generation.get() else null
    fun voiceReviewCurrent(stamp: Long): Boolean =
        voiceReviewEnabled() && generation.get() == stamp

    /**
     * The native observer may prove that a goal is already satisfied without
     * dispatching an action. A proposal needing an effect still requires the
     * existing operation-bound owner confirmation. Neither verdict is authority.
     */
    sealed interface VoiceTorchReview {
        data class RequiresConfirmation(val action: Action.SetFlashlight) : VoiceTorchReview
        data class GoalAlreadyObserved(val enabled: Boolean) : VoiceTorchReview
    }

    fun reviewVoiceTorchCandidate(
        context: Context, text: String, taskId: Long, cancellationEpoch: Long,
        active: () -> Boolean
    ): VoiceTorchReview? {
        if (!voiceReviewEnabled() || taskId <= 0 || cancellationEpoch < 0 ||
            text.isBlank() || text.length > 128 ||
            Looper.myLooper() == Looper.getMainLooper()) return null
        val stamp = generation.get()
        fun live(): Boolean = voiceReviewEnabled() && generation.get() == stamp &&
            AgentCommandCancellation.isActive(cancellationEpoch) &&
            runCatching { active() }.getOrDefault(false)
        if (!live()) return null
        // Uncalibrated neural scores are never permission. Only a narrow
        // model hypothesis can be considered for explicit owner confirmation.
        val candidate = runCatching { inferModel(context, text) }.getOrNull() ?: return null
        if (!live() || candidate.decision != LocalBrainContract.Decision.CANDIDATE_ONLY ||
            candidate.constraints.isNotEmpty() || candidate.missingSlots.isNotEmpty()) return null
        val requested = when (candidate.capability) {
            LocalBrainContract.Capability.FLASHLIGHT_ON -> true
            LocalBrainContract.Capability.FLASHLIGHT_OFF -> false
            else -> return null
        }
        if (candidate.slots != LocalBrainContract.Slots(enabled = requested)) return null
        // The real Android observer owns the device-state provenance; the
        // symbolic Core/adapter alone cannot attest the flashlight state.
        val preview = CognitiveAndroidTorchObservation.inspectReadOnly(
            context, taskId, cancellationEpoch, requested
        ).getOrNull() ?: return null
        if (!live()) return null
        val lock = context.getSystemService(KeyguardManager::class.java) ?: return null
        if (lock.isDeviceLocked || lock.isKeyguardLocked || !live()) return null
        if (preview.handoff is Handoff.Verdict.UnverifiedAlreadyObserved) {
            // The symbolic verdict alone is NOT proof. Take a second real Android
            // sample with the same camera and owner before reporting observed state.
            if (preview.actualEnabled != requested) return null
            val readback = CognitiveAndroidTorchObservation.readback(context, preview)
                .getOrNull() ?: return null
            if (!live() || lock.isDeviceLocked || lock.isKeyguardLocked ||
                !readback.targetCurrentlyObserved || readback.actualEnabled != requested) return null
            return VoiceTorchReview.GoalAlreadyObserved(requested)
        }
        if (preview.handoff !is Handoff.Verdict.RequiresNativeGate) return null
        val world = Core.World(preview.captureId, listOf(Core.Observation(
            Core.Fact("device.flashlight.enabled", preview.actualEnabled.toString()),
            preview.capturedAtMs, Core.Source.DEVICE_ADAPTER
        )))
        val reviewed = LocalBrainGoalAdapter.inspectHandoffReadOnly(
            candidate, world, taskId, cancellationEpoch,
            AgentCommandCancellation.snapshot(), SystemClock.elapsedRealtime(),
            ownerReady = true, unlocked = true, isActive = ::live
        ).getOrNull() as? Handoff.Verdict.RequiresNativeGate ?: return null
        val typedAction = Action.SetFlashlight(requested)
        if (!live() || reviewed.taskId != taskId ||
            reviewed.cancellationEpoch != cancellationEpoch ||
            reviewed.action != typedAction || reviewed.authorityGranted ||
            reviewed.deviceEffectVerified || reviewed.nativeConfirmationSatisfied) return null
        // Voice must issue a new operation-bound confirmation ticket; the
        // existing ActionEngine repeats all security checks at actual dispatch.
        return VoiceTorchReview.RequiresConfirmation(typedAction)
    }

    /** Shared bounded integrity-checked weight load, with byte wiping on all paths. */
    private fun inferModel(context: Context, text: String): LocalBrainContract.Proposal {
        val bounded=ByteArray(LocalBrainModel.MAX_FILE_BYTES+1)
        try {
            val used=context.assets.open("local_brain/model-int8.bin").use { input ->
                var count=0
                while(count<bounded.size) {
                    val n=input.read(bounded,count,bounded.size-count)
                    if(n<0) break
                    check(n>0) { "MODEL_READ_STALLED" }
                    count+=n
                }
                require(count<=LocalBrainModel.MAX_FILE_BYTES)
                count
            }
            val bytes=bounded.copyOf(used)
            try {
                val hash=MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                check(hash==MODEL_SHA) { "MODEL_INTEGRITY" }
                return LocalBrainModel.load(bytes).use { it.infer(text) }
            } finally {
                bytes.fill(0)
            }
        } finally {
            bounded.fill(0)
        }
    }

}
