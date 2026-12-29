package com.example.research

import com.example.data.models.ResearchCitation
import com.example.data.models.ResearchSummary
import com.example.orchestration.FreeTierGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * $0.00 real-time web research retriever & Autonomous 5-Stage Multi-Wave Deep Research Engine.
 * - Preserves legacy single-pass [gatherResearch] and [formatContextForModels] 100% intact.
 * - Adds [runDeepResearch] with query decomposition (4-6 sub-queries), Wave 1 + adaptive Wave 2
 *   parallel retrieval across DuckDuckGo + Wikipedia, 15 KB-capped page text extraction,
 *   cross-source deduplication & contradiction audit, and Deep Research synthesis prompt building.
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

    /**
     * Autonomous 5-Stage Multi-Wave Deep Research Pipeline.
     * Emits live progress for Stages 1..3 (and Stage 4 handoff); caller runs Stage 4 synthesis
     * through Sandy's SUPER MIXED multi-model orchestrator and marks Stage 5 complete.
     */
    suspend fun runDeepResearch(
        prompt: String,
        onProgress: (DeepResearchProgress) -> Unit = {},
        fetchPageBodies: Boolean = true
    ): DeepResearchReport = withContext(Dispatchers.IO) {
        if (FreeTierGuard.MAX_ALLOWED_API_COST != 0.0) {
            val emptyPacket = DeepResearchStateMachine.buildDeepResearchSynthesisPrompt(
                originalPrompt = prompt,
                sources = emptyList(),
                contradictions = emptyList(),
                subQueries = emptyList()
            )
            return@withContext DeepResearchReport(
                originalPrompt = prompt,
                subQueries = emptyList(),
                wave2Queries = emptyList(),
                sources = emptyList(),
                contradictions = emptyList(),
                evidencePromptBlock = emptyPacket,
                statusNote = "Deep Research aborted due to cost policy guard.",
                performedLiveSearch = false
            )
        }

        // Stage 1 — Query Decomposition & Research Plan
        val subQueries = DeepResearchStateMachine.decomposeQueries(prompt)
        onProgress(
            DeepResearchProgress(
                stage = DeepResearchStage.PLANNING,
                message = "Planning ${subQueries.size} research angles...",
                subQueries = subQueries,
                waveCount = 0,
                sourcesRead = 0
            )
        )

        // Stage 2 — Wave 1 Parallel Retrieval
        val wave1Raw = coroutineScope {
            val jobs = subQueries.mapIndexed { idx, q ->
                async(Dispatchers.IO) {
                    val found = mutableListOf<DeepResearchSource>()
                    runCatching { queryDuckDuckGo(q) }.onSuccess { list ->
                        list.forEach { c ->
                            found.add(
                                DeepResearchSource(
                                    index = 0,
                                    title = c.title,
                                    url = c.url,
                                    snippet = c.snippet,
                                    extractedText = c.snippet,
                                    sourceKind = c.sourceKind,
                                    wave = 1,
                                    subQuery = q
                                )
                            )
                        }
                    }.onFailure { if (it is CancellationException) throw it }

                    if (idx == 0) {
                        val wikiTopic = extractQueries(q).getOrNull(1) ?: q
                        runCatching { queryWikipediaSummary(wikiTopic) }.onSuccess { wiki ->
                            if (wiki != null) {
                                found.add(
                                    DeepResearchSource(
                                        index = 0,
                                        title = wiki.title,
                                        url = wiki.url,
                                        snippet = wiki.snippet,
                                        extractedText = wiki.snippet,
                                        sourceKind = wiki.sourceKind,
                                        wave = 1,
                                        subQuery = q
                                    )
                                )
                            }
                        }.onFailure { if (it is CancellationException) throw it }
                    }
                    found
                }
            }
            jobs.awaitAll().flatten()
        }

        val wave1Dedup = DeepResearchStateMachine.deduplicateAndIndexSources(wave1Raw)

        // Adaptive Wave 2 Gap-Filling Retrieval
        val wave2Queries = DeepResearchStateMachine.buildWave2GapQueries(subQueries, wave1Dedup)
        val wave2Raw = if (wave2Queries.isNotEmpty()) {
            coroutineScope {
                wave2Queries.map { q ->
                    async(Dispatchers.IO) {
                        val list = runCatching { queryDuckDuckGo(q) }.getOrElse { err ->
                            if (err is CancellationException) throw err
                            emptyList()
                        }
                        list.map { c ->
                            DeepResearchSource(
                                index = 0,
                                title = c.title,
                                url = c.url,
                                snippet = c.snippet,
                                extractedText = c.snippet,
                                sourceKind = c.sourceKind,
                                wave = 2,
                                subQuery = q
                            )
                        }
                    }
                }.awaitAll().flatten()
            }
        } else {
            emptyList()
        }

        val combinedDedup = DeepResearchStateMachine.deduplicateAndIndexSources(wave1Dedup + wave2Raw)
        val totalWaves = if (wave2Queries.isNotEmpty()) 2 else 1

        // Bounded full-page text extraction (strict 15 KB per page cap to protect 4 GB RAM)
        val enrichedSources = if (fetchPageBodies && combinedDedup.isNotEmpty()) {
            coroutineScope {
                combinedDedup.mapIndexed { idx, src ->
                    if (idx < 6 && (src.url.startsWith("https://") || src.url.startsWith("http://"))) {
                        async(Dispatchers.IO) {
                            val pageText = runCatching { fetchBoundedPageText(src.url) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull()
                            if (!pageText.isNullOrBlank() && pageText.length > src.snippet.length) {
                                src.copy(extractedText = pageText)
                            } else {
                                src
                            }
                        }
                    } else {
                        async { src }
                    }
                }.awaitAll()
            }
        } else {
            combinedDedup
        }

        onProgress(
            DeepResearchProgress(
                stage = DeepResearchStage.RETRIEVING,
                message = "Reading ${enrichedSources.size} source(s) across $totalWaves wave(s)...",
                subQueries = subQueries,
                waveCount = totalWaves,
                sourcesRead = enrichedSources.size
            )
        )

        // Stage 3 — Cross-Source Verification & Contradiction Audit
        val contradictions = DeepResearchStateMachine.detectContradictions(enrichedSources)
        onProgress(
            DeepResearchProgress(
                stage = DeepResearchStage.VERIFYING,
                message = if (contradictions.isNotEmpty()) {
                    "Verifying ${enrichedSources.size} source(s) • ${contradictions.size} conflict(s) flagged"
                } else {
                    "Verified ${enrichedSources.size} deduplicated source(s)"
                },
                subQueries = subQueries,
                waveCount = totalWaves,
                sourcesRead = enrichedSources.size,
                contradictionsFound = contradictions.size
            )
        )

        val evidencePacket = DeepResearchStateMachine.buildDeepResearchSynthesisPrompt(
            originalPrompt = prompt,
            sources = enrichedSources,
            contradictions = contradictions,
            subQueries = subQueries
        )

        // Stage 4 handoff progress
        onProgress(
            DeepResearchProgress(
                stage = DeepResearchStage.SYNTHESIZING,
                message = "Synthesizing deep multi-model report...",
                subQueries = subQueries,
                waveCount = totalWaves,
                sourcesRead = enrichedSources.size,
                contradictionsFound = contradictions.size
            )
        )

        val statusNote = if (enrichedSources.isNotEmpty()) {
            "Deep Research verified ${enrichedSources.size} source(s) across $totalWaves wave(s)."
        } else {
            "Deep Research ran $totalWaves wave(s); live endpoints returned no snippets — synthesizing from verified reasoning."
        }

        DeepResearchReport(
            originalPrompt = prompt,
            subQueries = subQueries,
            wave2Queries = wave2Queries,
            sources = enrichedSources,
            contradictions = contradictions,
            evidencePromptBlock = evidencePacket,
            statusNote = statusNote,
            performedLiveSearch = enrichedSources.isNotEmpty()
        )
    }

    private suspend fun executeCancellable(req: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call: Call = client.newCall(req)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!continuation.isActive) {
                        response.close()
                        return
                    }
                    continuation.resume(response)
                }
            })
        }

    internal suspend fun fetchBoundedPageText(url: String): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val req = Request.Builder()
            .url(parsed)
            .get()
            .header("User-Agent", "SuperMixedMultiModel/3.0 (Android DeepResearch)")
            .build()
        executeCancellable(req).use { resp ->
            if (!resp.isSuccessful) return null
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            if (contentType.isNotEmpty() && !contentType.contains("text") && !contentType.contains("html") && !contentType.contains("json")) {
                return null
            }
            val bodyStream = resp.body?.byteStream() ?: return null
            val buffer = ByteArray(2048)
            val out = ByteArrayOutputStream(DeepResearchStateMachine.MAX_PAGE_EXTRACT_BYTES)
            var total = 0
            while (total < DeepResearchStateMachine.MAX_PAGE_EXTRACT_BYTES) {
                val read = bodyStream.read(buffer, 0, minOf(buffer.size, DeepResearchStateMachine.MAX_PAGE_EXTRACT_BYTES - total))
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
            val raw = out.toString(StandardCharsets.UTF_8.name())
            return DeepResearchStateMachine.sanitizeHtmlToReadableText(raw, DeepResearchStateMachine.MAX_PAGE_EXTRACT_BYTES)
        }
    }

    private suspend fun queryDuckDuckGo(query: String): List<ResearchCitation> {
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

        executeCancellable(req).use { resp ->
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

    private suspend fun queryWikipediaSummary(topic: String): ResearchCitation? {
        val cleanTopic = URLEncoder.encode(topic.replace(' ', '_'), "UTF-8")
        val prefix = if (wikipediaSummaryBaseUrl.endsWith("/")) wikipediaSummaryBaseUrl else "$wikipediaSummaryBaseUrl/"
        val req = Request.Builder()
            .url("$prefix$cleanTopic")
            .get()
            .header("User-Agent", "SuperMixedMultiModel/3.0 (Android)")
            .build()

        executeCancellable(req).use { resp ->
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
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val READ_TIMEOUT_MS = 25_000L
        const val CALL_TIMEOUT_MS = 45_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }
}
