package app.spillway.core.decision

import app.spillway.core.model.Category
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Urgency
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.exp
import kotlin.random.Random

data class LabelledExample(
    val input: DecisionInput,
    val category: Category,
    val urgency: Urgency,
    val recurrence: RecurrenceHint,
    val preset: ReminderPreset,
    val clarify: Boolean,
)

/**
 * Generates templated training examples. Labels follow the product rules in docs/REMINDERS.md
 * (e.g. small tasks due today → every 30 min) and per-category knowledge (e.g. watering plants often recurs).
 * This is synthetic data – reported as such in the UI and docs.
 */
object DecisionTrainingData {
    private class Act(val text: String, val cat: Category, val recurs: Boolean = false, val big: Boolean = false, val vague: Boolean = false, val purchase: Boolean = false, val people: Boolean = false)

    private val acts = listOf(
        // CALL
        Act("call Mum", Category.CALL, people = true), Act("call dad", Category.CALL, people = true), Act("ring the bank", Category.CALL),
        Act("phone the dentist", Category.CALL), Act("call grandma", Category.CALL, recurs = true, people = true), Act("call the plumber", Category.CALL),
        Act("call Peter back", Category.CALL, people = true), Act("phone the landlord", Category.CALL, people = true), Act("call the insurance company", Category.CALL),
        Act("ring my sister", Category.CALL, people = true), Act("call the vet", Category.CALL), Act("call the school", Category.CALL),
        // MESSAGE
        Act("text Anna", Category.MESSAGE, people = true), Act("email the landlord", Category.MESSAGE, people = true), Act("reply to Tom's email", Category.MESSAGE, people = true),
        Act("message the group chat", Category.MESSAGE), Act("send a thank you note to Eva", Category.MESSAGE, people = true), Act("whatsapp Mum the photos", Category.MESSAGE, people = true),
        Act("email my boss about Friday", Category.MESSAGE, people = true), Act("send the invoice email", Category.MESSAGE), Act("text him", Category.MESSAGE, vague = true),
        Act("wish Martin happy birthday", Category.MESSAGE, people = true), Act("answer the recruiter", Category.MESSAGE, people = true), Act("send a message", Category.MESSAGE, vague = true),
        // ERRAND
        Act("pick up the parcel", Category.ERRAND), Act("drop off the dry cleaning", Category.ERRAND), Act("return the library books", Category.ERRAND),
        Act("post the letter", Category.ERRAND), Act("collect the prescription", Category.ERRAND), Act("take the car to the garage", Category.ERRAND, big = true),
        Act("get the keys cut", Category.ERRAND), Act("return the jacket", Category.ERRAND), Act("pick up the kids", Category.ERRAND, recurs = true),
        Act("renew my passport", Category.ERRAND, big = true), Act("go to the post office", Category.ERRAND), Act("fill up the car", Category.ERRAND),
        // PURCHASE
        Act("order coffee", Category.PURCHASE, purchase = true, recurs = true), Act("buy milk", Category.PURCHASE, purchase = true), Act("buy a gift card", Category.PURCHASE, purchase = true, vague = true),
        Act("order printer ink", Category.PURCHASE, purchase = true), Act("buy a birthday present", Category.PURCHASE, purchase = true, vague = true), Act("buy concert tickets", Category.PURCHASE, purchase = true),
        Act("order new running shoes", Category.PURCHASE, purchase = true), Act("buy groceries", Category.PURCHASE, purchase = true, recurs = true), Act("buy two gift cards", Category.PURCHASE, purchase = true, vague = true),
        Act("get batteries", Category.PURCHASE, purchase = true), Act("buy flowers", Category.PURCHASE, purchase = true), Act("order a new phone case", Category.PURCHASE, purchase = true),
        Act("buy christmas presents", Category.PURCHASE, purchase = true, big = true, vague = true), Act("buy dog food", Category.PURCHASE, purchase = true, recurs = true),
        // HOME
        Act("lock the door", Category.HOME), Act("water the plants", Category.HOME, recurs = true), Act("take out the bins", Category.HOME, recurs = true),
        Act("do the laundry", Category.HOME, recurs = true), Act("clean the bathroom", Category.HOME, recurs = true), Act("hoover the living room", Category.HOME, recurs = true),
        Act("change the bed sheets", Category.HOME, recurs = true), Act("fix the leaking tap", Category.HOME, big = true), Act("empty the dishwasher", Category.HOME, recurs = true),
        Act("turn off the heating", Category.HOME), Act("feed the cat", Category.HOME, recurs = true), Act("tidy the desk", Category.HOME), Act("defrost the freezer", Category.HOME),
        // PLANNING
        Act("plan a date", Category.PLANNING, big = true), Act("plan the trip to Vienna", Category.PLANNING, big = true), Act("organise the birthday party", Category.PLANNING, big = true),
        Act("plan meals for the week", Category.PLANNING, recurs = true), Act("research summer holidays", Category.PLANNING, big = true), Act("plan the weekend", Category.PLANNING),
        Act("book a table for dinner", Category.PLANNING), Act("book flights to Madrid", Category.PLANNING, big = true, purchase = true), Act("figure out the christmas schedule", Category.PLANNING, big = true),
        Act("plan a date night", Category.PLANNING, recurs = true), Act("organise the move", Category.PLANNING, big = true), Act("sort out the thing", Category.OTHER, vague = true),
        // SOCIAL
        Act("meet Jana for coffee", Category.SOCIAL, people = true), Act("visit grandma", Category.SOCIAL, people = true, recurs = true), Act("go to Tom's party", Category.SOCIAL, people = true),
        Act("have dinner with friends", Category.SOCIAL), Act("see the neighbours", Category.SOCIAL, people = true), Act("catch up with Lucia", Category.SOCIAL, people = true),
        // WORK
        Act("send the quarterly report", Category.WORK, big = true), Act("prepare the presentation", Category.WORK, big = true), Act("review the pull request", Category.WORK),
        Act("update the project plan", Category.WORK, big = true), Act("submit my timesheet", Category.WORK, recurs = true), Act("finish the proposal", Category.WORK, big = true),
        Act("schedule the team meeting", Category.WORK), Act("write the meeting notes", Category.WORK), Act("fix the bug in the app", Category.WORK, big = true),
        // HEALTH
        Act("take my vitamins", Category.HEALTH, recurs = true), Act("book a doctor's appointment", Category.HEALTH), Act("go to the gym", Category.HEALTH, recurs = true),
        Act("go for a run", Category.HEALTH, recurs = true), Act("take the medicine", Category.HEALTH, recurs = true), Act("book the dentist", Category.HEALTH),
        Act("stretch", Category.HEALTH, recurs = true), Act("drink more water", Category.HEALTH, recurs = true), Act("refill the prescription", Category.HEALTH),
        // FINANCE
        Act("pay rent", Category.FINANCE, recurs = true), Act("pay the electricity bill", Category.FINANCE, recurs = true), Act("transfer money to savings", Category.FINANCE, recurs = true),
        Act("do my taxes", Category.FINANCE, big = true), Act("send the invoice", Category.FINANCE), Act("cancel the gym membership", Category.FINANCE),
        Act("check the bank statement", Category.FINANCE, recurs = true), Act("pay back Marek", Category.FINANCE, people = true), Act("top up the phone credit", Category.FINANCE),
        // OTHER / vague
        Act("deal with that", Category.OTHER, vague = true), Act("look into it", Category.OTHER, vague = true), Act("remember the thing for tomorrow", Category.OTHER, vague = true),
        Act("learn Spanish words", Category.OTHER, recurs = true), Act("read a chapter", Category.OTHER, recurs = true), Act("practise guitar", Category.OTHER, recurs = true),
    )

