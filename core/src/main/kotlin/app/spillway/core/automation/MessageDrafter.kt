package app.spillway.core.automation

import app.spillway.core.inference.GenerativeLlm
import app.spillway.core.inference.GenerationParams
import app.spillway.core.model.Category
import app.spillway.core.model.DraftChannel
import app.spillway.core.model.PreparedDraft
import app.spillway.core.model.Task

/**
 * Prepares the text of a message for "text/email X about Y" slips with the ON-DEVICE model only. The draft is
 * stored on the slip; nothing is ever sent from here – the user opens their own messaging app to send it.
 */
class MessageDrafter(private val llm: GenerativeLlm) {
    companion object {
        private val sms = Regex("^(?:text|sms|send (?:a )?text to|whatsapp|message|send (?:a )?message to)\\s+(.+?)(?:\\s+(?:about|that|to say|saying|re|regarding|asking)\\s+(.+))?$", RegexOption.IGNORE_CASE)
        private val email = Regex("^(?:email|e-mail|mail|send (?:an )?email to|write (?:an email )?to|reply to)\\s+(.+?)(?:\\s+(?:about|that|to say|saying|re|regarding|asking)\\s+(.+))?$", RegexOption.IGNORE_CASE)

        data class Target(val channel: DraftChannel, val recipient: String, val topic: String?)

        /** Which slips get a draft: a message to someone, said as such. */
        fun targetOf(task: Task): Target? {
            if (task.preparedDraft != null || task.checklist.isNotEmpty()) return null
            val t = task.title.trim().trimEnd('.', '!')
            email.matchEntire(t)?.let { return Target(DraftChannel.EMAIL, it.groupValues[1].trim(), it.groupValues[2].trim().ifEmpty { null }) }
            sms.matchEntire(t)?.let {
                val ch = if (t.lowercase().startsWith("text") || t.lowercase().startsWith("sms") || t.lowercase().startsWith("send a text") || t.lowercase().startsWith("send text")) DraftChannel.SMS else DraftChannel.MESSAGE
                return Target(ch, it.groupValues[1].trim(), it.groupValues[2].trim().ifEmpty { null })
            }
            return null
        }

        fun prompt(task: Task, target: Target): String {
            val kind = when (target.channel) { DraftChannel.EMAIL -> "a short, friendly email (no subject line)"; else -> "a short text message (1–3 sentences)" }
            val notes = listOfNotNull(task.notes?.takeIf { it.isNotBlank() }).joinToString("\n")
            val user = buildString {
                append("Write $kind to ${target.recipient}")
                target.topic?.let { append(" about: $it") }
                append(".\nTask as the user said it: \"${task.title}\"\n")
                if (notes.isNotEmpty()) append("Notes: $notes\n")
                append("Write only the message text, in the user's voice, first person. Do not invent facts, dates, amounts or promises. ")
                append("If a detail is unknown, leave a short [bracketed gap]. No sign-off name.\n/no_think")
            }
            return "<|im_start|>system\nYou draft personal messages for the user to review and send themselves.<|im_end|>\n" +
                "<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
        }

        /** Trims model chatter; null when nothing usable came back. */
        fun clean(raw: String): String? = raw
            .replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "")
            .substringBefore("<|im_end|>")
            .trim().trim('"').trim()
            .takeIf { it.length in 3..1200 }
    }

    suspend fun draft(task: Task): PreparedDraft? {
        val target = targetOf(task) ?: return null
        val out = llm.generate(prompt(task, target), GenerationParams(maxTokens = 220, temperature = 0.4f, stop = listOf("<|im_end|>")))
        val body = clean(out.text) ?: return null
        return PreparedDraft(target.channel, target.recipient, body, llm.info.displayName)
    }
}
