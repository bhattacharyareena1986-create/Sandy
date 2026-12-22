package com.example.network

import com.example.orchestration.FreeTierGuard
import com.example.repositories.AppPreferences
import com.example.repositories.NetMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import java.net.UnknownServiceException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class LiveNetSource(
    val title: String,
    val url: String,
    val snippet: String,
    val sourceKind: String,
    val latencyMs: Long = 0L
)

data class LiveNetResult(
    val triggered: Boolean,
    val modeUsed: NetMode,
    val querySummary: String = "",
    val sources: List<LiveNetSource> = emptyList(),
    val contextBlock: String = "",
    val totalLatencyMs: Long = 0L,
    val fromCache: Boolean = false,
    val statusNote: String = ""
)

data class LiveNetConnectionTestResult(
    val success: Boolean,
    val httpCode: Int?,
    val latencyMs: Long,
    val message: String
)

private data class CachedLiveNetEntry(
    val createdAtMs: Long,
    val result: LiveNetResult
)

/**
 * $0.00 Hybrid Live Internet & Web-Grounding Engine.
 * Supports:
 * - Direct URL Reader (HTML sanitizer stripping scripts/styles/nav/footer -> title + body text)
 * - Free keyless search grounding (DuckDuckGo Instant Answer + HTML fallback + Wikipedia REST Summary)
 * - Strict configurable context budget (Low 2.5k / Balanced 5.5k default / Deep 9k chars)
 * - 5-minute in-memory LRU cache
 * - 8s connect / 12s read OkHttp timeouts, cancellable via PowerStop/coroutine cancellation
 * - Graceful 403/429/offline fallback with zero crashes
 */
