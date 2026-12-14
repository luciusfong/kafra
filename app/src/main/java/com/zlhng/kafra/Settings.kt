package com.zlhng.kafra

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

@Composable
fun SettingsSheet(vault: Vault, verify: (() -> Unit) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val biometric = vault.observe("lock",false)
    val supported = BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
        BiometricManager.BIOMETRIC_SUCCESS
    var status by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var restore by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    fun process(uri: Uri?, importing: Boolean) {
        if (uri == null) return
        val key = password.toCharArray()
        password = ""; repeat = ""; confirm = false
        scope.launch {
            running = true
            status = ""
            try {
                withContext(Dispatchers.IO) {
                    if (importing) {
                        val input = requireNotNull(context.contentResolver.openInputStream(uri))
                        val bytes = input.use {
                            val out = ByteArrayOutputStream()
                            val buffer = ByteArray(32768)
                            while (true) {
                                val count = it.read(buffer)
                                if (count < 0) break
                                require(out.size() + count <= Backup.limit)
                                out.write(buffer,0,count)
                            }
                            out.toByteArray()
                        }
                        vault.restore(bytes,key)
                        clearGoogleCache(vault)
                        scheduleToday(context)
                    } else {
                        val bytes = vault.export(key)
                        requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
                    }
                }
                status = if (importing) "Backup restored." else "Encrypted backup saved."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                status = if(importing) "Restore failed. Check your password and backup file."
                    else "Could not save this backup. Check storage and try again."
            } finally { running = false; key.fill(' ') }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { process(it,false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { process(it,true) }
    Sheet("Settings",{ if (!running) close() }) {
        Label("Privacy")
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Lock when Kafra closes",Modifier.weight(1f))
            Switch(checked=biometric,enabled=supported,onCheckedChange={ enabled ->
                verify { vault.put("lock",enabled) }
            })
        }
        Text(if (supported) "Use your enrolled biometrics to return to Kafra. Keep a current backup before changing device security."
            else "Set up biometrics on this device to enable app lock.",color=Muted,style=MaterialTheme.typography.bodySmall)
        HorizontalDivider(color=LineTone)
        Label("Encrypted backup")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Tag("Export",!restore) { if (!running) { restore=false; status=""; confirm=false } }
            Tag("Restore",restore) { if (!running) { restore=true; status="" } }
        }
        Text("Includes your ledger, AI records, planner, saved media, feeds and queue. Connections, keys, email and calendar caches stay on this phone.",
            style=MaterialTheme.typography.bodyMedium,color=Muted)
        if (restore) Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(confirm,{confirm=it})
            Text("Replace local records with this backup",style=MaterialTheme.typography.bodyMedium)
        }
        Field(password,{password=it},"Password · 10+ characters",secret=true)
        if (!restore) {
            Field(repeat,{repeat=it},"Confirm password",secret=true)
            Text("Lost passwords cannot be recovered.",style=MaterialTheme.typography.bodySmall,color=Muted)
        }
        Button(onClick={
            if (restore) open.launch(arrayOf("*/*")) else save.launch("Kafra-${today()}.kafra")
        },enabled=!running && password.length>=10 && (if (restore) confirm else password==repeat),
            modifier=Modifier.fillMaxWidth()) { Text(if(restore) "Choose backup" else "Create backup") }
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) Text(status,color=Gold)
        HorizontalDivider(color=LineTone)
        Text("Kafra  ·  Malaysia time",style=MaterialTheme.typography.labelMedium,color=Muted)
        Text("Provider connections are read-only. Manage brokers in Wealth, Google access and reminders in Today.",
            style=MaterialTheme.typography.bodySmall,color=Muted)
    }
}
