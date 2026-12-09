package app.spillway.core.decision

import app.spillway.core.inference.EngineInfo
import app.spillway.core.inference.EngineKind
import app.spillway.core.model.Category
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Urgency
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.exp

/** Hashed bag-of-n-grams + structural features. Shared by training and inference. */
object DecisionFeatures {
    const val DIM = 4096

    fun tokens(input: DecisionInput): List<String> {
        val words = (input.title + " " + input.sourceText).lowercase()
            .replace(Regex("[^\\p{L}\\p{N}€$£ ]"), " ").split(' ').filter { it.isNotBlank() }
        val out = ArrayList<String>(words.size * 2 + 12)
        words.forEach { out += "w:$it" }
        words.zipWithNext().forEach { (a, b) -> out += "b:$a $b" }
        val first = TitleWords.firstVerb(input.title)
        if (first != null) out += "v:$first"
        out += when (val d = input.deadlineDaysAway) {
            null -> "s:no_deadline"
            0 -> "s:dl_today"
            1 -> "s:dl_tomorrow"
            in 2..3 -> "s:dl_2_3"
            in 4..7 -> "s:dl_week"
            else -> "s:dl_far"
        }
        if (input.hasTime) out += "s:has_time"
        if (input.partOfDay) out += "s:part_of_day"
        if (input.isRecurring) out += "s:recurring"
        if (input.hasAmount) out += "s:amount"
        if (input.hasNamedMerchant) out += "s:merchant"
        if (input.hasPeople) out += "s:people"
        out += "s:q_${input.openQuestions.coerceAtMost(3)}"
        out += "bias"
        return out
    }

    fun hash(token: String): Int = (fnv1a(token) and 0x7fffffff) % DIM

    fun vector(input: DecisionInput): IntArray = tokens(input).map(::hash).distinct().toIntArray()

    private fun fnv1a(s: String): Int {
        var h = 0x811c9dc5.toInt()
        for (b in s.toByteArray()) { h = h xor (b.toInt() and 0xff); h *= 0x01000193 }
        return h
    }
}

object TitleWords {
    fun firstVerb(title: String) = title.lowercase().split(Regex("[^a-z']+")).firstOrNull { it.isNotEmpty() }
}

/** One softmax head: weights[class][feature]. */
@Serializable
data class Head(val labels: List<String>, val weightsB64: String) {
    @kotlinx.serialization.Transient
    private var cache: Array<FloatArray>? = null

    fun weights(): Array<FloatArray> = cache ?: decode().also { cache = it }

    private fun decode(): Array<FloatArray> {
        val buf = ByteBuffer.wrap(Base64.getDecoder().decode(weightsB64)).order(ByteOrder.LITTLE_ENDIAN)
        return Array(labels.size) { FloatArray(DecisionFeatures.DIM) { buf.float } }
    }

    fun predict(features: IntArray): Pair<Int, Float> {
        val w = weights()
        val logits = DoubleArray(labels.size) { c -> features.sumOf { w[c][it].toDouble() } }
        val max = logits.max()
        val exps = logits.map { exp(it - max) }
        val sum = exps.sum()
        val best = logits.indices.maxBy { logits[it] }
        return best to (exps[best] / sum).toFloat()
    }

    companion object {
        fun encode(labels: List<String>, w: Array<FloatArray>): Head {
            val buf = ByteBuffer.allocate(labels.size * DecisionFeatures.DIM * 4).order(ByteOrder.LITTLE_ENDIAN)
            w.forEach { row -> row.forEach { buf.putFloat(it) } }
            return Head(labels, Base64.getEncoder().encodeToString(buf.array()))
        }
    }
}

@Serializable
data class DecisionWeights(
    val version: String,
    val trainedOn: String,
    val heads: Map<String, Head>,
    val metrics: Map<String, Double> = emptyMap(),
)

/**
 * The shipped decision model: a multinomial logistic-regression classifier over hashed n-grams (~300 KB),
 * trained by [DecisionTrainer] on templated examples. Runs in microseconds on any device.
 *
 * It is the explicitly-labelled fallback for the Laya decision model (see docs/MODELS.md for the blocker).
 */
class LinearDecisionClassifier(private val weights: DecisionWeights) : DecisionModel {
    override val info = EngineInfo("decision-linear-${weights.version}", "Built-in task classifier ${weights.version}", EngineKind.DECISION_CLASSIFIER, "builtin")
    override val disclosure =
        "Built-in lightweight classifier (logistic regression on word features, trained on ${weights.trainedOn}). " +
            "Fallback for the Laya decision model, which could not be verified to run on Android in this build."

    private fun <E : Enum<E>> head(name: String, f: IntArray, parse: (String) -> E): Scored<E> {
        val h = weights.heads.getValue(name)
        val (i, p) = h.predict(f)
        return Scored(parse(h.labels[i]), p)
    }

    override fun decide(input: DecisionInput): Decision {
        val f = DecisionFeatures.vector(input)
        val clar = weights.heads.getValue(HEAD_CLARIFY).predict(f)
        val needs = weights.heads.getValue(HEAD_CLARIFY).labels[clar.first] == "true"
        return Decision(
            category = head(HEAD_CATEGORY, f, Category::valueOf),
            urgency = head(HEAD_URGENCY, f, Urgency::valueOf),
            recurrenceHint = head(HEAD_RECURRENCE, f, RecurrenceHint::valueOf),
            reminderPreset = head(HEAD_PRESET, f, ReminderPreset::valueOf),
            // Deterministic open questions always win over the model.
            needsClarification = if (input.openQuestions > 0) Scored(true, 1f) else Scored(needs, clar.second),
        )
    }

    companion object {
        const val HEAD_CATEGORY = "category"
        const val HEAD_URGENCY = "urgency"
        const val HEAD_RECURRENCE = "recurrence"
        const val HEAD_PRESET = "preset"
        const val HEAD_CLARIFY = "clarify"
        const val RESOURCE = "/decision/decision-model-v1.json"

        private val json = Json { ignoreUnknownKeys = true }

        fun fromJson(text: String) = LinearDecisionClassifier(json.decodeFromString(DecisionWeights.serializer(), text))

        /** Loads the weights bundled in the core jar (works on Android: Java resources are packaged in the APK). */
        fun bundled(): LinearDecisionClassifier {
            val stream = LinearDecisionClassifier::class.java.getResourceAsStream(RESOURCE)
                ?: error("Decision model weights missing from resources ($RESOURCE)")
            return fromJson(stream.bufferedReader().use { it.readText() })
        }
    }
}
