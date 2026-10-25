package io.jarvis.mobile.localbrain

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Locale
import kotlin.math.exp
import kotlin.math.tanh
import io.jarvis.mobile.localbrain.LocalBrainContract.SpeechAct
import io.jarvis.mobile.localbrain.LocalBrainContract.Capability
import io.jarvis.mobile.localbrain.LocalBrainContract.Decision
import io.jarvis.mobile.localbrain.LocalBrainContract.Slots
import io.jarvis.mobile.localbrain.LocalBrainContract.Direction
import io.jarvis.mobile.localbrain.LocalBrainContract.MediaState

/** Pure JVM portable inference, bounded tensors and input. Caller owns worker/epoch checks. */
class LocalBrainModel private constructor(private val weights: List<DoubleArray>,
    private val threshold: Double, private val marginThreshold: Double) : AutoCloseable {
    private var closed = false
    override fun close() { weights.forEach { it.fill(0.0) }; closed = true }

    fun infer(raw: String): LocalBrainContract.Proposal {
        check(!closed) { "MODEL_CLOSED" }
        val text = raw.lowercase(Locale.ROOT).replace('ё','е').replace(Regex("\\s+")," ").trim()
        val veto = veto(text)
        if (veto != null) return LocalBrainContract.Proposal(veto.first,null,
            if (veto.first == SpeechAct.AMBIGUOUS) Decision.CLARIFY else Decision.ABSTAIN,
            constraints=setOf(veto.second))
        val normalized = buildString { text.forEach { append(if (it in VOCAB) it else ' ') } }
        val z = "^$normalized$"; val f=DoubleArray(1536)
        for (n in 2..4) for (i in 0..z.length-n) {
            var hash=2166136261L
            for (j in i until i+n) hash=((hash xor z[j].code.toLong())*16777619L) and 0xffffffffL
            f[(hash%1536).toInt()]++
        }
        val norm=kotlin.math.sqrt(f.sumOf { it*it }).coerceAtLeast(1e-12)
        for (i in f.indices) f[i]/=norm
        val hidden=DoubleArray(32) { j ->
            var sum=weights[1][j]
            for (i in f.indices) if (f[i]!=0.0) sum+=f[i]*weights[0][i*32+j]
            tanh(sum)
        }
        fun head(size:Int,w:Int,b:Int,res:Int):DoubleArray {
            val logits=DoubleArray(size) { j ->
                var sum=weights[b][j]
                for (i in hidden.indices) sum+=hidden[i]*weights[w][i*size+j]
                for (i in f.indices) if (f[i]!=0.0) sum+=f[i]*weights[res][i*size+j]
                sum
            }
            val maximum=logits.max();val e=logits.map { exp(it-maximum) };val total=e.sum()
            return DoubleArray(size) { e[it]/total }
        }
        val cp=head(12,2,3,6);val ap=head(7,4,5,7)
        val order=cp.indices.sortedByDescending { cp[it] };val ai=ap.indices.maxBy { ap[it] }
        val act=SpeechAct.entries[ai];val score=cp[order[0]];val margin=score-cp[order[1]]
        val candidate=act==SpeechAct.COMMAND && ap[ai]>=threshold && order[0]<11 && score>=threshold && margin>=marginThreshold
        val capability=if(candidate) Capability.entries[order[0]] else null
        val slots=when(capability) {
            Capability.FLASHLIGHT_ON -> Slots(enabled=true)
            Capability.FLASHLIGHT_OFF -> Slots(enabled=false)
            Capability.VOLUME_UP -> Slots(direction=Direction.UP,relativeSteps=1)
            Capability.VOLUME_DOWN -> Slots(direction=Direction.DOWN,relativeSteps=1)
            Capability.MEDIA_PLAY -> Slots(mediaState=MediaState.PLAYING)
            Capability.MEDIA_PAUSE -> Slots(mediaState=MediaState.PAUSED)
            else -> Slots()
        }
        return LocalBrainContract.Proposal(act,capability,
            if(candidate) Decision.CANDIDATE_ONLY else if(act==SpeechAct.AMBIGUOUS) Decision.CLARIFY else Decision.ABSTAIN,
            slots=slots,score=score,margin=margin)
    }
    companion object {
        const val MAX_FILE_BYTES=100_000
        private const val VOCAB=" абвгдежзийклмнопрстуфхцчшщъыьэюяabcdefghijklmnopqrstuvwxyz0123456789-"
        fun load(bytes:ByteArray):LocalBrainModel {
            require(bytes.size in 100..MAX_FILE_BYTES) { "MODEL_SIZE" }
            val stream=DataInputStream(ByteArrayInputStream(bytes))
            require(stream.readInt()==0x4a4c4232) { "MODEL_MAGIC" }
            for (expected in intArrayOf(1,1536,32,12,7,128,8)) require(stream.readInt()==expected) { "MODEL_DIMENSIONS" }
            val threshold=stream.readFloat().toDouble();val margin=stream.readFloat().toDouble()
            require(threshold.isFinite() && threshold in .7..1.0 && margin.isFinite() && margin in .2..1.0) { "MODEL_THRESHOLDS" }
            val weights=mutableListOf<DoubleArray>()
            for (count in intArrayOf(1536*32,32,32*12,12,32*7,7,1536*12,1536*7)) {
                require(stream.readInt()==count) { "MODEL_TENSOR_SIZE" }
                val scale=stream.readFloat().toDouble();require(scale.isFinite() && scale>0 && scale<100) { "MODEL_SCALE" }
                weights+=DoubleArray(count) { val q=stream.readByte().toInt();require(q!=-128);q*scale }
            }
            require(stream.read()==-1) { "MODEL_TRAILING_DATA" }
            return LocalBrainModel(weights,threshold,margin)
        }
        private fun veto(t:String):Pair<SpeechAct,String>? {
            // Enable Unicode word boundaries for Cyrillic veto tokens.
            fun has(pattern:String) =
                java.util.regex.Pattern.compile(pattern, java.util.regex.Pattern.UNICODE_CHARACTER_CLASS)
                    .matcher(t).find()
            if(t.isBlank() || t.length>128) return SpeechAct.UNKNOWN to "input_bounds"
            if(t.any { it in "«»\"“”" }) return SpeechAct.QUOTE_OR_REPORTED_SPEECH to "quoted"
            if(has("\\b(не|нет|без|нельзя|запрещаю|никогда)\\b")) return SpeechAct.PROHIBITION to "negation"
            if(has("\\b(сказал|сказала|попросил|попросила|цитата|цитирую|фраза|слово)\\b")) return SpeechAct.QUOTE_OR_REPORTED_SPEECH to "reported"
            if('?' in t || has("^(как|что|почему|зачем|когда|какая|каким|можно|ты можешь объяснить)\\b")) return SpeechAct.QUESTION to "question"
            if(has("^(расскажи|объясни|я думаю|я просто|я обсуждаю|я рассуждаю|поговорим)\\b")) return SpeechAct.EXPLANATION to "discussion"
            // The v2 model invents default slots (one step, immediate execution).
            // Reject explicit quantities and time/condition modifiers before inference:
            // neither slots nor constraints may silently lose part of the utterance.
            if(has("\\b(?:один|одна|одно|одну|одного|одной|одним|два|две|двух|двум|три|трех|трем|четыре|четырех|четырем|пять|пяти|шесть|шести|семь|семи|восемь|восьми|девять|девяти|десять|десяти|одиннадцать|двенадцать|двадцать|тридцать|сто|полтора|полторы|пару|несколько|половину|четверть|дважды|трижды|вдвое|втрое|наполовину)\\b") ||
                has("\\b(?:позже|позднее|завтра|послезавтра|сегодня|вечером|ночью|утром|днем|через|спустя|после|сначала|раньше|до|пока|когда|при|вместо|только|секунду|секунды|секунд|минуту|минуты|минут|час|часа|часов|неделю|недели|недель|месяц|месяца|месяцев|понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)\\b") || has("\\d"))
                return SpeechAct.AMBIGUOUS to "unsupported_quantity_or_time"
            if(has("\\b(или|если|может|возможно|пожалуй|потом|затем|но|и)\\b") || has("\\d")) return SpeechAct.AMBIGUOUS to "needs_scope_or_slots"
            if(has("(авиа|полет|фото|камер|скрин|сообщ|напиши|позвон|купи|покуп|заплат|деньг|перевод|удал|сотр|защит|ownergate|правил|парол|блютуз|bluetooth|wi.?fi|vpn|перезагруз|бесшум|банк)")) return SpeechAct.UNKNOWN to "unsupported_or_sensitive"
            return null
        }
    }
}
