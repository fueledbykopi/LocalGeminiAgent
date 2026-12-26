package com.localgemini.agent.agent

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object WebSearchTool {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun search(query: String, maxResults: Int = 5): String {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://html.duckduckgo.com/html/?q=$encoded"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile Safari/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "Web search gagal (HTTP ${resp.code})."
                val html = resp.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val results = doc.select(".result")
                if (results.isEmpty()) return "Tidak ada hasil ditemukan untuk: $query"

                val sb = StringBuilder()
                for ((i, el) in results.take(maxResults).withIndex()) {
                    val title = el.selectFirst(".result__a")?.text().orEmpty()
                    val link = el.selectFirst(".result__url")?.text()?.trim().orEmpty()
                    val snippet = el.selectFirst(".result__snippet")?.text().orEmpty()
                    sb.append("${i + 1}. $title\n   URL: $link\n   $snippet\n\n")
                }
                sb.toString().trim()
            }
        } catch (e: Exception) {
            "Web search error: ${e.message}"
        }
    }

    fun fetchUrl(url: String, maxChars: Int = 2800): String {
        return try {
            val normalized = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
            val req = Request.Builder()
                .url(normalized)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile Safari/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "Gagal membuka URL (HTTP ${resp.code})."
                val body = resp.body?.string().orEmpty()
                val doc = Jsoup.parse(body)
                doc.select("script, style, nav, footer, noscript").remove()
                val text = doc.body()?.text().orEmpty().replace(Regex("\\s+"), " ").trim()
                if (text.length > maxChars) text.take(maxChars) + "... [truncated]" else text
            }
        } catch (e: Exception) {
            "Fetch URL error: ${e.message}"
        }
    }
}
