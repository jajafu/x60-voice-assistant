package com.va.voiceassistant.liveinfo

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

data class NewsItem(
    val title: String,
    val source: String?,
    val publishedAt: String?,
    val snippet: String?,
)

class GoogleNewsRssClient(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = DEFAULT_BASE_URL,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    suspend fun searchNews(
        query: String,
        days: Int? = null,
        maxItems: Int = DEFAULT_MAX_ITEMS,
    ): List<NewsItem> {
        val normalizedQuery = query.trim()
        val isHeadlines = normalizedQuery.isEmpty() || normalizedQuery in HEADLINE_KEYWORDS
        if (isHeadlines) {
            val xml = client.awaitGetText(buildHeadlinesUrl(), ACCEPT_RSS)
            return parseRss(xml, maxItems)
        }
        val clampedDays = days?.takeIf { it in 1..30 }
        val firstQuery = if (clampedDays != null) "$normalizedQuery when:${clampedDays}d" else normalizedQuery
        val firstItems = parseRss(client.awaitGetText(buildSearchUrl(firstQuery), ACCEPT_RSS), maxItems)
        if (firstItems.isNotEmpty() || clampedDays == null) {
            return firstItems
        }
        // 時間條件過嚴查無結果時，放寬一次不限天數重查，避免漏掉剛過視窗的新聞。
        return parseRss(client.awaitGetText(buildSearchUrl(normalizedQuery), ACCEPT_RSS), maxItems)
    }

    internal fun buildHeadlinesUrl(): HttpUrl = baseUrl.newBuilder()
        .addPathSegment("rss")
        .addQueryParameter("hl", "zh-TW")
        .addQueryParameter("gl", "TW")
        .addQueryParameter("ceid", "TW:zh-Hant")
        .build()

    internal fun buildSearchUrl(query: String): HttpUrl = baseUrl.newBuilder()
        .addPathSegments("rss/search")
        .addQueryParameter("q", query)
        .addQueryParameter("hl", "zh-TW")
        .addQueryParameter("gl", "TW")
        .addQueryParameter("ceid", "TW:zh-Hant")
        .build()

    internal fun parseRss(xml: String, maxItems: Int = DEFAULT_MAX_ITEMS): List<NewsItem> {
        val trimmed = xml.trimStart('\uFEFF').trim()
        if (trimmed.isEmpty()) return emptyList()
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            runCatching { isXIncludeAware = false }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> InputSource(StringReader("")) }
            setErrorHandler(SILENT_XML_ERROR_HANDLER)
        }
        val document = builder.parse(InputSource(StringReader(trimmed)))
        val itemNodes = document.getElementsByTagName("item")
        val results = mutableListOf<NewsItem>()
        val zone = zoneIdProvider()
        for (i in 0 until itemNodes.length) {
            if (results.size >= maxItems) break
            val element = itemNodes.item(i) as? Element ?: continue
            val rawTitle = element.firstChildText("title")?.trim().orEmpty()
            if (rawTitle.isEmpty()) continue
            val source = element.firstChildText("source")?.trim()?.takeIf { it.isNotEmpty() }
            val title = stripTrailingSource(rawTitle, source)
            val publishedAt = element.firstChildText("pubDate")?.let { formatPubDate(it, zone) }
            val rawDescription = element.firstChildText("description")
            val cleanedSnippet = rawDescription?.let { cleanSnippet(it, title, source) }
            results += NewsItem(
                title = title,
                source = source,
                publishedAt = publishedAt,
                snippet = cleanedSnippet,
            )
        }
        return results
    }

    fun formatForLlm(query: String, items: List<NewsItem>): String {
        if (items.isEmpty()) {
            return if (query.isBlank()) {
                "目前從 Google News 查無頭條新聞。"
            } else {
                "從 Google News 查無符合「$query」的新聞，可嘗試改用更簡短的關鍵字再查一次，或如實告知使用者目前查不到相關報導。"
            }
        }
        val header = if (query.isBlank()) {
            "Google News 台灣頭條新聞（僅含標題與摘要）："
        } else {
            "Google News 關於「$query」的新聞（僅含標題與摘要）："
        }
        val sb = StringBuilder(header)
        items.forEachIndexed { idx, item ->
            val meta = listOfNotNull(item.publishedAt, item.source).joinToString("｜")
            val line = buildString {
                append("\n")
                append(idx + 1)
                append(". ")
                if (meta.isNotEmpty()) {
                    append("[")
                    append(meta)
                    append("] ")
                }
                append(item.title)
                if (!item.snippet.isNullOrBlank()) {
                    append(" — ")
                    append(item.snippet)
                }
            }
            if (sb.length + line.length <= MAX_FORMATTED_CHARS) {
                sb.append(line)
            }
        }
        return sb.toString()
    }

    private fun Element.firstChildText(tagName: String): String? {
        val list = getElementsByTagName(tagName)
        if (list.length == 0) return null
        return list.item(0)?.textContent
    }

    private fun stripTrailingSource(title: String, source: String?): String {
        if (source.isNullOrBlank()) return title
        val suffix = " - $source"
        return if (title.endsWith(suffix) && title.length > suffix.length) {
            title.removeSuffix(suffix).trim()
        } else {
            title
        }
    }

    private fun formatPubDate(raw: String, zone: ZoneId): String? = runCatching {
        val parsed = ZonedDateTime.parse(raw.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
        parsed.withZoneSameInstant(zone).format(LOCAL_DATE_FORMATTER)
    }.getOrNull() ?: raw.trim().takeIf { it.isNotEmpty() }

    private fun cleanSnippet(rawHtml: String, title: String, source: String?): String? {
        val noTags = HTML_TAG_REGEX.replace(rawHtml, " ")
        val decoded = decodeHtmlEntities(noTags)
        val collapsed = WHITESPACE_REGEX.replace(decoded, " ").trim()
        if (collapsed.isEmpty()) return null
        val normalizedTitle = WHITESPACE_REGEX.replace(title, " ").trim()
        val withoutTitle = if (collapsed.startsWith(normalizedTitle)) {
            collapsed.removePrefix(normalizedTitle).trim()
        } else {
            collapsed
        }
        val withoutSource = if (!source.isNullOrBlank() && withoutTitle == source) {
            ""
        } else {
            withoutTitle
        }
        return withoutSource.takeIf { it.length >= 8 }?.take(MAX_SNIPPET_CHARS)
    }

    private fun decodeHtmlEntities(input: String): String = input
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    companion object {
        val DEFAULT_BASE_URL: HttpUrl = "https://news.google.com/".toHttpUrl()
        private const val ACCEPT_RSS = "application/rss+xml, application/xml, text/xml"
        private const val DEFAULT_MAX_ITEMS = 6
        private const val MAX_SNIPPET_CHARS = 180
        private const val MAX_FORMATTED_CHARS = 2_000
        private val LOCAL_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SILENT_XML_ERROR_HANDLER = object : ErrorHandler {
            override fun warning(exception: SAXParseException) = Unit
            override fun error(exception: SAXParseException) = Unit
            override fun fatalError(exception: SAXParseException) = throw exception
        }
        private val HEADLINE_KEYWORDS = setOf(
            "頭條",
            "頭條新聞",
            "今日新聞",
            "今天新聞",
            "最新新聞",
            "熱門新聞",
            "新聞",
        )
    }
}