    private data class When(val phrase: String, val days: Int?, val time: Boolean = false, val pod: Boolean = false, val urgentWord: Boolean = false)
    private val whens = listOf(
        When("", null), When("", null), When("", null), When("today", 0), When("tonight", 0, pod = true), When("this morning", 0, pod = true),
        When("today at 5pm", 0, time = true), When("at 3pm", 0, time = true), When("right now", 0, urgentWord = true), When("asap", 0, urgentWord = true),
        When("tomorrow", 1), When("tomorrow morning", 1, pod = true), When("tomorrow at 9", 1, time = true), When("by friday", 3), When("this weekend", 3),
        When("on monday", 5), When("next week", 7), When("by the end of the month", 20), When("in two weeks", 14), When("before christmas", 15),
    )

    private fun presetFor(a: Act, w: When, recurring: Boolean): ReminderPreset = when {
        recurring -> if (w.days == 0 || w.time) ReminderPreset.HOURLY else ReminderPreset.DAILY
        w.days == null -> if (a.big) ReminderPreset.EVERY_3_DAYS else ReminderPreset.DAILY
        w.days == 0 -> if (a.big) ReminderPreset.HOURLY else ReminderPreset.EVERY_30_MIN
        w.days == 1 -> ReminderPreset.EVERY_3_HOURS
        w.days <= 3 -> if (a.big) ReminderPreset.EVERY_3_HOURS else ReminderPreset.DAILY
        else -> if (a.big) ReminderPreset.DAILY else ReminderPreset.EVERY_3_DAYS
    }

    private fun urgencyFor(w: When): Urgency = when {
        w.urgentWord || (w.days == 0 && (w.time || w.pod)) -> Urgency.HIGH
        w.days != null && w.days <= 1 -> Urgency.NORMAL
        w.days != null && w.days <= 3 -> Urgency.NORMAL
        else -> Urgency.LOW
    }

