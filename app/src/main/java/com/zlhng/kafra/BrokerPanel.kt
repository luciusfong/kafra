package com.zlhng.kafra

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun BrokerPanel(vault: Vault, provider: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val status = vault.observe("brokerStatus." + provider, BrokerStatus())
    val connected = vault.brokerConnected(provider)
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val rates = provider == "BNM"
    val editing = !connected || replace

    fun start(block: suspend () -> Unit) {
        work = scope.launch {
            try { block() } finally { work = null }
        }
    }

    Sheet(if (rates) "Exchange rates" else provider, onClose) {
        val hint = MaterialTheme.typography.bodySmall
        if (rates) Label("Bank Negara Malaysia")
        else if (connected) Text("Connected · Read only", color = Mint)
        if (status.lastSync.isNotBlank()) {
            Text("Last updated " + status.lastSync + " MYT", color = Muted, style = hint)
        }
        if (status.error.isNotBlank() && work == null) Text(status.error, color = Coral)

        when {
            work != null -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(when {
                    provider == "moomoo" && editing -> "Finish signing in with moomoo in your browser. Return here within five minutes."
                    provider == "IBKR" -> "Waiting for the IBKR report…"
                    else -> "Updating…"
                })
                TextButton({ work?.cancel() }) { Text("Cancel") }
            }
            confirm -> {
                Text("Remove access from this device? Saved balances and holdings will stay in Wealth.")
                Text("To revoke access at the source, remove the authorization in your broker account.", style = hint, color = Muted)
                Button({
                    start {
                        disconnectBroker(vault, provider)
                        confirm = false
                        replace = false
                    }
                }, Modifier.fillMaxWidth()) { Text("Disconnect") }
                TextButton({ confirm = false }) { Text("Keep connected") }
            }
            !editing -> {
                Button({ start { syncBroker(vault, provider) } }, Modifier.fillMaxWidth()) {
                    Text(if (rates) "Refresh rates" else "Refresh account")
                }
                if (rates) {
                    ExchangeRates(vault.observe("ledger", Ledger()))
                } else {
                    Text("Account totals already include holdings and cash. Avoid entering the same account twice.", color = Muted, style = hint)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ replace = true }) { Text("Reconnect") }
                        TextButton({ confirm = true }) { Text("Disconnect", color = Coral) }
                    }
                }
            }
            else -> {
                if (provider == "IBKR") {
                    Label("Activity Flex Query")
                    Text("In Client Portal, open Performance & Reports → Flex Queries. Create an XML query for the last business day using YYYYMMDD dates.")
                    Text("Under Account Information, select Account ID and Currency. Under Net Asset Value (NAV) Summary in Base, select Report Date, Total and Cash.", style = hint, color = Muted)
                    Text("For Open Positions, select Summary with Symbol, Currency, Quantity, Position Value and FIFO Unrealized PNL.", style = hint, color = Muted)
                    Text("Enable Flex Web Service to generate a reporting token.", style = hint, color = Muted)
                    Field(query, { query = it.trim() }, "Query ID", secret = LocalHidden.current)
                    Field(token, { token = it.trim() }, "Flex token", secret = true)
                    Button({
                        val auth = FlexAuth(query, token)
                        token = ""
                        start {
                            syncBroker(vault, provider, flex = auth)
                            if (vault.read("brokerStatus.IBKR", BrokerStatus()).error.isEmpty()) {
                                replace = false
                                query = ""
                            }
                        }
                    }, Modifier.fillMaxWidth(), enabled = query.matches(Regex("[0-9]+")) && token.isNotEmpty()) {
                        Text("Connect IBKR")
                    }
                } else {
                    Label("Read-only access")
                    Text("Sign in with moomoo in your browser. Select the accounts you want to track and grant trade:read only. Leave all write permissions off.")
                    Text("Kafra reads balances and positions. Return here after authorizing. No trading password is needed in Kafra.", color = Muted, style = hint)
                    Button({
                        start {
                            syncBroker(vault, provider, openBrowser = { url ->
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            })
                            if (vault.read("brokerStatus.moomoo", BrokerStatus()).error.isEmpty()) replace = false
                        }
                    }, Modifier.fillMaxWidth()) { Text("Sign in with moomoo") }
                }
                Text("Credentials are encrypted on this device and excluded from backups.", color = Muted, style = hint)
                if (replace) TextButton({ token = ""; query = ""; replace = false }) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun ExchangeRates(ledger: Ledger) {
    if (ledger.rateDate.isBlank()) {
        Text("Refresh to convert foreign balances to ringgit using BNM midrates.", color = Muted)
        return
    }
    Text("Ringgit per unit · " + ledger.rateDate, color = Muted)
    val used = (ledger.latest().map { it.currency } + ledger.entries.map { it.currency }).toSet()
    val order = compareBy<String> { it !in used }.thenBy { it }
    for (currency in ledger.rates.keys.filter { it != "MYR" }.sortedWith(order)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(currency, color = if (currency in used) Gold else Ink)
            Text(String.format(Locale.ROOT, "%.6f", ledger.rates.getValue(currency)))
        }
    }
}
