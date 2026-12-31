package com.zlhng.kafra

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal const val PODCAST = "Podcasts"
internal val newsTopics = listOf("Malaysia", "World", "Markets", "Business", "Technology", "Other")
internal const val DISCOVER_FEEDS = "discover.preferences"
internal const val DISCOVER_SAVED = "library"
private val Channel.cacheKey get() = "discover.cache/" + url

@Serializable
internal data class Channel(
    val url: String,
    val name: String,
    val topic: String,
    val stories: List<Story> = emptyList(),
    val refreshed: Long = 0,
    val failed: Boolean = false
)

@Serializable
internal data class Story(
    val title: String,
    val url: String,
    val publisher: String,
    val topic: String,
    val published: Long = 0,
    val seconds: Int = 0
)

internal val initialFeeds = listOf(
    Channel("https://news.google.com/rss?hl=en-MY&gl=MY&ceid=MY:en", "Google News", "Malaysia"),
    Channel("https://feeds.bbci.co.uk/news/world/rss.xml", "BBC News", "World"),
    Channel("https://feeds.content.dowjones.io/public/rss/RSSMarketsMain", "The Wall Street Journal", "Markets"),
    Channel("https://feeds.bbci.co.uk/news/business/rss.xml", "BBC Business", "Business"),
    Channel("https://feeds.bbci.co.uk/news/technology/rss.xml", "BBC Technology", "Technology"),
    Channel("https://podcasts.files.bbci.co.uk/p02nq0gn.rss", "Global News Podcast", PODCAST),
    Channel("https://feeds.npr.org/510289/podcast.xml", "Planet Money", PODCAST)
)

internal fun secureFeedUrl(raw: String): String? {
    if (raw.length > 4096) return null
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return url.newBuilder().fragment(null).build().toString()
}

private fun parsePublication(raw: String): Long = runCatching {
    ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
}.getOrElse { runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L) }

private fun parseDuration(raw: String): Int {
    val parts = raw.split(':')
    if (parts.size > 3) return 0
    return parts.fold(0) { total, segment ->
        val component = segment.toIntOrNull()?.takeIf { it in 0..604800 } ?: return 0
        (total * 60 + component).takeIf { it in 0..604800 } ?: return 0
    }
}

private val spaces = Regex("\\s+")

/** Only consume item metadata. Do not render remote HTML or load artwork/tracking pixels. */
internal fun parseFeed(xml: String, source: Channel): Channel {
    require("<!DOCTYPE" !in xml && "<!ENTITY" !in xml && '\u0000' !in xml)
    val reader = XmlPullParserFactory.newInstance().newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        if (getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        }
        setInput(StringReader(xml.removePrefix("\uFEFF")))
    }
    val stories = mutableListOf<Story>()
    val podcast = source.topic == PODCAST
    var name = source.name
    var depth = 0
    var title = ""
    var publisher = ""
    var link = ""
    var audio = ""
    var time = 0L
    var duration = 0
    val value = StringBuilder()
    while (stories.size < (if (podcast) 30 else 60)) {
        when (reader.next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.START_TAG -> {
                require(reader.depth <= 48)
                val tag = reader.name
                if (depth == 0 && (tag == "item" || tag == "entry")) {
                    depth = reader.depth
                    title = ""
                    publisher = ""
                    link = ""
                    audio = ""
                    time = 0L
                    duration = 0
                }
                if (depth == 0 || reader.depth == depth + 1) value.clear()
                if (depth != 0 && reader.depth == depth + 1) {
                    val href = reader.getAttributeValue(null, "href").orEmpty()
                    val rel = reader.getAttributeValue(null, "rel").orEmpty()
                    when {
                        tag == "enclosure" || tag == "enclosureSecure" || (tag == "link" && rel == "enclosure") -> {
                            val type = reader.getAttributeValue(null, "type").orEmpty()
                            val address = reader.getAttributeValue(null, "url") ?: href
                            if (!type.startsWith("image/")) {
                                secureFeedUrl(address)?.let { audio = it }
                            }
                        }
                        tag == "link" && (rel == "alternate" || rel.isEmpty()) ->
                            secureFeedUrl(href)?.let { link = it }
                    }
                }
            }
            XmlPullParser.TEXT -> if (value.length < 4096) value.append(reader.text.take(4096 - value.length))
            XmlPullParser.END_TAG -> {
                val tag = reader.name
                val text = value.toString().trim()
                when {
                    depth == 0 && tag == "title" && reader.depth <= 3 && name.isBlank() -> name = text.take(100)
                    depth > 0 && reader.depth == depth + 1 -> when (tag) {
                        "title" -> title = text.replace(spaces, " ").take(420)
                        "source" -> publisher = text.take(100)
                        "link" -> secureFeedUrl(text)?.let { link = it }
                        "duration" -> duration = parseDuration(text)
                        "pubDate", "published", "date" -> time = parsePublication(text)
                        "updated" -> if (time == 0L) time = parsePublication(text)
                    }
                    depth > 0 && reader.depth == depth -> {
                        val url = if (podcast) audio else link
                        val origin = publisher.ifEmpty { name }.ifEmpty { source.url.toHttpUrl().host }
                        val headline = title.removeSuffix(" - $origin").trim()
                        if (url.isNotEmpty() && headline.isNotEmpty()) {
                            stories += Story(headline, url, origin, source.topic, time, duration)
                        }
                        depth = 0
                    }
                }
            }
        }
    }
    require(stories.isNotEmpty()) { "No supported stories or audio links" }
    return source.copy(name = name.ifBlank { source.url.toHttpUrl().host }, stories = stories,
        refreshed = System.currentTimeMillis(), failed = false)
}

