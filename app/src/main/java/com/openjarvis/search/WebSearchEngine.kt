package com.openjarvis.search

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Free, keyless web search adapter.
 * DuckDuckGo HTML results are treated as untrusted external content.
 */
class WebSearchEngine {
    data class SearchResult(
        val title: String,
        val url: String,
        val snippet: String
    )

    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(query: String, limit: Int = 6): Result<List<SearchResult>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val cleanQuery = query.trim()
                require(cleanQuery.length >= 2) { "عبارت جست‌وجو کوتاه یا خالی است." }
                require(cleanQuery.length <= 300) { "عبارت جست‌وجو بیش از حد طولانی است." }

                val encoded = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8.name())
                val request = Request.Builder()
                    .url("https://html.duckduckgo.com/html/?q=$encoded")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                    .header("Accept-Language", "fa-IR,fa;q=0.9,en;q=0.8")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("جست‌وجوی وب پاسخ HTTP ${response.code} داد.")
                    }
                    val html = response.body?.string().orEmpty()
                    if (html.isBlank()) throw IllegalStateException("پاسخ موتور جست‌وجو خالی بود.")

                    val document = Jsoup.parse(html)
                    val links = document.select("a.result__a, a.result-link")
                    val results = links.mapNotNull { link ->
                        val title = link.text().trim()
                        val rawUrl = link.attr("href").trim()
                        if (title.isBlank() || rawUrl.isBlank()) return@mapNotNull null

                        val resolvedUrl = resolveResultUrl(rawUrl)
                        if (!resolvedUrl.startsWith("https://") && !resolvedUrl.startsWith("http://")) {
                            return@mapNotNull null
                        }

                        val container = link.closest(".result") ?: link.parent()
                        val snippet = container
                            ?.selectFirst(".result__snippet, .result-snippet")
                            ?.text()
                            ?.trim()
                            .orEmpty()

                        SearchResult(title.take(240), resolvedUrl.take(2048), snippet.take(600))
                    }
                        .distinctBy { it.url }
                        .take(limit.coerceIn(1, 10))

                    if (results.isEmpty()) {
                        throw IllegalStateException("نتیجهٔ قابل‌استفاده‌ای دریافت نشد؛ ممکن است موتور جست‌وجو موقتاً دسترسی را محدود کرده باشد.")
                    }
                    results
                }
            }
        }

    private fun resolveResultUrl(raw: String): String {
        if (!raw.startsWith("/l/?") && !raw.contains("duckduckgo.com/l/")) return raw
        val encodedTarget = Regex("(?:^|[?&])uddg=([^&]+)")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?: return raw
        return runCatching {
            URLDecoder.decode(encodedTarget, StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }
}
