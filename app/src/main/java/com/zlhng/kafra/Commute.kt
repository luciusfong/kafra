package com.zlhng.kafra

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val COMMUTE = "discover.commute"
internal const val COMMUTE_FILES = "commute.files"
private const val BRIEFING = "kafra:headlines/"
private const val DAY = 24 * 60 * 60_000L
private const val EPISODE_LIMIT = 250L * 1024 * 1024
private const val STORAGE_LIMIT = 700L * 1024 * 1024

@Serializable
internal data class Commute(val minutes: Int = 30, val headlines: Boolean = true, val downloads: Boolean = true)

@Serializable
internal data class CommuteFiles(val urls: Set<String> = emptySet(), val bytes: Long = 0, val updated: Long = 0)

/** Spoken headlines live in a local file and never in a feed. */
internal val Story.briefing: Boolean get() = url.startsWith(BRIEFING)

// Feeds do not always publish a length. Assume a typical episode.
internal fun Listening.remaining(story: Story): Int =
    ((if (story.seconds > 0) story.seconds else 1500) - (positions[story.url] ?: 0L) / 1000).toInt().coerceAtLeast(0)

/** Started or hand-picked episodes stay. Untouched suggestions from an earlier commute are replaced. */
internal fun Listening.kept(): List<Story> = queue.filterNot {
    it.briefing || (it.url in auto && (positions[it.url] ?: 0L) <= 0L)
}

/**
 * Newest unheard episode of each show first, then older ones, as long as they fit in [target] seconds.
 * If a gap is left, the shortest remaining episode fills it so the drive does not end in silence.
 */
internal fun commuteQueue(
    shows: List<Channel>, state: Listening, target: Int, now: Long, local: Set<String> = emptySet()
): List<Story> {
    val queue = state.kept().toMutableList()
    val skip = queue.map { it.url }.toSet() + state.heard
    var total = queue.sumOf { state.remaining(it) }
    val options = shows.filter { it.topic == PODCAST }.flatMap { show ->
        distinctStories(show.stories).filter { it.url !in skip && (it.published <= 0 || now - it.published <= 14 * DAY) }
            .take(3).withIndex()
    }.sortedWith(compareBy({ it.index }, { it.value.url !in local }, { -it.value.published }))
        .map { it.value }.distinctBy { it.url }
    val spare = mutableListOf<Story>()
    for (story in options) {
        val length = state.remaining(story)
        if (total + length <= target) { queue += story; total += length } else spare += story
    }
    if (target - total > 120) spare.minByOrNull { state.remaining(it) }?.let { queue += it }
    return queue
}

internal fun Listening.commute(items: List<Story>): Listening {
    val chosen = kept().map { it.url }.toSet()
    return copy(queue = items, auto = items.map { it.url }.filterNot { it in chosen })
}

internal fun commuteTarget(settings: Commute, speed: Float, spoken: Int = 0): Int =
    ((settings.minutes * 60 - spoken) * speed).toInt().coerceAtLeast(0)

internal fun commuteStories(channels: List<Channel>, now: Long): List<Story> {
    val recent = distinctStories(channels.filter { it.topic != PODCAST }.flatMap { it.stories })
        .filter { it.published <= 0 || now - it.published <= DAY }
    val lead = listOf("Malaysia", "World", "Markets", "Business", "Technology").mapNotNull { topic ->
        recent.firstOrNull { it.topic == topic }
    }
    return (lead + recent).distinctBy { it.url }.take(8)
}

internal fun headlineScript(stories: List<Story>, hour: Int): String {
    if (stories.isEmpty()) return ""
    val greeting = if (hour < 12) "Good morning." else if (hour < 18) "Good afternoon." else "Good evening."
    return (listOf("$greeting Here are your headlines.") + stories.map { "From ${it.publisher}. ${it.title.trimEnd('.')}." })
        .fold("") { text, line -> if (text.length + line.length > 3800) text else "$text $line".trim() }
}

internal fun spokenSeconds(script: String): Int =
    if (script.isBlank()) 0 else (script.split(' ').size * 60 / 155).coerceAtLeast(1)

private fun folder(context: Context) = File(context.noBackupFilesDir, "commute").apply { mkdirs() }

internal fun audioFile(context: Context, story: Story): File {
    if (story.briefing) return File(folder(context), "headlines-" + story.url.removePrefix(BRIEFING).filter(Char::isDigit) + ".wav")
    val name = MessageDigest.getInstance("SHA-256").digest(story.url.toByteArray()).joinToString("") { "%02x".format(Locale.ROOT, it) }
    return File(folder(context), "$name.audio")
}

