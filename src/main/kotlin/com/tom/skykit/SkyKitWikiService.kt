package com.tom.skykit

import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

data class WikiSearchHit(
    val title: String,
    val url: String
)

data class WikiSection(
    val title: String,
    val level: Int,
    val paragraphs: List<String>
)

data class WikiArticle(
    val title: String,
    val url: String,
    val sections: List<WikiSection>,
    val relatedLinks: List<String>
)

object SkyKitWikiService {
    private const val API_BASE = "https://hypixelskyblock.minecraft.wiki/api.php"
    private const val PAGE_BASE = "https://hypixelskyblock.minecraft.wiki/w/"

    private val headingRegex = Regex("""^(={2,4})\s*(.+?)\s*\1$""")
    private val privateUseGlyphRegex = Regex("""[\uE000-\uF8FF]""")
    private val multiSpaceRegex = Regex("""\s{2,}""")

    private val http: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build()
    }
    private val articleCache = ConcurrentHashMap<String, WikiArticle>()

    fun pageUrlForTitle(title: String): String =
        PAGE_BASE + URLEncoder.encode(title.trim().replace(' ', '_'), StandardCharsets.UTF_8).replace("%2F", "/")

    fun extractPageTitle(titleOrUrl: String): String {
        val trimmed = titleOrUrl.trim()
        if (trimmed.contains("/w/")) {
            return java.net.URLDecoder.decode(trimmed.substringAfter("/w/").substringBefore('#'), StandardCharsets.UTF_8)
                .replace('_', ' ')
        }
        return trimmed.replace('_', ' ')
    }

    fun searchAsync(query: String, onResult: (List<WikiSearchHit>, String?) -> Unit) {
        val q = query.trim()
        if (q.isEmpty()) {
            onResult(emptyList(), null)
            return
        }
        Thread({
            try {
                val hits = searchSync(q)
                onResult(hits, null)
            } catch (e: Exception) {
                onResult(emptyList(), "Wiki search error: ${e.message ?: "offline"}")
            }
        }, "skykit-wiki-search").apply { isDaemon = true }.start()
    }

    fun loadArticleAsync(titleOrUrl: String, onResult: (WikiArticle?, String?) -> Unit) {
        val rawTitle = extractPageTitle(titleOrUrl)
        if (rawTitle.isBlank()) {
            onResult(null, "Empty page title")
            return
        }
        articleCache[rawTitle.lowercase()]?.let { cached ->
            onResult(cached, null)
            return
        }
        Thread({
            try {
                var article = fetchArticleSync(rawTitle)
                if (article == null) {
                    val hits = searchSync(rawTitle)
                    val firstTitle = hits.firstOrNull()?.title
                    if (firstTitle != null && !firstTitle.equals(rawTitle, ignoreCase = true)) {
                        article = fetchArticleSync(firstTitle)
                    }
                }
                if (article != null) {
                    articleCache[rawTitle.lowercase()] = article
                    articleCache[article.title.lowercase()] = article
                    onResult(article, null)
                } else {
                    onResult(null, "No Wiki article found for \"$rawTitle\".")
                }
            } catch (e: Exception) {
                onResult(null, "Failed to load Wiki page: ${e.message ?: "network error"}")
            }
        }, "skykit-wiki-page").apply { isDaemon = true }.start()
    }

    private fun searchSync(query: String): List<WikiSearchHit> {
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20")
        val uri = URI.create("$API_BASE?action=opensearch&search=$enc&limit=14&format=json")
        val req = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(7))
            .header("User-Agent", "SkyKit/1.0")
            .GET()
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (resp.statusCode() !in 200..299) return emptyList()

        val root = JsonParser.parseString(resp.body()).asJsonArray
        if (root.size() < 2) return emptyList()
        val titles = root[1].asJsonArray
        val urls = if (root.size() >= 4) root[3].asJsonArray else null
        val out = ArrayList<WikiSearchHit>(titles.size())
        for (i in 0 until titles.size()) {
            val t = titles[i].asString
            val u = if (urls != null && i < urls.size()) urls[i].asString else pageUrlForTitle(t)
            out.add(WikiSearchHit(t, u))
        }
        return out
    }

    internal fun buildArticleQueryUrl(pageTitle: String): String {
        val enc = URLEncoder.encode(pageTitle.replace(' ', '_'), StandardCharsets.UTF_8).replace("+", "%20")
        return "$API_BASE?action=query&titles=$enc&prop=extracts%7Clinks&explaintext=1&plnamespace=0&pllimit=40&redirects=1&format=json"
    }

    private fun fetchArticleSync(pageTitle: String): WikiArticle? {
        val uri = URI.create(buildArticleQueryUrl(pageTitle))
        val req = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(8))
            .header("User-Agent", "SkyKit/1.0")
            .GET()
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (resp.statusCode() !in 200..299) return null

        val root = JsonParser.parseString(resp.body()).asJsonObject
        val pages = root.getAsJsonObject("query")?.getAsJsonObject("pages") ?: return null
        val pageObj = pages.entrySet().firstOrNull()?.value?.asJsonObject ?: return null
        if (pageObj.has("missing")) return null

        val actualTitle = pageObj.get("title")?.asString ?: pageTitle
        val extract = pageObj.get("extract")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val links = pageObj.getAsJsonArray("links")?.mapNotNull { el ->
            el.asJsonObject.get("title")?.takeIf { it.isJsonPrimitive }?.asString
        } ?: emptyList()

        return parseMediaWikiExtract(actualTitle, pageUrlForTitle(actualTitle), extract, links)
    }

    internal fun parseMediaWikiExtract(
        title: String,
        url: String,
        extract: String,
        rawLinks: List<String>
    ): WikiArticle {
        val sections = ArrayList<WikiSection>()
        var currentTitle = "Overview"
        var currentLevel = 1
        val currentParagraphs = ArrayList<String>()

        fun flushSection() {
            if (currentParagraphs.isNotEmpty()) {
                sections.add(WikiSection(currentTitle, currentLevel, currentParagraphs.toList()))
                currentParagraphs.clear()
            }
        }

        for (rawLine in extract.lines()) {
            val cleaned = cleanWikiLine(rawLine)
            if (cleaned.isEmpty()) continue
            val m = headingRegex.find(cleaned)
            if (m != null) {
                flushSection()
                currentLevel = m.groupValues[1].length
                currentTitle = m.groupValues[2].trim()
            } else {
                currentParagraphs.add(cleaned)
            }
        }
        flushSection()

        val filteredLinks = rawLinks
            .filter { it.isNotBlank() && !it.equals(title, ignoreCase = true) && !it.contains(':') }
            .distinct()
            .take(18)

        return WikiArticle(
            title = title,
            url = url,
            sections = sections,
            relatedLinks = filteredLinks
        )
    }

    private fun cleanWikiLine(line: String): String {
        val noGlyphs = privateUseGlyphRegex.replace(line, "")
        return multiSpaceRegex.replace(noGlyphs.trim(), " ").trim()
    }
}