    fun generate(seed: Int = 7): List<LabelledExample> {
        val rnd = Random(seed)
        val out = mutableListOf<LabelledExample>()
        val prefixes = listOf("", "", "I need to ", "remember to ", "don't forget to ", "also ")
        for (a in acts) for (w in whens) {
            for (recurring in listOf(false, a.recurs && rnd.nextInt(3) == 0)) {
                if (recurring && w.days != null && w.days > 3) continue
                val recurPhrase = if (recurring) listOf("every day", "every week", "every friday", "daily", "weekly").random(rnd) else ""
                val src = (prefixes.random(rnd) + a.text + " " + w.phrase + " " + recurPhrase).trim().replace(Regex("\\s+"), " ")
                val questions = if (a.vague) 1 else 0
                val input = DecisionInput(
                    title = a.text.replaceFirstChar { it.uppercase() }, sourceText = src,
                    deadlineDaysAway = if (recurring) null else w.days, hasTime = w.time, partOfDay = w.pod,
                    isRecurring = recurring, hasAmount = a.purchase && rnd.nextInt(3) == 0,
                    hasNamedMerchant = a.purchase && rnd.nextInt(4) == 0, hasPeople = a.people,
                    openQuestions = if (rnd.nextInt(4) == 0) questions else 0,
                )
                out += LabelledExample(
                    input, a.cat, urgencyFor(w),
                    if (a.recurs) RecurrenceHint.OFTEN_RECURRING else RecurrenceHint.ONE_OFF,
                    presetFor(a, w, recurring), a.vague || (a.purchase && !input.hasNamedMerchant && a.text.contains("gift")),
                )
            }
        }
        return out.shuffled(rnd)
    }
}

/** Plain SGD softmax regression with L2, one head per output. Deterministic for a given seed. */
object DecisionTrainer {
    fun trainHead(xs: List<IntArray>, ys: List<Int>, classes: Int, epochs: Int = 25, lr: Float = 0.25f, l2: Float = 1e-5f, seed: Int = 1): Array<FloatArray> {
        val w = Array(classes) { FloatArray(DecisionFeatures.DIM) }
        val rnd = Random(seed)
        val order = xs.indices.toMutableList()
        repeat(epochs) { epoch ->
            order.shuffle(rnd)
            val rate = lr / (1 + epoch * 0.1f)
            for (i in order) {
                val x = xs[i]
                val logits = DoubleArray(classes) { c -> x.sumOf { w[c][it].toDouble() } }
                val max = logits.max()
                val e = logits.map { exp(it - max) }
                val s = e.sum()
                for (c in 0 until classes) {
                    val grad = (e[c] / s - if (c == ys[i]) 1.0 else 0.0).toFloat()
                    val row = w[c]
                    for (f in x) row[f] -= rate * (grad + l2 * row[f])
                }
            }
        }
        return w
    }

    fun train(examples: List<LabelledExample>, version: String = "v1"): DecisionWeights {
        val xs = examples.map { DecisionFeatures.vector(it.input) }
        fun <T> head(labels: List<T>, y: (LabelledExample) -> T): Head {
            val names = labels.map { it.toString() }
            val w = trainHead(xs, examples.map { labels.indexOf(y(it)) }, labels.size)
            return Head.encode(names, w)
        }
        return DecisionWeights(
            version = version,
            trainedOn = "${examples.size} templated synthetic examples",
            heads = mapOf(
                LinearDecisionClassifier.HEAD_CATEGORY to head(Category.entries.toList()) { it.category },
                LinearDecisionClassifier.HEAD_URGENCY to head(Urgency.entries.toList()) { it.urgency },
                LinearDecisionClassifier.HEAD_RECURRENCE to head(RecurrenceHint.entries.toList()) { it.recurrence },
                LinearDecisionClassifier.HEAD_PRESET to head(ReminderPreset.entries.filter { it != ReminderPreset.CUSTOM }) { it.preset },
                LinearDecisionClassifier.HEAD_CLARIFY to head(listOf(false, true)) { it.clarify },
            ),
        )
    }

    /** `./gradlew -PcoreOnly=true :core:trainDecisionModel` regenerates the bundled weights. */
    @JvmStatic
    fun main(args: Array<String>) {
        val out = File(args.getOrElse(0) { "core/src/main/resources/decision/decision-model-v1.json" })
        val weights = train(DecisionTrainingData.generate())
        out.parentFile.mkdirs()
        out.writeText(Json.encodeToString(DecisionWeights.serializer(), weights))
        println("Wrote ${out.path} (${out.length() / 1024} KB) trained on ${weights.trainedOn}")
    }
}