private fun articleKey(url: String): String {
    val uri = url.toHttpUrlOrNull() ?: return url
    val clean = uri.newBuilder().fragment(null)
    for (key in uri.queryParameterNames) {
        if (key.startsWith("utm_") || key in setOf("at_medium", "at_campaign", "fbclid", "gclid")) {
            clean.removeAllQueryParameters(key)
        }
    }
    return clean.build().toString()
}

internal fun distinctStories(stories: List<Story>): List<Story> {
    val titles = mutableSetOf<String>()
    val urls = mutableSetOf<String>()
    return stories.sortedByDescending { it.published }.filter {
        urls.add(articleKey(it.url)) && (it.topic == PODCAST || titles.add(it.title.trim().lowercase()))
    }
}

internal fun briefingNews(channels: List<Channel>): List<Pair<String, String>> {
    val all = distinctStories(channels.filter { it.topic != PODCAST }.flatMap { it.stories })
    val lead = listOf("Markets", "Malaysia", "World").mapNotNull { topic -> all.firstOrNull { it.topic == topic } }
    return (lead + all).distinctBy { it.url }.map { it.title to it.url }
}

fun latestHeadlines(vault: Vault): List<Pair<String, String>> =
    briefingNews(vault.read(DISCOVER_FEEDS, initialFeeds).filterNot { it.topic == PODCAST }
        .map { vault.read(it.cacheKey, it) })

internal fun cachedFeeds(vault: Vault): List<Channel> =
    vault.read(DISCOVER_FEEDS, initialFeeds).map { vault.read(it.cacheKey, it) }

@Composable
internal fun observedFeeds(vault: Vault): List<Channel> {
    val sources = vault.observe(DISCOVER_FEEDS, initialFeeds)
    return sources.map { source -> vault.observe(source.cacheKey, source) }
}

@Composable
fun todayHeadlines(vault: Vault): List<Pair<String, String>> {
    val channels = observedFeeds(vault)
    return remember(channels) { briefingNews(channels) }
}

// Match aliases on-device. The network layer receives only feed URLs and explicit podcast searches.
private val companyNames = mapOf(
    "AAPL" to "Apple", "AMZN" to "Amazon", "NVDA" to "Nvidia", "TSLA" to "Tesla", "MSFT" to "Microsoft",
    "META" to "Meta", "GOOG" to "Google", "GOOGL" to "Google", "NFLX" to "Netflix", "AVGO" to "Broadcom",
    "TSM" to "TSMC", "INTC" to "Intel", "BABA" to "Alibaba", "BRK.B" to "Berkshire Hathaway",
    "1155" to "Maybank", "1023" to "CIMB", "1295" to "Public Bank", "5347" to "Tenaga Nasional",
    "5225" to "IHH Healthcare", "5183" to "Petronas Chemicals", "1818" to "Bursa Malaysia"
)