class LiveNetEngine(
    private val client: OkHttpClient = defaultClient(),
    private val duckDuckGoApiBaseUrl: String = "https://api.duckduckgo.com/",
    private val duckDuckGoHtmlBaseUrl: String = "https://html.duckduckgo.com/html/",
    private val wikipediaSummaryBaseUrl: String = "https://en.wikipedia.org/api/rest_v1/page/summary/",
    private val networkOnlineProvider: () -> Boolean = { true },
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<String, CachedLiveNetEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLiveNetEntry>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            lruCache.clear()
        }
    }

    fun cacheSize(): Int = synchronized(cacheLock) { lruCache.size }

    fun extractUrls(prompt: String): List<String> {
        return URL_REGEX.findAll(prompt)
            .map { it.value.trimEnd('.', ',', ';', ')', ']', '"', '\'') }
            .filter { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
            .distinct()
            .take(2)
            .toList()
    }

    /**
     * AUTO intent trigger: returns true ONLY for URLs, current/latest/2025/2026 facts, prices,
     * release versions, docs, or explicit search cues. Skips casual greetings & offline code edits.
     */
    fun shouldTriggerLiveNet(prompt: String, mode: NetMode): Boolean {
        return when (mode) {
            NetMode.OFF -> false
            NetMode.LIVE -> prompt.isNotBlank()
            NetMode.AUTO -> {
                val trimmed = prompt.trim()
                if (trimmed.isEmpty()) return false
                val lower = trimmed.lowercase()
                if (lower in CASUAL_SKIP_WORDS) return false
                if (extractUrls(trimmed).isNotEmpty()) return true

                val offlineCodeSignals = listOf(
                    "refactor this", "fix this syntax", "rename variable", "convert this code",
                    "write a snake game", "build a calculator", "create a html"
                )
                val explicitOnlineCues = listOf(
                    "search ", "search:", "look up", "browse ", "online", "live web", "on the web",
                    "latest", "current ", "today", "recent", "news", "release version", "version of",
                    "price", "pricing", "cost of", "weather", "stock ", "2025", "2026",
                    "documentation", "official docs", "changelog", "what happened", "who won"
                )
                if (explicitOnlineCues.any { it in lower }) return true
                if (offlineCodeSignals.any { it in lower }) return false
                false
            }
        }
    }

    suspend fun fetchGrounding(
        prompt: String,
        mode: NetMode,
        budgetChars: Int = AppPreferences.DEFAULT_WEB_CONTEXT_BUDGET_CHARS
    ): LiveNetResult = withContext(Dispatchers.IO) {
        val safeBudget = budgetChars.coerceIn(1_000, 12_000)

        if (FreeTierGuard.MAX_ALLOWED_API_COST != 0.0) {
            return@withContext LiveNetResult(
                triggered = false,
                modeUsed = mode,
                statusNote = "Live Net disabled by $0.00 cost guard."
            )
        }

        if (!shouldTriggerLiveNet(prompt, mode)) {
            return@withContext LiveNetResult(
                triggered = false,
                modeUsed = mode,
                statusNote = if (mode == NetMode.OFF) "Live Net is OFF." else "Answered locally (no live web needed)."
            )
        }

        if (!networkOnlineProvider()) {
            return@withContext LiveNetResult(
                triggered = true,
                modeUsed = mode,
                statusNote = "Offline mode — live web lookup skipped safely."
            )
        }

        val cacheKey = "${mode.name}|$safeBudget|${prompt.trim().lowercase()}"
        synchronized(cacheLock) {
            val cached = lruCache[cacheKey]
            if (cached != null && nowMsProvider() - cached.createdAtMs <= CACHE_TTL_MS) {
                return@withContext cached.result.copy(fromCache = true, statusNote = "${cached.result.statusNote} (cached)")
            }
        }

        val startMs = nowMsProvider()
        val collectedSources = mutableListOf<LiveNetSource>()
        val notes = mutableListOf<String>()
        val urls = extractUrls(prompt)

        // 1) Direct URL Reader
        for (url in urls) {
            runCatching { readDirectUrl(url, safeBudget) }
                .onSuccess { source ->
                    if (source != null) collectedSources.add(source)
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    notes.add("URL fetch skipped (${formatShortError(err)})")
                }
        }

        // 2) Keyless $0.00 search grounding (DuckDuckGo IA -> HTML fallback -> Wikipedia REST)
        val searchQuery = extractSearchQuery(prompt)
        if (searchQuery.isNotBlank() && collectedSources.size < MAX_SOURCES) {
            val ddgSources = runCatching { queryDuckDuckGoInstant(searchQuery) }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    notes.add("DDG IA: ${formatShortError(err)}")
                }
                .getOrDefault(emptyList())
            collectedSources.addAll(ddgSources)

            if (collectedSources.isEmpty()) {
                val htmlSources = runCatching { queryDuckDuckGoHtml(searchQuery) }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        notes.add("DDG HTML: ${formatShortError(err)}")
                    }
                    .getOrDefault(emptyList())
                collectedSources.addAll(htmlSources)
            }

            if (collectedSources.size < MAX_SOURCES) {
                val wikiTopic = searchQuery.split(' ').take(3).joinToString("_")
                val wiki = runCatching { queryWikipediaSummary(wikiTopic) }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        notes.add("Wiki: ${formatShortError(err)}")
                    }
                    .getOrNull()
                if (wiki != null) collectedSources.add(wiki)
            }
        }

        val uniqueSources = collectedSources
            .distinctBy { it.url }
            .take(MAX_SOURCES)
        val contextBlock = buildBoundedContextBlock(uniqueSources, safeBudget)
        val totalLatency = (nowMsProvider() - startMs).coerceAtLeast(0L)

        val statusNote = when {
            uniqueSources.isNotEmpty() -> "Checked ${uniqueSources.size} source(s) in ${totalLatency}ms ($0.00)"
            notes.isNotEmpty() -> "Live web unavailable (${notes.joinToString("; ")}); continuing with model knowledge."
            else -> "No live web snippets matched '$searchQuery'."
        }

        val result = LiveNetResult(
            triggered = true,
            modeUsed = mode,
            querySummary = searchQuery,
            sources = uniqueSources,
            contextBlock = contextBlock,
            totalLatencyMs = totalLatency,
            fromCache = false,
            statusNote = statusNote
        )

        if (uniqueSources.isNotEmpty()) {
            synchronized(cacheLock) {
                lruCache[cacheKey] = CachedLiveNetEntry(createdAtMs = nowMsProvider(), result = result)
            }
        }
        result
    }

    suspend fun testConnection(): LiveNetConnectionTestResult = withContext(Dispatchers.IO) {
        if (!networkOnlineProvider()) {
            return@withContext LiveNetConnectionTestResult(
                success = false,
                httpCode = null,
                latencyMs = 0L,
                message = "Device is offline."
            )
        }
        val start = nowMsProvider()
        val base = duckDuckGoApiBaseUrl.toHttpUrlOrNull()
            ?: return@withContext LiveNetConnectionTestResult(false, null, 0L, "Invalid search endpoint.")
        val url = base.newBuilder()
            .addQueryParameter("q", "Kotlin")
            .addQueryParameter("format", "json")
            .addQueryParameter("no_html", "1")
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .build()
        try {
            val (code, bodyLen) = executeCancellable(req) { resp ->
                resp.code to (resp.body?.string()?.length ?: 0)
            }
            val latency = (nowMsProvider() - start).coerceAtLeast(0L)
            if (code in 200..299) {
                LiveNetConnectionTestResult(true, code, latency, "Live Net OK (HTTP $code, ${bodyLen} bytes, ${latency}ms)")
            } else {
                LiveNetConnectionTestResult(false, code, latency, "Live Net returned HTTP $code (${latency}ms)")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val latency = (nowMsProvider() - start).coerceAtLeast(0L)
            LiveNetConnectionTestResult(false, null, latency, "Live Net failed: ${formatShortError(e)}")
        }
    }

    internal suspend fun readDirectUrl(url: String, budgetChars: Int): LiveNetSource? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val req = Request.Builder()
            .url(parsed)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
            .build()
        val start = nowMsProvider()
        return NetworkMonitor.withTransientRetry(maxRetries = 1) {
            executeCancellable(req) { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}")
                }
                val contentType = resp.header("Content-Type")?.lowercase()?.trim().orEmpty()
                if (!isSupportedTextContentType(contentType)) {
                    return@executeCancellable null
                }
                val rawBody = readBoundedBodyUtf8(resp, MAX_DIRECT_URL_BYTES)
                val latency = (nowMsProvider() - start).coerceAtLeast(0L)
                val (title, readable) = extractReadableTextFromHtml(rawBody, fallbackTitle = parsed.host)
                val snippet = readable.take(budgetChars.coerceAtLeast(400))
                if (snippet.isBlank()) return@executeCancellable null
                LiveNetSource(
                    title = title,
                    url = url,
                    snippet = snippet,
                    sourceKind = "Direct URL ($0.00)",
                    latencyMs = latency
                )
            }
        }
    }

    private suspend fun queryDuckDuckGoInstant(query: String): List<LiveNetSource> {
        val base = duckDuckGoApiBaseUrl.toHttpUrlOrNull() ?: return emptyList()
        val url = base.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "json")
            .addQueryParameter("no_html", "1")
            .addQueryParameter("skip_disambig", "1")
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .build()
        val start = nowMsProvider()
        return executeCancellable(req) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val latency = (nowMsProvider() - start).coerceAtLeast(0L)
            val root = JSONObject(body)
            val list = mutableListOf<LiveNetSource>()
            val abstractText = root.optString("AbstractText", "").trim()
            val abstractUrl = root.optString("AbstractURL", "").trim()
            val heading = root.optString("Heading", query).trim().ifBlank { query }
            if (abstractText.isNotBlank() && abstractUrl.isNotBlank()) {
                list.add(
                    LiveNetSource(
                        title = heading,
                        url = abstractUrl,
                        snippet = abstractText.take(600),
                        sourceKind = "DuckDuckGo IA",
                        latencyMs = latency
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
                            LiveNetSource(
                                title = text.take(64),
                                url = firstUrl,
                                snippet = text.take(360),
                                sourceKind = "DuckDuckGo IA",
                                latencyMs = latency
                            )
                        )
                    }
                }
            }
            list
        }
    }

    private suspend fun queryDuckDuckGoHtml(query: String): List<LiveNetSource> {
        val base = duckDuckGoHtmlBaseUrl.toHttpUrlOrNull() ?: return emptyList()
        val url = base.newBuilder()
            .addQueryParameter("q", query)
            .build()
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .build()
        val start = nowMsProvider()
        return executeCancellable(req) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val html = resp.body?.string().orEmpty()
            val latency = (nowMsProvider() - start).coerceAtLeast(0L)
            parseDuckDuckGoHtmlResults(html, latency)
        }
    }

    private suspend fun queryWikipediaSummary(topic: String): LiveNetSource? {
        if (topic.isBlank()) return null
        val encoded = URLEncoder.encode(topic.replace(' ', '_'), "UTF-8")
        val prefix = if (wikipediaSummaryBaseUrl.endsWith("/")) wikipediaSummaryBaseUrl else "$wikipediaSummaryBaseUrl/"
        val req = Request.Builder()
            .url("$prefix$encoded")
            .get()
            .header("User-Agent", USER_AGENT)
            .build()
        val start = nowMsProvider()
        return executeCancellable(req) { resp ->
            if (resp.code == 404) return@executeCancellable null
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val latency = (nowMsProvider() - start).coerceAtLeast(0L)
            val root = JSONObject(body)
            val extract = root.optString("extract", "").trim()
            if (extract.isBlank()) return@executeCancellable null
            val title = root.optString("title", topic).trim()
            val pageUrl = root.optJSONObject("content_urls")
                ?.optJSONObject("desktop")
                ?.optString("page")
                ?.takeIf { it.isNotBlank() }
                ?: "https://en.wikipedia.org/wiki/$encoded"
            LiveNetSource(
                title = title,
                url = pageUrl,
                snippet = extract.take(700),
                sourceKind = "Wikipedia REST",
                latencyMs = latency
            )
        }
    }

    private suspend fun <T> executeCancellable(request: Request, handler: (Response) -> T): T =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        try {
                            val value = handler(resp)
                            if (cont.isActive) cont.resume(value)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                }
            })
        }

    fun extractSearchQuery(prompt: String): String {
        val withoutUrls = URL_REGEX.replace(prompt, " ")
        val cleaned = withoutUrls
            .replace(Regex("[^\\p{L}\\p{N}\\s+._-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return ""
        val words = cleaned.split(' ')
            .filter { it.length > 2 && it.lowercase() !in STOP_WORDS }
            .distinct()
            .take(6)
        return if (words.isNotEmpty()) words.joinToString(" ") else cleaned.take(64)
    }

    companion object {
        const val MAX_SOURCES = 5
        const val MAX_CACHE_ENTRIES = 24
        const val CACHE_TTL_MS = 5L * 60L * 1000L
        const val MAX_DIRECT_URL_BYTES = 512 * 1024
        private const val USER_AGENT = "SuperMixedMultiModel/1.0 (Android; $0.00 LiveNet)"

        internal fun isSupportedTextContentType(rawHeader: String): Boolean {
            if (rawHeader.isBlank()) return true
            val mediaType = rawHeader.substringBefore(';').trim().lowercase()
            return mediaType.startsWith("text/") ||
                mediaType == "application/json" ||
                mediaType == "application/xhtml+xml"
        }

        internal fun readBoundedBodyUtf8(resp: Response, maxBytes: Int): String {
            val body = resp.body ?: return ""
            val safeLimit = maxBytes.coerceAtLeast(1)
            val buffer = ByteArray(8 * 1024)
            val out = ByteArrayOutputStream(minOf(safeLimit, 64 * 1024))
            body.byteStream().use { input ->
                var totalRead = 0
                while (totalRead < safeLimit) {
                    val remaining = safeLimit - totalRead
                    val toRead = minOf(buffer.size, remaining)
                    val read = input.read(buffer, 0, toRead)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    totalRead += read
                }
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }

        private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
        private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val SCRIPT_REGEX = Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val STYLE_REGEX = Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val NAV_REGEX = Regex("""<nav\b[^>]*>.*?</nav>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val FOOTER_REGEX = Regex("""<footer\b[^>]*>.*?</footer>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val TAG_REGEX = Regex("""<[^>]+>""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val DDG_LINK_REGEX = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val CASUAL_SKIP_WORDS = setOf(
            "hi", "hello", "hey", "ok", "okay", "thanks", "thank you", "yo", "sup", "bye"
        )

        private val STOP_WORDS = setOf(
            "please", "explain", "describe", "search", "find", "tell", "about", "what", "when",
            "where", "how", "why", "the", "and", "with", "for", "from", "into", "that", "this",
            "your", "can", "you", "give", "show", "online", "web", "live"
        )

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8_000L, TimeUnit.MILLISECONDS)
            .readTimeout(12_000L, TimeUnit.MILLISECONDS)
            .writeTimeout(8_000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()

        fun extractReadableTextFromHtml(rawHtml: String, fallbackTitle: String = "Web Page"): Pair<String, String> {
            val rawTitle = TITLE_REGEX.find(rawHtml)?.groupValues?.getOrNull(1)
                ?.let { TAG_REGEX.replace(it, " ") }
                ?.let(::decodeHtmlEntities)
                ?.replace(WHITESPACE_REGEX, " ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: fallbackTitle

            val stripped = rawHtml
                .replace(SCRIPT_REGEX, " ")
                .replace(STYLE_REGEX, " ")
                .replace(NAV_REGEX, " ")
                .replace(FOOTER_REGEX, " ")
                .replace(TAG_REGEX, " ")
            val text = decodeHtmlEntities(stripped)
                .replace(WHITESPACE_REGEX, " ")
                .trim()
            return rawTitle to text
        }

        fun buildBoundedContextBlock(sources: List<LiveNetSource>, budgetChars: Int): String {
            if (sources.isEmpty()) return ""
            val cap = budgetChars.coerceIn(500, 12_000)
            val header = "VERIFIED LIVE WEB GROUNDING CONTEXT ($0.00 PUBLIC SOURCES):\n"
            val footer = "\nCite only URLs above when referencing live web facts."
            val sb = StringBuilder(header)
            for ((idx, src) in sources.withIndex()) {
                val entry = "[${idx + 1}] ${src.title} (${src.url})\n${src.snippet}\n"
                if (sb.length + entry.length + footer.length > cap) {
                    val remaining = (cap - sb.length - footer.length).coerceAtLeast(0)
                    if (remaining > 40) {
                        sb.append(entry.take(remaining))
                    }
                    break
                }
                sb.append(entry)
            }
            sb.append(footer)
            return sb.toString().take(cap)
        }

        internal fun parseDuckDuckGoHtmlResults(html: String, latencyMs: Long): List<LiveNetSource> {
            return DDG_LINK_REGEX.findAll(html).take(4).mapNotNull { match ->
                val url = match.groupValues.getOrNull(1)?.trim().orEmpty()
                val title = match.groupValues.getOrNull(2)
                    ?.let { TAG_REGEX.replace(it, "") }
                    ?.let(::decodeHtmlEntities)
                    ?.replace(WHITESPACE_REGEX, " ")
                    ?.trim()
                    .orEmpty()
                if (url.startsWith("http") && title.isNotBlank()) {
                    LiveNetSource(
                        title = title.take(80),
                        url = url,
                        snippet = title,
                        sourceKind = "DuckDuckGo Web",
                        latencyMs = latencyMs
                    )
                } else {
                    null
                }
            }.toList()
        }

        private fun decodeHtmlEntities(input: String): String = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")

        private fun formatShortError(err: Throwable): String {
            val msg = err.message.orEmpty()
            return when {
                err is UnknownServiceException || "cleartext" in msg.lowercase() ->
                    "Cleartext HTTP blocked (use https://)"
                "403" in msg -> "HTTP 403 blocked"
                "429" in msg -> "HTTP 429 rate-limited"
                msg.isNotBlank() -> msg.take(60)
                else -> err::class.java.simpleName
            }
        }
    }
}
