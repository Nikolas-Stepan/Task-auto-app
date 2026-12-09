package app.spillway.core.agent.tools

import app.spillway.core.agent.ActionStatus
import app.spillway.core.agent.AgentTool
import app.spillway.core.agent.EvidenceKind
import app.spillway.core.agent.ProposedAction
import app.spillway.core.agent.ToolArgumentException
import app.spillway.core.agent.ToolContext
import app.spillway.core.agent.ToolOutcome
import app.spillway.core.agent.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Fetches a public web page as plain text (for opening hours, prices, terms). */
class FetchUrlTool(private val http: OkHttpClient, private val maxChars: Int = 12_000) : AgentTool {
    override val spec = ToolSpec(
        "fetch_url", "Fetch a public https web page and return its text (truncated). Use to verify opening hours, dates, prices and terms.",
        schema(listOf("url")) { prop("url", "string", "https URL") },
    )
    override val sideEffect = false
    override suspend fun propose(args: JsonObject) = ProposedAction.Research(args.str("url"))

    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome = withContext(Dispatchers.IO) {
        val url = args.str("url").toHttpUrlOrNull() ?: throw ToolArgumentException("Invalid URL")
        if (!url.isHttps) throw ToolArgumentException("Only https URLs are fetched")
        if (url.host == "localhost" || url.host.matches(Regex("^(10|127|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\..*"))) throw ToolArgumentException("Private addresses are not fetched")
        http.newCall(Request.Builder().url(url).header("User-Agent", "Spillway/1.0 (task assistant)").build()).execute().use { r ->
            if (!r.isSuccessful) return@withContext ToolOutcome(ActionStatus.FAILED, "HTTP ${r.code} for $url")
            val body = r.body?.string().orEmpty()
            val text = htmlToText(body).take(maxChars)
            ToolOutcome(ActionStatus.SUCCEEDED, "URL: $url\n$text", externalRef = url.toString(), evidence = EvidenceKind.RESEARCH, userNote = "Read ${url.host}")
        }
    }

    companion object {
        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</li>|</h\\d>|</tr>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()
    }
}

/**
 * Web search through the Brave Search API (needs the user's own key). Used for providers without
 * provider-native web search (xAI chat completions, custom endpoints).
 */
class BraveSearchTool(private val http: OkHttpClient, private val apiKey: () -> String?, private val baseUrl: String = "https://api.search.brave.com") : AgentTool {
    override val spec = ToolSpec(
        "web_search", "Search the web. Returns titles, URLs and snippets.",
        schema(listOf("query")) { prop("query", "string", "Search query") },
    )
    override val sideEffect = false
    override suspend fun propose(args: JsonObject) = ProposedAction.Research(args.str("query"))

    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome = withContext(Dispatchers.IO) {
        val key = apiKey() ?: return@withContext ToolOutcome(ActionStatus.FAILED, "Web search is not set up (no search API key).")
        val url = "$baseUrl/res/v1/web/search".toHttpUrlOrNull()!!.newBuilder().addQueryParameter("q", args.str("query")).addQueryParameter("count", "8").build()
        http.newCall(Request.Builder().url(url).header("X-Subscription-Token", key).header("Accept", "application/json").build()).execute().use { r ->
            if (!r.isSuccessful) return@withContext ToolOutcome(ActionStatus.FAILED, "Search failed: HTTP ${r.code}")
            val root = Json.parseToJsonElement(r.body!!.string()).jsonObject
            val results = root["web"]?.jsonObject?.get("results")?.jsonArray.orEmpty().joinToString("\n\n") {
                val o = it.jsonObject
                "${o["title"]?.jsonPrimitive?.contentOrNull}\n${o["url"]?.jsonPrimitive?.contentOrNull}\n${o["description"]?.jsonPrimitive?.contentOrNull}"
            }
            ToolOutcome(ActionStatus.SUCCEEDED, results.ifBlank { "No results." }, evidence = EvidenceKind.RESEARCH, userNote = "Searched: ${args.str("query")}")
        }
    }
}