internal fun portfolioStories(stories: List<Story>, symbols: List<String>): List<Story> {
    val keywords = symbols.map {
        it.trim().uppercase().removePrefix("US.").removePrefix("MY.").removeSuffix(".KL")
    }.filter { it.isNotBlank() && it.length <= 40 }.distinct().map { symbol ->
        val alias = companyNames[symbol]
        val options = mutableListOf(if (symbol.length <= 2) "\\$" + Regex.escape(symbol) else Regex.escape(symbol))
        if (alias != null) options.add("(?i:" + Regex.escape(alias) + ")")
        Regex("(?<![\\p{L}\\p{N}])(" + options.joinToString("|") + ")(?![\\p{L}\\p{N}])")
    }
    return stories.filter { news -> keywords.any { it.containsMatchIn(news.title) } }
}

private val feedRefresh = Mutex()
private val downloadSlots = Semaphore(3)
internal val feedHttp by lazy { http.newBuilder().followSslRedirects(false).build() }

private suspend fun downloadContent(url: String, limit: Long): String = downloadSlots.withPermit {
    val request = Request.Builder().url(requireNotNull(secureFeedUrl(url))).get().build()
    feedHttp.newCall(request).execute().use { response ->
        check(response.isSuccessful)
        val body = checkNotNull(response.body)
        require(body.contentLength() <= limit)
        require(!body.source().request(limit + 1))
        body.string()
    }
}

private suspend fun fetchChannel(source: Channel) =
    parseFeed(downloadContent(source.url, 8L * 1024 * 1024), source)

suspend fun refreshFeeds(vault: Vault) = withContext(Dispatchers.IO) {
    feedRefresh.withLock {
        val sources = vault.read(DISCOVER_FEEDS, initialFeeds)
        supervisorScope {
            sources.map { source ->
                async {
                    val channel = try {
                        fetchChannel(source)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        vault.read(source.cacheKey, source).copy(failed = true)
                    }
                    vault.put(source.cacheKey, channel)
                }
            }.awaitAll()
        }
        Unit
    }
}

internal suspend fun followChannel(vault: Vault, source: Channel) = withContext(Dispatchers.IO) {
    val channel = fetchChannel(source)
    vault.put(channel.cacheKey, channel)
    val subscription = channel.copy(stories = emptyList(), refreshed = 0)
    vault.update(DISCOVER_FEEDS, initialFeeds) { current -> (current + subscription).distinctBy { it.url } }
}

internal fun unfollow(vault: Vault, source: Channel) {
    vault.update(DISCOVER_FEEDS, initialFeeds) { current -> current.filterNot { it.url == source.url } }
    vault.put(source.cacheKey, source.copy(stories = emptyList(), refreshed = 0, failed = false))
}

internal fun podcastResults(raw: String): List<Channel> {
    val results = JSONObject(raw).getJSONArray("results")
    return (0 until results.length()).mapNotNull { i ->
        val item = results.optJSONObject(i) ?: return@mapNotNull null
        val address = secureFeedUrl(item.optString("feedUrl")) ?: return@mapNotNull null
        val name = item.optString("collectionName").ifBlank { item.optString("trackName") }
        if (name.isBlank()) null else Channel(address, name.take(100), PODCAST)
    }.distinctBy { it.url }
}

internal suspend fun searchPodcasts(term: String): List<Channel> = withContext(Dispatchers.IO) {
    val endpoint = "https://itunes.apple.com/search?media=podcast&entity=podcast&limit=12&country=MY"
        .toHttpUrl().newBuilder().addQueryParameter("term", term.trim()).build()
    podcastResults(downloadContent(endpoint.toString(), 512 * 1024L))
}
