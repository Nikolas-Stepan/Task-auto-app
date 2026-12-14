package app.spillway.core.agent

/**
 * Shown before the FIRST delegation to each provider, and available any time from the job screen.
 * Built from the actual provider config and policy so it can't drift from what the code does.
 */
object PrivacyDisclosure {
    data class Section(val heading: String, val lines: List<String>)

    fun build(provider: ProviderConfig, policy: AgentPolicy, searchProvider: String?): List<Section> {
        val vendor = provider.vendor()
        val leaves = mutableListOf(
            "The selected task details shown before forwarding, including any notes, open checklist items and extra instructions.",
            "Your answers to the AI's questions while the job runs.",
            "Results of tools the AI uses (web pages it reads, calendar free/busy you allow, drafts it writes).",
        )
        if (policy.calendar != CalendarMode.OFF) leaves += "Calendar events in the date range the AI asks for (titles and times), only for jobs that need them."
        leaves += "Names and addresses you include in task details or replies. Spillway does not read your contacts."
        val never = listOf(
            "Your API keys (they are sent only as an authentication header to $vendor, never inside a prompt).",
            "Your recovery code and saved provider keys are kept out of the brief. Never type passwords, card numbers or codes in a task or reply.",
            "Your microphone recordings and unrelated captures.",
        )
        val where = buildList {
            add("${provider.displayName} – $vendor, model ${provider.model}. Billing: ${provider.billingLabel}.")
            if (provider.supportsNativeWebSearch && policy.research == ResearchMode.AUTOMATIC) add("Web searches run inside $vendor's own search tool.")
            searchProvider?.let { add("Web searches the app runs itself go to $it with your key.") }
            add("Web pages the AI opens are fetched directly from this phone.")
            if (provider.kind == ProviderKind.ANTHROPIC) add("If Claude declines a request, Anthropic may answer it with another of its own models under the same key and billing (server-side fallback). You can turn this off in the provider settings.")
        }
        return listOf(
            Section("What leaves this phone", leaves),
            Section("Where it goes", where),
            Section("What never leaves", never),
            Section("What stays in your control", listOf(
                "You review messages in your messaging app and finish purchases with the seller. Calendar actions follow your permissions.",
                "Nothing switches to a different paid provider without you choosing it.",
                "Spillway has no server of its own: jobs run on this phone and talk to the provider directly.",
            )),
        )
    }
}
