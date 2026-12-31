package com.zlhng.kafra

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val feedDate = DateTimeFormatter.ofPattern("d MMM · HH:mm", Locale.ENGLISH).withZone(Malaysia)
private fun displayTime(time: Long) = if (time <= 0) "" else feedDate.format(Instant.ofEpochMilli(time))
private fun clockLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
}

@Composable
fun DiscoverScreen(vault: Vault) {
    val scope = rememberCoroutineScope()
    val feeds = observedFeeds(vault)
    val saved = vault.observe(DISCOVER_SAVED, emptyList<Story>())
    val listening = vault.observe(LISTEN, Listening())
    val ledger = vault.observe("ledger", Ledger())
    val hidden = LocalHidden.current
    var podcasts by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var newsFilter by rememberSaveable { mutableStateOf("All") }
    var showFilter by rememberSaveable { mutableStateOf("Latest") }
    var refreshing by remember { mutableStateOf(false) }
    val player = rememberPlayback()
    val sources = feeds.filter { (it.topic == PODCAST) == podcasts }
    val failures = sources.count { it.failed }
    val currentFilter = if (podcasts) showFilter else if (hidden && newsFilter == "Portfolio") "All" else newsFilter
    val savedUrls = remember(saved) { saved.map { it.url }.toSet() }
    val visible = remember(sources, currentFilter, ledger, listening.queue, saved, podcasts) {
        val rows = sources.flatMap { it.stories }
        when (currentFilter) {
            "Saved" -> saved.filter { (it.topic == PODCAST) == podcasts }
            "Portfolio" -> portfolioStories(distinctStories(rows),
                ledger.latest().flatMap { it.holdings }.filter { it.units != 0.0 }.map { it.symbol })
            "Queue" -> listening.queue
            "Latest", "All" -> distinctStories(rows)
            else -> if (podcasts) distinctStories(sources.filter { it.url == currentFilter }.flatMap { it.stories })
                    else distinctStories(rows.filter { it.topic == currentFilter })
        }
    }
    suspend fun update() {
        if (refreshing) return
        refreshing = true
        try { refreshFeeds(vault) } finally { refreshing = false }
    }
    LaunchedEffect(Unit) {
        if (feeds.any { System.currentTimeMillis() - it.refreshed > 30 * 60_000L }) update()
    }
    fun save(story: Story) {
        vault.update(DISCOVER_SAVED, emptyList<Story>()) { all ->
            if (all.any { it.url == story.url }) all.filterNot { it.url == story.url } else listOf(story) + all
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            PageTitle("Discover") {
                if (refreshing) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else IconButton(onClick = { scope.launch { update() } }) {
                    Icon(Icons.Outlined.Refresh, "Refresh feeds", tint = Gold)
                }
                IconButton(onClick = { editing = true }) {
                    Icon(if (podcasts) Icons.Outlined.Search else Icons.Outlined.RssFeed,
                        if (podcasts) "Find podcasts and manage shows" else "Manage news sources", tint = Gold)
                }
            }
        }
        item { CommutePanel(vault, feeds, listening, player) }
        item {
            Row(Modifier.fillMaxWidth()) {
                listOf("News", PODCAST).forEachIndexed { i, label ->
                    val active = (i == 1) == podcasts
                    val tint = if (active) Gold else Muted
                    Column(Modifier.weight(1f).clickable { podcasts = i == 1 }) {
                        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                            Icon(if (i == 0) Icons.Outlined.Newspaper else Icons.Outlined.Headphones,
                                null, tint = tint, modifier = Modifier.size(18.dp))
                            Text(label, style = MaterialTheme.typography.titleMedium, color = tint)
                        }
                        HorizontalDivider(thickness = if (active) 2.dp else 1.dp, color = if (active) Gold else LineTone)
                    }
                }
            }
        }
        if (listening.queue.isNotEmpty() && player != null) {
            item { PlaybackPanel(player, listening) { podcasts = true; showFilter = "Queue" } }
        }
        item {
            key(podcasts) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (podcasts) {
                        listOf("Latest", "Queue", "Saved").forEach { label ->
                            Tag(label, currentFilter == label) { showFilter = label }
                        }
                        sources.forEach { show ->
                            Tag(show.name, currentFilter == show.url) { showFilter = show.url }
                        }
                    } else {
                        val tabs = listOf("All", "Portfolio", "Saved") + newsTopics.filter { topic -> sources.any { it.topic == topic } }
                        tabs.filterNot { hidden && it == "Portfolio" }.forEach { label ->
                            Tag(label, label == currentFilter) { newsFilter = label }
                        }
                    }
                }
            }
        }
        if (failures > 0 && !refreshing) item {
            Text("Couldn’t refresh $failures " + (if (failures == 1) "source" else "sources") +
                ". Previously loaded items are still available.", style = MaterialTheme.typography.bodySmall, color = Coral)
        }
        if (visible.isEmpty()) item {
            Panel {
                val empty = when (currentFilter) {
                    "Portfolio" -> "No headlines match your latest holdings. Kafra checks for ticker symbols and company names on this device."
                    "Queue" -> "Add an episode to your queue with the + button."
                    "Saved" -> "Tap the bookmark on a story or episode to save it here."
                    else -> when {
                        refreshing -> "Fetching the latest " + if (podcasts) "episodes…" else "headlines…"
                        sources.isEmpty() -> "Subscribe to a feed to get started."
                        else -> "Nothing new here yet. Try refreshing or choose another source."
                    }
                }
                Text(empty, color = Muted, style = MaterialTheme.typography.bodyMedium)
                if (!refreshing) TextButton(onClick = { editing = true }) {
                    Text(if (podcasts) "Find a podcast" else "Manage sources")
                }
            }
        }
        itemsIndexed(visible, key = { _, story -> story.url }) { index, story ->
            val savedItem = story.url in savedUrls
            if (podcasts) {
                EpisodeRow(story, savedItem, player, listening, onSave = { save(story) })
            } else {
                ArticleRow(story, savedItem, index == 0, onSave = { save(story) })
            }
        }
        if (visible.isNotEmpty()) item {
            TextButton(onClick = { editing = true }) { Text(if (podcasts) "Find more shows" else "Manage sources") }
        }
    }
    if (editing) SubscriptionSheet(vault, sources, podcasts, onClose = { editing = false }) {
        if (podcasts) showFilter = "Latest" else newsFilter = "All"
    }
}

