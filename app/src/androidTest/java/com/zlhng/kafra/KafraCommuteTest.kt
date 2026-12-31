package com.zlhng.kafra

import android.content.ComponentName
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Plays silent local files, so no podcast is fetched. Run on a clean debug installation. */
@RunWith(AndroidJUnit4::class)
class KafraCommuteTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun silence(file: File, seconds: Int) {
        val size = 8000 * seconds
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + size)
            .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(8000).putShort(1).putShort(8)
            .put("data".toByteArray()).putInt(size)
        file.writeBytes(header.array() + ByteArray(size) { -128 })
    }

    @Test
    fun commutePlaysOfflineAndTheNextButtonSkips() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val vault = Vault.get(context)
        val feeds = vault.read(DISCOVER_FEEDS, initialFeeds)
        val listening = vault.read(LISTEN, Listening())
        val settings = vault.read(COMMUTE, Commute())
        val masked = vault.read("masked", false)
        assertTrue("Use a clean debug emulator", listening.queue.isEmpty() && !vault.read("lock", false))
        val now = System.currentTimeMillis()
        val stories = listOf("one", "two").mapIndexed { i, name ->
            Story("Sample $name", "https://audio.invalid/$name", "Sample show", PODCAST, now - i * 1000L, 600)
        }
        val source = Channel("https://feed.invalid/show", "Sample show", PODCAST)
        val cache = "discover.cache/" + source.url
        var controller: MediaController? = null
        try {
            stories.forEach { silence(audioFile(context, it), 120) }
            vault.put(DISCOVER_FEEDS, listOf(source))
            vault.put(cache, source.copy(stories = stories, refreshed = now))
            vault.put(COMMUTE, Commute(headlines = false, downloads = false))
            vault.put("masked", false)
            ActivityScenario.launch(MainActivity::class.java).use {
                ui.waitUntil(15_000) { ui.onAllNodesWithText("Discover").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("Discover").performClick()
                ui.waitUntil(10_000) { ui.onAllNodes(hasText("Start commute") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("Start commute").performClick()
                ui.waitUntil(15_000) { vault.read(LISTEN, Listening()).queue.size == 2 }
                assertEquals(stories.map { it.url }, vault.read(LISTEN, Listening()).queue.map { it.url })

                val token = SessionToken(context, ComponentName(context, KafraPlaybackService::class.java))
                val remote = MediaController.Builder(context, token).setApplicationLooper(context.mainLooper)
                    .buildAsync().get(15, TimeUnit.SECONDS)
                controller = remote
                fun <T> onMain(read: () -> T): T {
                    var value: T? = null
                    instrumentation.runOnMainSync { value = read() }
                    @Suppress("UNCHECKED_CAST") return value as T
                }
                ui.waitUntil(15_000) { onMain { remote.isPlaying } }
                onMain { remote.seekToNext() }
                ui.waitUntil(10_000) { vault.read(LISTEN, Listening()).queue.map { it.url } == listOf(stories[1].url) }
                assertEquals(listOf(stories[0].url), vault.read(LISTEN, Listening()).heard)
                ui.waitUntil(10_000) { onMain { remote.isPlaying && remote.currentMediaItem?.mediaId == stories[1].url } }

                // Headlines depend on the voice installed on the device. Playback must continue either way.
                vault.put(DISCOVER_FEEDS, listOf(source, Channel("https://news.invalid/rss", "Sample paper", "World")))
                vault.put("discover.cache/https://news.invalid/rss", Channel("https://news.invalid/rss", "Sample paper", "World",
                    listOf(Story("Sample headline", "https://news.invalid/1", "Sample paper", "World", now)), now))
                vault.put(COMMUTE, Commute(headlines = true, downloads = false))
                ui.waitForIdle()
                ui.onNodeWithText("Start commute").performScrollTo().performClick()
                ui.waitUntil(30_000) { ui.onAllNodes(hasText("Start commute") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                ui.waitUntil(15_000) { onMain { remote.isPlaying } }
                val spoken = vault.read(LISTEN, Listening()).queue.first().briefing
                println("Kafra commute headlines spoken: $spoken")
                if (!spoken) ui.onNodeWithText("Headlines could not be read aloud", substring = true).assertExists()
                onMain { remote.pause() }
            }
        } finally {
            controller?.let { instrumentation.runOnMainSync { it.release() } }
            stories.forEach { audioFile(context, it).delete() }
            vault.put(DISCOVER_FEEDS, feeds)
            vault.put(LISTEN, listening)
            vault.put(COMMUTE, settings)
            vault.put("masked", masked)
            vault.flush()
        }
    }
}
