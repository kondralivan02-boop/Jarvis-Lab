"""Supplemental source contracts; NOT Android runtime evidence."""
from pathlib import Path
import hashlib,json
r=Path(__file__).resolve().parents[2]
src=r/'app/src/lab/java/io/jarvis/mobile/localbrain'
feature=(src/'LocalBrainFeature.kt').read_text();model=(src/'LocalBrainModel.kt').read_text()
runtime=(r/'app/src/main/java/io/jarvis/mobile/agent/runtime/AgentRuntime.kt').read_text()
gradle=(r/'app/build.gradle.kts').read_text()
checks={
 'process-default OFF':'private var enabled=false' in feature and 'putBoolean' not in feature,
 'Lab-only flag guard':'BuildConfig.LOCAL_BRAIN_SHADOW_ENABLED' in feature and '.endsWith(".lab")' in feature,
 'production flag false':'buildConfigField("boolean", "LOCAL_BRAIN_SHADOW_ENABLED", "false")' in gradle,
 'shared real text/voice observation before routing':runtime.count('LocalBrainShadowObserver.observe(')==1 and runtime.index('LocalBrainShadowObserver.observe(')<runtime.index('return LocalCommandRouter.match(command)'),
 'bounded worker queue':'ArrayBlockingQueue(1)' in feature and 'ThreadPoolExecutor(0,1' in feature,
 'generation and STOP':'ownGeneration==generation.get()' in feature and 'AgentCommandCancellation.isActive(epoch)' in feature,
 'OFF clears pending':'pool.queue.clear()' in feature and 'LocalBrainShadowObserver.install(null)' in feature,
 'no main-thread load':'Looper.myLooper()!=Looper.getMainLooper()' in feature,
 'bounded model file':'MAX_FILE_BYTES+1' in feature and 'MODEL_INTEGRITY' in feature,
 'release/wipe':'.use { it.infer(text) }' in feature and 'bytes?.fill(0)' in feature and 'weights.forEach { it.fill(0.0) }' in model,
 'native owner gate':feature.count('AndroidOperationAuthority.requireOwner(context)')==1,
 'native readonly reuse':'CognitiveAndroidVolumeObservation.inspectReadOnly' in feature,
 'no model dispatch':all(x not in feature for x in ['ActionEngine.', 'executeConfirmed(', 'startActivity(', 'setStreamVolume(', 'sendBroadcast(', 'OpenAiClient']),
 'no persistence':all(x not in feature for x in ['FileOutputStream','getSharedPreferences','Log.','writeText(','writeBytes(']),
 'unlocked only':'isDeviceLocked' in feature,
 'task id separate from epoch and capture id':'inspecting.taskId' in feature and 'captureSequence.incrementAndGet()' in feature and 'epoch+1' not in feature and 'epoch + 1' not in feature,
}
asset=r/'app/src/lab/assets/local_brain/model-int8.bin';manifest=json.loads((r/'lab-research/local-brain/v2/binary_manifest.json').read_text())
checks['actual model hash']=hashlib.sha256(asset.read_bytes()).hexdigest()==manifest['sha256']
for name,ok in checks.items():assert ok,name
print(f'LOCAL BRAIN INTEGRATION SOURCE CONTRACTS: {len(checks)}/{len(checks)} PASS (not device runtime)')