@Composable
private fun SaveButton(saved: Boolean, onSave: () -> Unit) {
    IconButton(onClick = onSave) {
        Icon(if (saved) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
            if (saved) "Remove bookmark" else "Save", tint = if (saved) Gold else Muted, modifier = Modifier.size(21.dp))
    }
}

@Composable
private fun ArticleRow(story: Story, saved: Boolean, lead: Boolean, onSave: () -> Unit) {
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clickable {
        runCatching { uri.openUri(requireNotNull(secureFeedUrl(story.url))) }.onFailure {
            Toast.makeText(context, "Couldn’t open this article.", Toast.LENGTH_SHORT).show()
        }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(story.publisher, color = Gold, style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(story.title, style = if (lead) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium)
                Text(listOf(story.topic, displayTime(story.published)).filter { it.isNotEmpty() }.joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            SaveButton(saved, onSave)
        }
        HorizontalDivider(Modifier.padding(top = 14.dp), color = LineTone)
    }
}

@Composable
private fun EpisodeRow(story: Story, saved: Boolean, player: KafraPlaybackService?, state: Listening, onSave: () -> Unit) {
    val queued = state.queue.any { it.url == story.url }
    val current = state.queue.firstOrNull()?.url == story.url
    val playing = current && player?.status?.playing == true
    val resume = state.positions[story.url] ?: 0
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { player?.play(story) }, enabled = player != null,
            modifier = Modifier.size(46.dp).background(if (current) Mint else Gold, CircleShape)) {
            Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                if (playing) "Pause" else "Play episode", tint = CanvasTone)
        }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(story.publisher, style = MaterialTheme.typography.labelLarge, color = Gold)
            Text(story.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val length = if (story.seconds > 0) clockLabel(story.seconds * 1000L) else ""
                val stamp = displayTime(story.published).substringBefore(" · ")
                val position = if (resume > 0) "Resume " + clockLabel(resume) else ""
                Text(listOf(stamp, length, position).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
                IconButton(enabled = player != null,
                    onClick = { if (queued) player?.remove(story) else player?.enqueue(story) }) {
                    Icon(if (queued) Icons.Outlined.RemoveCircleOutline else Icons.Outlined.Add,
                        if (queued) "Remove from queue" else "Add to queue", tint = if (queued) Gold else Muted)
                }
                if (!story.briefing) SaveButton(saved, onSave)
            }
        }
    }
    HorizontalDivider(color = LineTone)
}