/** Returns null when the phone has no English voice or speech takes too long. */
internal suspend fun speakHeadlines(context: Context, script: String, now: Long): Story? {
    if (script.isBlank()) return null
    val story = Story("Your headlines", BRIEFING + now, "Kafra", PODCAST, now, spokenSeconds(script))
    withContext(Dispatchers.IO) {
        folder(context).listFiles { file -> file.name.startsWith("headlines-") }?.forEach { it.delete() }
    }
    val file = audioFile(context, story)
    val spoken = withContext(Dispatchers.Main) {
        val ready = CompletableDeferred<Int>()
        val done = CompletableDeferred<Boolean>()
        val voice = TextToSpeech(context.applicationContext) { ready.complete(it) }
        try {
            withTimeoutOrNull(15_000) {
                if (ready.await() != TextToSpeech.SUCCESS || voice.setLanguage(Locale.ENGLISH) < 0) return@withTimeoutOrNull false
                voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) { done.complete(true) }
                    @Deprecated("Required by the platform class")
                    override fun onError(id: String?) { done.complete(false) }
                    override fun onError(id: String?, code: Int) { done.complete(false) }
                })
                voice.synthesizeToFile(script, Bundle(), file, "headlines") == TextToSpeech.SUCCESS && done.await()
            } ?: false
        } finally { voice.shutdown() }
    }
    return if (spoken && file.length() > 44) story else { file.delete(); null }
}

private val downloads = Mutex()

private suspend fun download(story: Story, target: File) {
    val address = requireNotNull(secureFeedUrl(story.url))
    val part = File(target.path + ".part")
    try {
        feedHttp.newCall(Request.Builder().url(address).build()).execute().use { response ->
            check(response.isSuccessful)
            val body = checkNotNull(response.body)
            require(body.contentLength() <= EPISODE_LIMIT && body.contentType()?.type != "text")
            var size = 0L
            part.outputStream().use { out ->
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    require(size <= EPISODE_LIMIT)
                    out.write(buffer, 0, count)
                }
            }
            require(size > 0 && (body.contentLength() < 0 || size == body.contentLength()))
        }
        check(part.renameTo(target))
    } finally { part.delete() }
}

/** Keeps enough audio for the way there and back, and removes episodes that are no longer needed. */
internal suspend fun syncCommute(context: Context, vault: Vault): Boolean = withContext(Dispatchers.IO) {
    downloads.withLock {
        val settings = vault.read(COMMUTE, Commute())
        val state = vault.read(LISTEN, Listening())
        val wanted = if (!settings.downloads) emptyList() else commuteQueue(cachedFeeds(vault), state,
            commuteTarget(settings, state.speed) * 2, System.currentTimeMillis())
        val current = state.queue.firstOrNull()?.let { audioFile(context, it).name }
        val names = wanted.map { audioFile(context, it).name }.toSet() + setOfNotNull(current)
        folder(context).listFiles().orEmpty().filter { !it.name.startsWith("headlines-") && it.name !in names }.forEach { it.delete() }
        fun used() = folder(context).listFiles().orEmpty().sumOf { it.length() }
        var complete = true
        for (story in wanted) {
            val file = audioFile(context, story)
            if (file.exists()) continue
            if (used() > STORAGE_LIMIT) break
            try { download(story, file) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { complete = false }
            vault.put(COMMUTE_FILES, CommuteFiles(localUrls(context, wanted), used(), System.currentTimeMillis()))
        }
        vault.put(COMMUTE_FILES, CommuteFiles(localUrls(context, wanted), used(), System.currentTimeMillis()))
        complete
    }
}

private fun localUrls(context: Context, stories: List<Story>) =
    stories.filter { audioFile(context, it).exists() }.map { it.url }.toSet()

private val wifi = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresStorageNotLow(true).build()

internal fun scheduleCommute(context: Context, enabled: Boolean) {
    val work = WorkManager.getInstance(context)
    if (enabled) work.enqueueUniquePeriodicWork("commute-audio", ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<CommuteDownloads>(6, TimeUnit.HOURS).setConstraints(wifi).build())
    else {
        work.cancelUniqueWork("commute-audio")
        work.cancelUniqueWork("commute-audio-now")
    }
}

internal fun downloadCommuteNow(context: Context) {
    WorkManager.getInstance(context).enqueueUniqueWork("commute-audio-now", ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<CommuteDownloads>().setConstraints(wifi).build())
}

class CommuteDownloads(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val vault = withContext(Dispatchers.IO) { Vault.get(applicationContext) }
        if (vault.read(COMMUTE, Commute()).downloads) refreshFeeds(vault)
        val complete = syncCommute(applicationContext, vault)
        return if (complete || runAttemptCount >= 2) Result.success() else Result.retry()
    }
}
