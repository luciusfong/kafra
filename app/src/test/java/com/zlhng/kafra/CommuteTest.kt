package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test

class CommuteTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private fun episode(name: String, minutes: Int, hoursAgo: Int = 1) =
        Story(name, "https://audio.example/$name", "Show", PODCAST, now - hoursAgo * hour, minutes * 60)
    private fun show(name: String, vararg stories: Story) = Channel("https://feed.example/$name", name, PODCAST, stories.toList())
    private fun List<Story>.names() = map { it.title }

    @Test fun newestOfEachShowComesBeforeOlderEpisodes() {
        val shows = listOf(show("a", episode("a1", 10, 2), episode("a2", 5, 30)), show("b", episode("b1", 12, 5)))
        assertEquals(listOf("a1", "b1", "a2"), commuteQueue(shows, Listening(), 30 * 60, now).names())
        assertEquals(listOf("b1", "a1", "a2"),
            commuteQueue(shows, Listening(), 30 * 60, now, setOf("https://audio.example/b1")).names())
    }

    @Test fun shortestSpareEpisodeFillsTheGap() {
        val shows = listOf(show("a", episode("a1", 10)), show("b", episode("long", 90, 2)), show("c", episode("mid", 40, 3)))
        assertEquals(listOf("a1", "mid"), commuteQueue(shows, Listening(), 30 * 60, now).names())
        assertEquals(listOf("a1"), commuteQueue(shows, Listening(), 11 * 60, now).names())
        assertTrue(commuteQueue(emptyList(), Listening(), 30 * 60, now).isEmpty())
    }

    @Test fun startedAndChosenEpisodesStayWhileOldSuggestionsAreReplaced() {
        val started = episode("started", 20)
        val stale = episode("stale", 20)
        val chosen = episode("chosen", 5)
        val headlines = Story("Your headlines", "kafra:headlines/1", "Kafra", PODCAST)
        val state = Listening(listOf(headlines, started, stale, chosen), mapOf(started.url to 600_000L),
            auto = listOf(started.url, stale.url))
        assertTrue(headlines.briefing)
        assertEquals(600, state.remaining(started))
        assertEquals(1500, state.remaining(chosen.copy(seconds = 0)))
        val fresh = episode("fresh", 15)
        val queue = commuteQueue(listOf(show("a", fresh)), state, 30 * 60, now)
        assertEquals(listOf("started", "chosen", "fresh"), queue.names())
        assertEquals(listOf(fresh.url), state.commute(queue).auto)
    }

    @Test fun heardAndOldEpisodesAreNotOffered() {
        val one = episode("one", 10)
        val state = Listening(listOf(one)).finished(one.url)
        assertEquals(listOf(one.url), state.heard)
        assertTrue(state.queue.isEmpty())
        assertTrue(commuteQueue(listOf(show("a", one, episode("old", 10, 24 * 15))), state, 1800, now).isEmpty())
        assertTrue(Listening().finished("kafra:headlines/1").heard.isEmpty())
        assertEquals(300, (1..400).fold(Listening()) { s, i -> s.finished("https://audio.example/$i") }.heard.size)
        assertEquals(state, json.decodeFromString<Listening>(json.encodeToString(state)))
    }

    @Test fun targetAllowsForSpeedAndHeadlines() {
        assertEquals(1800, commuteTarget(Commute(), 1f))
        assertEquals(2610, commuteTarget(Commute(), 1.5f, 60))
        assertEquals(0, commuteTarget(Commute(minutes = 1), 1f, 90))
    }

    @Test fun scriptUsesRecentStoriesAndStaysWithinTheVoiceLimit() {
        fun news(title: String, topic: String, hoursAgo: Int) =
            Story(title, "https://news.example/" + title.hashCode(), "Paper", topic, now - hoursAgo * hour)
        val channel = Channel("https://news.example/rss", "Paper", "World", listOf(news("World story", "World", 1),
            news("Local story.", "Malaysia", 5), news("Last week", "World", 100)))
        val stories = commuteStories(listOf(channel, show("a", episode("a1", 10))), now)
        assertEquals(listOf("Local story.", "World story"), stories.names())
        assertEquals("Good morning. Here are your headlines. From Paper. Local story. From Paper. World story.",
            headlineScript(stories, 7))
        assertEquals("", headlineScript(emptyList(), 7))
        assertEquals(0, spokenSeconds(""))
        val long = (1..8).map { news("$it " + "word ".repeat(150), "World", 1) }
        assertTrue(headlineScript(long, 19).length <= 3801)
    }
}
