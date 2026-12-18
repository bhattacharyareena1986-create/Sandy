package com.example.research

import com.example.data.models.ResearchCitation
import com.example.data.models.ResearchSummary
import com.example.orchestration.FreeTierGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * $0.00 real-time web research retriever using zero-cost public knowledge endpoints
 * (Wikipedia REST API + DuckDuckGo Instant Answer API).
 * Never fabricates live search output: if offline or blocked, honestly sets
 * performedLiveSearch = false with an explicit explanation.
 */
class SuperMixedResearchEngine(
    private val client: OkHttpClient = defaultClient(),
    private val duckDuckGoBaseUrl: String = "https://api.duckduckgo.com/",
    private val wikipediaSummaryBaseUrl: String = "https://en.wikipedia.org/api/rest_v1/page/summary/"
) {

    fun shouldTriggerResearch(prompt: String, alwaysForExtreme: Boolean): Boolean {
        val lower = prompt.lowercase()
        if (alwaysForExtreme) {
            val nonResearchSmallTalk = setOf("hi", "hello", "hey", "ok", "thanks")
            if (lower.trim() in nonResearchSmallTalk) return false
            return lower.length >= 12
        }
        val researchSignals = listOf(
            "latest", "current", "recent", "news", "documentation", "docs", "official",
            "compare", "versus", "vs ", "benchmark", "what is ", "who is ", "when did",
            "verify", "fact check", "citation", "source", "research"
        )
        return researchSignals.any { it in lower }
    }

    fun extractQueries(prompt: String): List<String> {
        val cleaned = prompt
            .replace(Regex("[^\\p{L}\\p{N}\\s+._-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return emptyList()

        val stopWords = setOf(
            "please", "explain", "describe", "compare", "create", "build", "make", "write",
            "latest", "recent", "current", "what", "who", "when", "where", "how", "why",
            "the", "and", "with", "for", "from", "about", "into", "that", "this", "step",
            "super", "mixed", "think", "solve", "verify"
        )
        val keywords = cleaned.split(' ')
            .filter { it.length > 2 && it.lowercase() !in stopWords }
            .distinct()
            .take(5)

        val primaryQuery = if (keywords.isNotEmpty()) keywords.joinToString(" ") else cleaned.take(64)
        val wikiTopic = keywords.take(3).joinToString("_").ifBlank { primaryQuery.replace(' ', '_') }
        return listOf(primaryQuery, wikiTopic).distinct()
    }

    suspend fun gatherResearch(prompt: String): ResearchSummary = withContext(Dispatchers.IO) {
        if (FreeTierGuard.MAX_ALLOWED_API_COST != 0.0) {
            return@withContext ResearchSummary(
                performedLiveSearch = false,
                statusNote = "Research aborted due to cost policy guard.",
                queries = emptyList(),
                citations = emptyList()
            )
        }

        val queries = extractQueries(prompt)
        if (queries.isEmpty()) {
            return@withContext ResearchSummary(
                performedLiveSearch = false,
                statusNote = "No searchable topic terms extracted from prompt.",
                queries = emptyList(),
                citations = emptyList()
            )
        }

        val citations = mutableListOf<ResearchCitation>()
        val errors = mutableListOf<String>()

        val primaryQuery = queries.first()
        runCatching { queryDuckDuckGo(primaryQuery) }
            .onSuccess { citations.addAll(it) }
            .onFailure {
                if (it is CancellationException) throw it
                errors.add("DuckDuckGo: ${it.localizedMessage ?: "unreachable"}")
            }

        val wikiTopic = queries.getOrNull(1) ?: primaryQuery
        runCatching { queryWikipediaSummary(wikiTopic) }
            .onSuccess { it?.let(citations::add) }
            .onFailure {
                if (it is CancellationException) throw it
                errors.add("Wikipedia: ${it.localizedMessage ?: "unreachable"}")
            }

        val uniqueCitations = citations.distinctBy { it.url }.take(5)
        if (uniqueCitations.isEmpty() && errors.size >= 2) {
            ResearchSummary(
                performedLiveSearch = false,
                statusNote = "Live $0.00 web research unavailable (${errors.joinToString("; ")}). Answering from verified model reasoning only.",
                queries = queries,
                citations = emptyList()
            )
        } else if (uniqueCitations.isEmpty()) {
            ResearchSummary(
                performedLiveSearch = true,
                statusNote = "Live $0.00 research endpoints responded with no instant summary snippets for '${primaryQuery}'.",
                queries = queries,
                citations = emptyList()
            )
        } else {
            ResearchSummary(
                performedLiveSearch = true,
                statusNote = "Retrieved ${uniqueCitations.size} verified $0.00 live citation(s).",
                queries = queries,
                citations = uniqueCitations
            )
        }
    }

    private fun queryDuckDuckGo(query: String): List<ResearchCitation> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val base = duckDuckGoBaseUrl.toHttpUrlOrNull() ?: return emptyList()
        val url = base.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "json")
            .addQueryParameter("no_html", "1")
            .addQueryParameter("skip_disambig", "1")
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "SuperMixedMultiModel/3.0 (Android)")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code} ($encoded)")
            }
            val body = resp.body?.string().orEmpty()
            val root = JSONObject(body)
            val list = mutableListOf<ResearchCitation>()
            val abstractText = root.optString("AbstractText", "").trim()
            val abstractUrl = root.optString("AbstractURL", "").trim()
            val heading = root.optString("Heading", query).trim().ifBlank { query }
            if (abstractText.isNotBlank() && abstractUrl.isNotBlank()) {
                list.add(
                    ResearchCitation(
                        title = heading,
                        url = abstractUrl,
                        snippet = abstractText.take(320),
                        sourceKind = "DuckDuckGo Instant Answer ($0.00)"
                    )
                )
            }
            val related = root.optJSONArray("RelatedTopics")
            if (related != null) {
                for (i in 0 until minOf(related.length(), 4)) {
                    val item = related.optJSONObject(i) ?: continue
                    val text = item.optString("Text", "").trim()
                    val firstUrl = item.optString("FirstURL", "").trim()
                    if (text.isNotBlank() && firstUrl.isNotBlank()) {
                        list.add(
                            ResearchCitation(
                                title = text.take(64),
                                url = firstUrl,
                                snippet = text.take(240),
                                sourceKind = "DuckDuckGo Related ($0.00)"
                            )
                        )
                    }
                }
            }
            return list
        }
    }

    private fun queryWikipediaSummary(topic: String): ResearchCitation? {
        val cleanTopic = URLEncoder.encode(topic.replace(' ', '_'), "UTF-8")
        val prefix = if (wikipediaSummaryBaseUrl.endsWith("/")) wikipediaSummaryBaseUrl else "$wikipediaSummaryBaseUrl/"
        val req = Request.Builder()
            .url("$prefix$cleanTopic")
            .get()
            .header("User-Agent", "SuperMixedMultiModel/3.0 (Android)")
            .build()

        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val root = JSONObject(body)
            val extract = root.optString("extract", "").trim()
            if (extract.isBlank()) return null
            val title = root.optString("title", topic).trim()
            val pageUrl = root.optJSONObject("content_urls")
                ?.optJSONObject("desktop")
                ?.optString("page")
                ?.takeIf { it.isNotBlank() }
                ?: "https://en.wikipedia.org/wiki/$cleanTopic"
            return ResearchCitation(
                title = title,
                url = pageUrl,
                snippet = extract.take(360),
                sourceKind = "Wikipedia REST ($0.00)"
            )
        }
    }

    fun formatContextForModels(summary: ResearchSummary): String {
        if (!summary.performedLiveSearch || summary.citations.isEmpty()) return ""
        return buildString {
            appendLine("VERIFIED LIVE RESEARCH CONTEXT ($0.00 PUBLIC SOURCES):")
            summary.citations.forEachIndexed { idx, c ->
                appendLine("[${idx + 1}] ${c.title} (${c.url})")
                appendLine("    ${c.snippet}")
            }
            appendLine("Cite sources accurately if referenced. Do not invent additional URLs.")
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6_000L, TimeUnit.MILLISECONDS)
            .readTimeout(8_000L, TimeUnit.MILLISECONDS)
            .build()
    }
}