@Composable
private fun PlaybackPanel(player: KafraPlaybackService, state: Listening, openQueue: () -> Unit) {
    val episode = state.queue.first()
    val status = player.status
    val duration = status.duration.takeIf { it > 0 } ?: (episode.seconds * 1000L)
    var drag by remember(episode.url) { mutableStateOf<Float?>(null) }
    var speeds by remember { mutableStateOf(false) }
    val current = drag?.toLong() ?: status.elapsed
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(episode.publisher, Modifier.weight(1f), color = Mint, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Queue · " + state.queue.size, color = Gold, modifier = Modifier.clickable(onClick = openQueue),
                style = MaterialTheme.typography.labelLarge)
        }
        Text(episode.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(clockLabel(current), color = Muted, style = MaterialTheme.typography.labelSmall)
            Slider(value = current.toFloat().coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
                onValueChange = { drag = it }, onValueChangeFinished = { drag?.let { player.seek(it.toLong()) }; drag = null },
                enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1L).toFloat(), modifier = Modifier.weight(1f))
            Text(clockLabel(duration), color = Muted, style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Box {
                TextButton(onClick = { speeds = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(state.speed.toString().removeSuffix(".0") + "×")
                }
                DropdownMenu(expanded = speeds, onDismissRequest = { speeds = false }) {
                    listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { rate ->
                        DropdownMenuItem(text = { Text(rate.toString().removeSuffix(".0") + "×") },
                            onClick = { player.speed(rate); speeds = false })
                    }
                }
            }
            IconButton(onClick = { player.seek(current - 10_000) }) { Icon(Icons.Outlined.Replay10, "Back 10 seconds") }
            FilledIconButton(onClick = player::togglePlayback) {
                Icon(if (status.playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    if (status.playing) "Pause" else "Play")
            }
            IconButton(onClick = { player.seek(current + 30_000) }) { Icon(Icons.Outlined.Forward30, "Forward 30 seconds") }
            IconButton(onClick = { if (state.queue.size == 1) player.remove(episode) else player.skip() }) {
                if (state.queue.size == 1) Icon(Icons.Outlined.Close, "Close player")
                else Icon(Icons.Outlined.SkipNext, "Next episode")
            }
        }
        if (status.failed) Text("Audio unavailable. Press play to retry.", color = Coral, style = MaterialTheme.typography.bodySmall)
        else if (status.buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun SubscriptionSheet(vault: Vault, sources: List<Channel>, podcasts: Boolean, onClose: () -> Unit, onChange: () -> Unit) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var topic by remember { mutableStateOf(if (podcasts) PODCAST else "Other") }
    var message by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(emptyList<Channel>()) }
    val address = secureFeedUrl(input)
    val search = podcasts && address == null && !input.contains("://")

    fun execute(source: Channel?) {
        working = true
        message = ""
        scope.launch {
            try {
                if (source == null) {
                    results = searchPodcasts(input)
                    if (results.isEmpty()) message = "No matching shows with HTTPS feeds."
                } else {
                    followChannel(vault, source)
                    input = ""
                    results = emptyList()
                    onChange()
                    message = "Subscription added."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = if (source == null) "Search unavailable. Try again later."
                    else "Couldn’t load this feed. Check its address and HTTPS links."
            } finally {
                working = false
            }
        }
    }
    Sheet(if (podcasts) "Find podcasts" else "News sources", onClose) {
        Field(input, { if (!working) { input = it; message = ""; results = emptyList() } },
            if (podcasts) "Show name or HTTPS feed" else "HTTPS feed URL")
        if (podcasts) {
            Text("Show searches use the Apple Podcasts directory. You can also paste an RSS feed.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                newsTopics.forEach { value -> Tag(value, topic == value) { topic = value } }
            }
        }
        val duplicate = sources.any { it.url == address }
        Button(onClick = { execute(address?.let { Channel(it, "", topic) }) },
            enabled = !working && !duplicate && (address != null || search && input.isNotBlank())) {
            Text(when { duplicate -> "Subscribed"; search -> "Search"; else -> "Subscribe" })
        }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, color = Muted)
        if (results.isNotEmpty()) Label("Results")
        results.forEach { result ->
            val subscribed = sources.any { it.url == result.url }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(result.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { execute(result) }, enabled = !working && !subscribed) {
                    Text(if (subscribed) "Added" else "Subscribe")
                }
            }
        }
        Label("Following")
        sources.forEach { source ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(source.name, fontWeight = FontWeight.Medium)
                    val refreshed = displayTime(source.refreshed)
                    val details = listOf(source.topic, refreshed, if (source.failed) "Refresh failed" else "")
                    Text(details.filter { it.isNotEmpty() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = if (source.failed) Coral else Muted)
                }
                IconButton(onClick = { unfollow(vault, source); onChange() }) {
                    Icon(Icons.Outlined.RemoveCircleOutline, "Unsubscribe from " + source.name, tint = Muted)
                }
            }
        }
        val defaults = initialFeeds.filter { initial ->
            (initial.topic == PODCAST) == podcasts && sources.none { it.url == initial.url }
        }
        if (defaults.isNotEmpty()) {
            Label("Suggestions")
            defaults.forEach { source ->
                TextButton(onClick = { execute(source) }, enabled = !working) { Text("+ " + source.name) }
            }
        }
    }
}
