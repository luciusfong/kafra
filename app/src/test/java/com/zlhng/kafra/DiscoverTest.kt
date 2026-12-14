package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DiscoverTest {
    private val news = Channel("https://paper.example/news", "", "Malaysia")
    private val podcast = Channel("https://audio.example/feed", "", PODCAST)

    @Test fun rssExtractsPublisherAndRemovesTrackingDuplicates() {
        val source = parseFeed("""
            <rss version="2.0"><channel><title>My news</title>
                <item><title>Bank &amp; market - Tribune</title>
                    <link>https://paper.example/article?utm_source=rss&amp;story=19</link>
                    <pubDate>Mon, 14 Dec 2026 05:44:38 GMT</pubDate>
                    <source>Tribune</source></item>
                <item><title>Older headline</title>
                    <link>https://paper.example/article?story=19</link></item>
                <item><title>Bank &amp; market</title><link>https://elsewhere.example/article</link></item>
                <item><title>Bad scheme</title><link>javascript:invalid()</link></item>
            </channel></rss>
        """.trimIndent(), news)
        assertEquals("My news", source.name)
        assertEquals(3, source.stories.size)
        val lead = distinctStories(source.stories).single()
        assertEquals("Bank & market", lead.title)
        assertEquals("Tribune", lead.publisher)
        assertEquals(Instant.parse("2026-12-14T05:44:38Z").toEpochMilli(), lead.published)
    }

    @Test fun supportsAtomMetadataAndIgnoresUnrelatedResourceLinks() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom"><title>Bulletin</title><entry>
            <title><![CDATA[Today's update]]></title><link rel="alternate" href="https://paper.example/today"/>
            <link rel="self" href="https://paper.example/metadata"/>
            <updated>2026-11-01T01:00:00Z</updated></entry></feed>"""
        val item = parseFeed(xml, news).stories.single()
        assertEquals("Bulletin", item.publisher)
        assertEquals("Today's update", item.title)
        assertEquals("https://paper.example/today", item.url)
        assertTrue(item.published > 0)
    }

    @Test fun readsSecureBbcEnclosureAndDuration() {
        val xml = """<rss xmlns:bbc="http://bbc.co.uk/2009/01/ppgRss" xmlns:itunes="urn:itunes">
            <channel><title>Radio</title>
                <item><title>Episode 2</title><itunes:duration>1:02:03</itunes:duration>
                    <link>https://audio.example/story</link>
                    <enclosure type="audio/mpeg" url="http://audio.example/unsafe.mp3"/>
                    <bbc:enclosureSecure type="audio/mpeg" url="https://audio.example/episode.mp3"/>
                </item>
                <item><title>Episode 1</title><enclosure type="audio/mpeg" url="https://audio.example/one.mp3"/>
                    <itunes:duration>1724</itunes:duration></item>
            </channel></rss>"""
        val shows = parseFeed(xml, podcast).stories
        assertEquals(listOf(3723, 1724), shows.map { it.seconds })
        assertEquals("https://audio.example/episode.mp3", shows.first().url)
        assertEquals("Radio", shows.first().publisher)
    }

    @Test fun disallowsXmlEntitiesCredentialsAndUnsupportedFeeds() {
        val dtd = """<!DOCTYPE foo [<!ENTITY payload SYSTEM "file:///untrusted">]><rss/>"""
        assertThrows(IllegalArgumentException::class.java) { parseFeed(dtd, news) }
        assertThrows(IllegalArgumentException::class.java) { parseFeed("<html/>", news) }
        assertNull(secureFeedUrl("https://user:pw@audio.example/show"))
        assertNull(secureFeedUrl("file:///audio.mp3"))
        assertNull(secureFeedUrl("http://audio.example"))
    }

    @Test fun searchFiltersMissingInsecureAndDuplicateFeeds() {
        val directory = """{"results":[
            {"collectionName":"No RSS"},
            {"collectionName":"Live news","feedUrl":"https://audio.example/a"},
            {"trackName":"Insecure","feedUrl":"http://audio.example/b"},
            {"trackName":"Repeat","feedUrl":"https://audio.example/a"}
        ]}"""
        assertEquals(listOf(Channel("https://audio.example/a", "Live news", PODCAST)), podcastResults(directory))
    }

    @Test fun holdingsMatchCompanyNamesTickersAndMalaysiaExchangeCodesOnDevice() {
        val stories = listOf("Apple China sales", "CIMB expands", "NVDA jumps", "NVDAAA unrelated",
            "Pineapple harvest", "Annual earnings").map { Story(it, "https://paper.example", "Daily", "Markets") }
        assertEquals(stories.take(3), portfolioStories(stories, listOf("US.AAPL", "1023.KL", "NVDA")))
        assertTrue(portfolioStories(stories, emptyList()).isEmpty())
    }

    @Test fun briefingBlendsMarketsMalaysiaWorldAndExcludesAudio() {
        val channels = listOf("Technology", PODCAST, "Markets", "Malaysia", "World").mapIndexed { i, topic ->
            news.copy(stories = listOf(Story(topic, "https://paper.example/$i", "Source", topic, 99L - i)), topic = topic)
        }
        assertEquals(listOf("Markets", "Malaysia", "World", "Technology"), briefingNews(channels).map { it.first })
    }

    @Test fun queueMaintainsOrderAndClearsOnlyCompletedResumePositions() {
        fun episode(number: Int) = Story("Episode $number", "https://audio.example/$number", "Radio", PODCAST)
        val a = episode(1)
        val b = episode(2)
        val c = episode(3)
        val state = Listening(speed = 1.5f).append(a).append(b).append(c).append(b)
            .record(a.url, 48_000).record(c.url, 23_000)
        assertEquals(listOf(a, b, c), state.queue)
        val interrupted = state.playNow(c)
        assertEquals(listOf(c, b), interrupted.queue)
        assertEquals(23_000L, interrupted.positions[c.url])
        val advanced = interrupted.finished(c.url)
        assertEquals(listOf(b), advanced.queue)
        assertEquals(mapOf(a.url to 48_000L), advanced.positions)
        val restored = json.decodeFromString<Listening>(json.encodeToString(advanced))
        assertEquals(advanced, restored)
    }
}
