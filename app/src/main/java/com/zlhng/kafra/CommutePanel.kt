package com.zlhng.kafra

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun CommutePanel(vault: Vault, feeds: List<Channel>, state: Listening, player: KafraPlaybackService?) {
    val settings = vault.observe(COMMUTE, Commute())
    val files = vault.observe(COMMUTE_FILES, CommuteFiles())
    var adjusting by remember { mutableStateOf(false) }
    val episodes = remember(feeds, state.queue, state.heard, state.speed, settings, files) {
        commuteQueue(feeds, state, commuteTarget(settings, state.speed), System.currentTimeMillis(), files.urls)
    }
    val preparing = player?.preparing == true
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Commute · ${settings.minutes} min")
                val ready = episodes.count { it.url in files.urls }
                Text(listOfNotNull("Headlines".takeIf { settings.headlines },
                    if (episodes.size == 1) "1 episode" else "${episodes.size} episodes",
                    "$ready downloaded".takeIf { settings.downloads }).joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ adjusting = true }) { Text("Adjust") }
        }
        Button({ player?.startCommute() }, Modifier.fillMaxWidth().height(56.dp), enabled = player != null && !preparing &&
            (episodes.isNotEmpty() || settings.headlines)) {
            Icon(Icons.Outlined.Headphones, null)
            Spacer(Modifier.width(8.dp))
            Text(if (preparing) "Preparing…" else "Start commute")
        }
        player?.notice?.takeIf { it.isNotEmpty() }?.let { Text(it, color = Coral, style = MaterialTheme.typography.bodySmall) }
    }
    if (adjusting) CommuteSheet(vault, settings, files) { adjusting = false }
}

@Composable
private fun CommuteSheet(vault: Vault, settings: Commute, files: CommuteFiles, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var requested by remember { mutableStateOf(false) }
    fun change(edit: (Commute) -> Commute) = vault.update(COMMUTE, Commute(), edit)
    Sheet("Commute", close) {
        Label("Drive time in minutes")
        ChoiceRow(listOf(15, 20, 30, 45, 60, 90).map { it.toString() }, settings.minutes.toString()) { pick ->
            change { it.copy(minutes = pick.toInt()) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Read headlines aloud first", Modifier.weight(1f))
            Switch(settings.headlines, { on -> change { it.copy(headlines = on) } })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Download episodes on Wi-Fi", Modifier.weight(1f))
            Switch(settings.downloads, { on ->
                change { it.copy(downloads = on) }
                scheduleCommute(context, on)
                if (!on) scope.launch { syncCommute(context.applicationContext, vault) }
            })
        }
        if (settings.downloads) {
            Text("${files.urls.size} episodes · " + "%.0f MB".format(Locale.ENGLISH, files.bytes / 1048576.0) +
                " on this phone. Kafra keeps enough for the way there and back, and removes finished episodes.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ downloadCommuteNow(context); requested = true }, Modifier.fillMaxWidth(), enabled = !requested) {
                Text(if (requested) "Downloads start on Wi-Fi" else "Download now")
            }
        }
        Text("Episodes that are not downloaded stream over mobile data. The last one may run past your arrival and resumes next time. Start before you drive, then use your car or headset controls to pause or skip.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
