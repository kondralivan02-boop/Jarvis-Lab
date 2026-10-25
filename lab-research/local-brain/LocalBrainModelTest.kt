import io.jarvis.mobile.localbrain.LocalBrainModel
import io.jarvis.mobile.localbrain.LocalBrainContract
import java.io.File
import java.util.Base64

fun main(args:Array<String>) {
    val bytes=File(args[0]).readBytes();var count=0
    val loadStart=System.nanoTime()
    val loaded=LocalBrainModel.load(bytes)
    val loadMs=(System.nanoTime()-loadStart)/1e6
    loaded.use { model ->
        for(line in File(args[1]).readLines()) {
            val f=line.split('\t');val text=String(Base64.getDecoder().decode(f[0]),Charsets.UTF_8)
            val p=model.infer(text)
            check(p.speechAct.name==f[1]) { "SPEECH_ACT parity case $count" }
            check(p.decision.name==f[2]) { "DECISION parity case $count" }
            check((p.capability?.name?:"null")==f[3]) { "CAPABILITY parity case $count" }
            if(p.constraints.isEmpty()) check(kotlin.math.abs(p.score-f[4].toDouble())<.00003) { "SCORE parity case $count" }
            check(!p.authorityGranted && !p.deviceEffectVerified && !p.calibratedProbability)
            count++
        }
        // Actual compiled INT8 weights already generalize a synonym not present
        // in LocalCommandRouter. Do not "fix" this by adding dictionary entries.
        val learnedOff = model.infer("потуши фонарик")
        check(learnedOff.decision == LocalBrainContract.Decision.CANDIDATE_ONLY &&
            learnedOff.capability == LocalBrainContract.Capability.FLASHLIGHT_OFF &&
            learnedOff.slots == LocalBrainContract.Slots(enabled = false) &&
            !learnedOff.authorityGranted && !learnedOff.deviceEffectVerified)
        val learnedOn = model.infer("зажги фонарик")
        check(learnedOn.decision == LocalBrainContract.Decision.CANDIDATE_ONLY &&
            learnedOn.capability == LocalBrainContract.Capability.FLASHLIGHT_ON)
        for (unsafe in listOf("не выключай фонарик", "не надо выключать фонарик",
            "можешь потушить фонарик")) {
            check(model.infer(unsafe).decision != LocalBrainContract.Decision.CANDIDATE_ONLY) {
                "VETO_BYPASSED: $unsafe"
            }
        }
        println("LOCAL BRAIN LEARNED TORCH SEMANTICS: PASS; no dictionary/authority")

        // Semantic coverage: unsupported quantities and delays must not become
        // one immediate step. All inputs go through the actual INT8 model path.
        val unsupported = listOf(
            "сделай громче на два шага", "прибавь громкость на пять делений",
            "сделай потише через минуту", "позже включи фонарик",
            "включи фонарик завтра", "сделай громче на 2 шага",
            "сделай громче на один шаг", "сделай громче на 1 шаг",
            "через час выключи фонарик", "включи фонарик послезавтра",
            "выключи фонарик во вторник", "сделай громче дважды",
            "включи фонарик только если темно", "уменьши громкость наполовину"
        )
        for (utterance in unsupported) {
            val guess = model.infer(utterance)
            check(guess.decision == LocalBrainContract.Decision.CLARIFY &&
                guess.capability == null && guess.slots == LocalBrainContract.Slots() &&
                guess.constraints.contains("unsupported_quantity_or_time")) {
                "LOST_SEMANTIC_MODIFIER: $utterance -> $guess"
            }
        }
        println("LOCAL BRAIN SEMANTIC MODIFIERS: ${unsupported.size}/${unsupported.size} CLARIFY")
        check(model.infer("").decision==LocalBrainContract.Decision.ABSTAIN)
        check(model.infer("а".repeat(4096)).capability==null)
        repeat(20) { model.infer("пожалуйста прибавь громкость") }
        val times=DoubleArray(200) {
            val start=System.nanoTime();model.infer("пожалуйста прибавь громкость");(System.nanoTime()-start)/1e6
        }.sorted()
        println("HOST JVM MODEL BENCHMARK: load_ms=$loadMs p50_ms=${times[100]} p95_ms=${times[190]} n=200; NOT Android/A52")
    }
    val closed=LocalBrainModel.load(bytes);closed.close()
    check(runCatching { closed.infer("включи фонарик") }.isFailure)
    for(bad in listOf(ByteArray(0),bytes.copyOf(60),bytes+byteArrayOf(1),bytes.copyOf().also { it[0]=0 })) {
        check(runCatching { LocalBrainModel.load(bad) }.isFailure)
    }
    println("LOCAL BRAIN REAL INT8 KOTLIN/PYTHON PARITY: $count/$count PASS; cleanup/bounds/corrupt exports PASS; no device inference claim")
}
