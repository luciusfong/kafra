package com.zlhng.kafra

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

internal val institutions = listOf("CIMB", "Maybank", "TNG", "Wise", "IBKR", "moomoo", "Public Mutual")
private val identifiers = listOf("C", "M", "T", "W", "IB", "m", "PM")
private val hues = listOf(0xffea8e86, 0xffebc46c, 0xff7fb9ef, 0xffacd477, 0xffd998b8, 0xffffa76d, 0xffa9a3e5)
internal val brokers = setOf("IBKR", "moomoo")
internal fun wealthName(provider: String) = when (provider) {
    "Maybank" -> "Maybank · MAE"
    "TNG" -> "TNG eWallet"
    else -> provider
}
private val dateFormat = DateTimeFormatter.ofPattern("d MMM yy", Locale.ENGLISH)
internal fun shortDate(date: String): String = runCatching { LocalDate.parse(date).format(dateFormat) }.getOrDefault(date)

private sealed interface WealthDialog {
    data class Provider(val name: String) : WealthDialog
    data class Account(val id: String) : WealthDialog
    data class Edit(val name: String, val balance: Balance? = null, val update: Boolean = false) : WealthDialog
    data class Transaction(val entry: Entry? = null, val account: ActivityAccount? = null) : WealthDialog
    data class Connect(val name: String) : WealthDialog
    data class Import(val name: String) : WealthDialog
    data class Pick(val import: Boolean) : WealthDialog
}

@Composable
fun WealthScreen(vault: Vault) {
    val ledger = vault.observe("ledger", Ledger())
    val plan = vault.observe(PLAN_KEY, MoneyPlan())
    val remind = rememberReminders()
    val hidden = LocalHidden.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var dialog by remember { mutableStateOf<WealthDialog?>(null) }
    var view by rememberSaveable { mutableIntStateOf(0) }
    var period by rememberSaveable { mutableStateOf(YearMonth.from(today()).toString()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var category by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val latest = remember(ledger.accounts) { ledger.latest() }
    val activityAccounts = remember(ledger.accounts, ledger.entries) { ledger.activityAccounts() }
    val selected = activityAccounts.firstOrNull { it.id == selectedId }
    val all = remember(ledger) { ledger.classified().sortedByDescending { it.date } }
    val month = YearMonth.parse(period)
    val filtered = remember(all, period, selected, category) {
        all.filter { e ->
            e.date.startsWith(period) && (selected == null || e.accountId == selected.id) &&
                (category.isEmpty() || if (category == "Transfers") e.transfer else !e.transfer && e.category == category)
        }
    }
    val flow = remember(filtered, ledger.rates) { ledger.flow(filtered) }
    val missing = (latest.map { it.currency } + filtered.map { it.currency } +
        plan.debts.map { it.currency } + plan.bills.map { it.currency }).distinct().filter { ledger.myr(1.0, it) == null }
    fun switch(index: Int, balance: ActivityAccount? = null, kind: String = "") {
        selectedId = balance?.id
        category = kind
        if (balance != null) period = all.firstOrNull { it.accountId == balance.id }?.date?.take(7) ?: period
        view = index
        dialog = null
        scope.launch { list.scrollToItem(0) }
    }
    fun open(item: WealthDialog) {
        if (hidden) message = "Show amounts to manage your financial records." else dialog = item
    }
    LaunchedEffect(hidden) { dialog = null; message = "" }
    LazyColumn(state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            PageTitle("Wealth") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = !loading, onClick = {
                        loading = true
                        scope.launch {
                            try {
                                refreshBrokers(vault)
                                val failed = (brokers + "BNM").filter {
                                    vault.brokerConnected(it) && vault.read("brokerStatus." + it, BrokerStatus()).error.isNotBlank()
                                }
                                message = if (failed.isEmpty()) "Exchange rates and connected accounts refreshed."
                                else "Couldn’t refresh " + failed.joinToString() + ". Last saved values are shown."
                            } catch (e: Exception) {
                                message = "Refresh unavailable. Your saved balances are still here."
                            } finally { loading = false }
                        }
                    }) {
                        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.Refresh, "Refresh connected accounts and exchange rates")
                    }
                    if (view < 3) FilledIconButton(onClick = {
                        open(if (view == 2) WealthDialog.Transaction(account = selected) else WealthDialog.Pick(false))
                    }) { Icon(Icons.Rounded.Add, if (view == 2) "Add transaction" else "Add account") }
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Overview", "Accounts", "Activity", "Plan", "Claims").forEachIndexed { i, s -> Tag(s, view == i) { switch(i) } }
            }
        }
        if (message.isNotEmpty()) item {
            Text(message, color = Gold, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.clickable { message = "" }.padding(vertical = 4.dp))
        }
        if (view == 0) {
            item { WorthCard(ledger, plan.debts) { open(WealthDialog.Pick(false)) } }
            if (latest.isNotEmpty() && !hidden) item { Allocation(ledger, latest) }
            item {
                SectionTitle("Monthly cash flow", "Activity") { switch(2) }
                CashFlowPanel(month, flow, filtered.isNotEmpty(), { period = it.toString() }) { switch(2, kind = it) }
            }
            item { AiPanel(vault) }
        } else if (view == 1) {
            item { SectionTitle("Institutions", "Import") { open(WealthDialog.Pick(true)) } }
            item {
                Panel {
                    institutions.forEachIndexed { index, provider ->
                        if (index > 0) HorizontalDivider(color = LineTone)
                        val accounts = latest.filter { it.provider == provider }
                        val values = accounts.map { ledger.myr(it.total, it.currency) }
                        val total = if (values.isEmpty() || values.any { it == null }) null else values.filterNotNull().sum()
                        ProviderRow(provider, if (accounts.isEmpty()) {
                            if (provider in brokers) "Connect, import or enter" else "Import or enter"
                        } else {
                            val date = accounts.maxOf { it.date }
                            accounts.size.toString() + (if (accounts.size == 1) " account" else " accounts") + " · " + shortDate(date)
                        }, if (accounts.isEmpty()) "" else total?.let { money(it, hidden = hidden) } ?: "FX pending") {
                            open(WealthDialog.Provider(provider))
                        }
                    }
                }
            }
        } else if (view == 3) {
            item {
                if (hidden) Panel { Text("Show amounts to see your plan.", color = Muted) }
                else PlanPanel(vault, ledger, plan, month, flow, { period = it.toString() }, remind)
            }
        } else if (view == 4) {
            item {
                if (hidden) Panel { Text("Show amounts to see your claims.", color = Muted) }
                else ClaimsPanel(vault)
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    MonthNavigation(month, Modifier.weight(1f)) { period = it.toString() }
                    TextButton(onClick = { open(WealthDialog.Pick(true)) }) { Text("Import") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag("All accounts", selected == null) { selectedId = null }
                    activityAccounts.forEach { b ->
                        Tag(if (hidden) b.provider else b.provider + " · " + b.name + " · " + b.currency,
                            selected?.id == b.id) { selectedId = b.id }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag("All categories", category.isEmpty()) { category = "" }
                    (listOf("Transfers") + all.map { it.category }.distinct().sorted()).forEach {
                        Tag(it, category == it) { category = it }
                    }
                }
            }
            item {
                Panel {
                    FlowSummary(flow)
                    Text("Transfers are excluded. Tap an entry to change its category or transfer status.",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (filtered.isEmpty()) item {
                Text("No entries for this selection.", color = Muted)
                TextButton(onClick = { open(WealthDialog.Transaction(account = selected)) }) { Text("Add transaction") }
            }
            items(filtered, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().clickable { open(WealthDialog.Transaction(e)) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ProviderBadge(e.provider)
                    Column(Modifier.weight(1f)) {
                        Text(if (hidden) "••••" else e.description, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(shortDate(e.date) + " · " + if (e.transfer) "Transfer" else e.category, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(money(e.amount, e.currency, hidden), color = if (hidden || e.transfer) Muted else if (e.amount > 0) Mint else Ink,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (missing.isNotEmpty()) item {
            Text("Totals exclude missing rates for " + missing.joinToString() + ".", color = Coral, style = MaterialTheme.typography.bodySmall)
        }
        item {
            TextButton(onClick = { open(WealthDialog.Connect("BNM")) }) {
                Text("MYR exchange rates" + if (ledger.rateDate.isBlank()) "" else " · " + shortDate(ledger.rateDate))
            }
        }
    }
    val close = { dialog = null }
    if (!hidden) when (val d = dialog) {
        is WealthDialog.Pick -> Sheet(if (d.import) "Import statement" else "Choose institution", close) {
            institutions.forEach { p -> ProviderRow(p, if (d.import) "Statement" else if (p in brokers) "Connect, import or enter" else "Import or enter") {
                dialog = if (d.import) WealthDialog.Import(p) else WealthDialog.Provider(p)
            } }
        }
        is WealthDialog.Provider -> Sheet(wealthName(d.name), close) {
            latest.filter { it.provider == d.name }.forEach { balance ->
                ValueRow(balance.name, money(balance.total, balance.currency), shortDate(balance.date)) {
                    dialog = WealthDialog.Account(balance.id)
                }
            }
            if (d.name in brokers) Button({ dialog = WealthDialog.Connect(d.name) }, Modifier.fillMaxWidth()) {
                Text("Manage connection")
            }
            OutlinedButton({ dialog = WealthDialog.Import(d.name) }, Modifier.fillMaxWidth()) { Text("Import statement") }
            OutlinedButton({ dialog = WealthDialog.Edit(d.name) }, Modifier.fillMaxWidth()) { Text("Enter account manually") }
        }
        is WealthDialog.Account -> {
            val b = latest.firstOrNull { it.id == d.id }
            if (b != null) AccountDetails(b, ledger, close, { dialog = it }, { switch(2, b.asAccount()) })
        }
        is WealthDialog.Edit -> BalanceForm(vault, d.name, d.balance, d.update, close)
        is WealthDialog.Transaction -> EntryForm(vault, activityAccounts, d.entry, d.account, close)
        is WealthDialog.Connect -> BrokerPanel(vault, d.name, close)
        is WealthDialog.Import -> StatementPanel(vault, d.name, close)
        null -> Unit
    }
}

@Composable
private fun ProviderBadge(name: String) {
    val i = institutions.indexOf(name).coerceAtLeast(0)
    val color = Color(hues[i])
    Box(Modifier.size(38.dp).background(color.copy(alpha = .14f), CircleShape), contentAlignment = Alignment.Center) {
        Text(identifiers[i], color = color, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
private fun ProviderRow(name: String, subtitle: String, amount: String = "", onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onTap).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ProviderBadge(name)
        Column(Modifier.weight(1f)) {
            Text(wealthName(name), style = MaterialTheme.typography.titleSmall)
            Text(subtitle, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (amount.isNotEmpty()) Text(amount, style = MaterialTheme.typography.bodyMedium)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = Muted)
    }
}

@Composable
internal fun ValueRow(title: String, value: String, detail: String, tap: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (tap == null) Modifier else Modifier.clickable(onClick = tap)).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Text(value, style = MaterialTheme.typography.bodyMedium)
        if (tap != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = Muted)
    }
}

@Composable
private fun AccountDetails(b: Balance, ledger: Ledger, close: () -> Unit, show: (WealthDialog) -> Unit, activity: () -> Unit) {
    Sheet(b.name, close) {
        Label(wealthName(b.provider) + " · " + shortDate(b.date))
        Text(money(b.total, b.currency), style = MaterialTheme.typography.headlineMedium)
        if (b.currency != "MYR") Text(ledger.myr(b.total, b.currency)?.let { money(it) } ?: "Rate unavailable", color = Gold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ show(WealthDialog.Edit(b.provider, b, true)) }) { Text("Update") }
            OutlinedButton(activity) { Text("Activity") }
        }
        TextButton({ show(WealthDialog.Transaction(account = b.asAccount())) }) { Text("Add transaction") }
        b.cash?.let { ValueRow("Cash", money(it, b.currency), "Included in total") }
        if (b.holdings.isNotEmpty()) {
            Label("Holdings")
            b.holdings.forEach {
                val nav = if (b.provider == "Public Mutual" && it.units != 0.0)
                    " · NAV " + "%.4f".format(Locale.US, it.value / it.units) else ""
                val gain = it.gain?.let { n -> " · Gain " + money(n, it.currency) }.orEmpty()
                ValueRow(it.symbol, money(it.value, it.currency), it.units.toString() + " units" + nav + gain)
            }
        }
        Label("History · tap to edit")
        ledger.accounts.filter { it.id == b.id }.sortedByDescending { it.date }.forEach {
            ValueRow(shortDate(it.date), money(it.total, it.currency), it.currency) { show(WealthDialog.Edit(it.provider, it)) }
        }
    }
}

@Composable
private fun WorthCard(ledger: Ledger, debts: List<Debt>, add: () -> Unit) {
    val hidden = LocalHidden.current
    val series = remember(ledger.accounts, ledger.rates, debts) { ledger.worthSeries(debts) }
    val last = series.lastOrNull()
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .background(Brush.linearGradient(listOf(Gold.copy(alpha = .16f), SurfaceTone, SurfaceTone)))) {
        if (last == null) {
            Canvas(Modifier.align(Alignment.TopEnd).size(124.dp, 150.dp)) {
                repeat(10) { n ->
                    drawCircle(Gold.copy(alpha = .22f), (30 + n * 7).dp.toPx(),
                        Offset(size.width - (8 - n).dp.toPx(), size.height * .36f + (n * 3).dp.toPx()), style = Stroke(1.dp.toPx()))
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Label("Net worth · MYR")
            if (last == null) {
                Text(if (ledger.accounts.isEmpty()) "Your first balance" else "Rates needed",
                    style = MaterialTheme.typography.headlineSmall, modifier = Modifier.fillMaxWidth(.82f))
                Text(if (ledger.accounts.isEmpty()) "Connect a broker, import a statement or enter a balance."
                    else "Check exchange rates to see your MYR total.", color = Muted,
                    modifier = Modifier.fillMaxWidth(.76f), style = MaterialTheme.typography.bodyMedium)
                Button(add) { Text("Add account") }
            } else {
                Text(money(last.second, hidden = hidden), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Medium)
                val owed = ledger.owed(debts)
                if (owed > 0 && !hidden) Text("Assets " + money(last.second + owed) + " · Debts " + money(owed),
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                if (series.size > 1 && !hidden) {
                    val diff = last.second - series.first().second
                    Text((if (diff > 0) "+" else "") + money(diff) + " since " + shortDate(series.first().first),
                        color = if (diff < 0) Coral else Mint, style = MaterialTheme.typography.labelLarge)
                    WorthChart(series)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(shortDate(series.first().first), color = Muted, style = MaterialTheme.typography.labelSmall)
                        Text(shortDate(last.first), color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    Text("Includes deposits and withdrawals · Latest FX rates", color = Muted, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Latest update " + shortDate(last.first), color = Muted)
                    if (!hidden) Text("Add another dated balance to see your history.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun WorthChart(series: List<Pair<String, Double>>) {
    val points = remember(series) {
        val low = series.minOf { it.second }
        val high = series.maxOf { it.second }
        val minDay = LocalDate.parse(series.first().first).toEpochDay()
        val daySpan = max(1L, LocalDate.parse(series.last().first).toEpochDay() - minDay)
        series.map { (date, value) ->
            val x = (LocalDate.parse(date).toEpochDay() - minDay).toFloat() / daySpan
            val y = if (low == high) .5f else (.9 - .8 * (value - low) / (high - low)).toFloat()
            Offset(x, y)
        }
    }
    var selected by remember(series) { mutableIntStateOf(points.lastIndex) }
    val observation = series[selected]
    val description = shortDate(observation.first) + " · " + money(observation.second)
    Canvas(Modifier.fillMaxWidth().height(105.dp).semantics { contentDescription = description }
        .pointerInput(points) {
            detectTapGestures { tap ->
                val pad = 4.dp.toPx()
                val fraction = (tap.x - pad) / (size.width - 2*pad).coerceAtLeast(1f)
                selected = points.indices.minBy { kotlin.math.abs(points[it].x - fraction) }
            }
        }) {
        val pad = 4.dp.toPx()
        val line = Path()
        repeat(3) { n ->
            val y = (.1f + .4f * n) * size.height
            drawLine(LineTone.copy(alpha = .7f), Offset(0f, y), Offset(size.width, y), 1f)
        }
        var end = Offset.Zero
        points.forEachIndexed { i, p ->
            end = Offset(pad + p.x * (size.width - 2 * pad), p.y * size.height)
            if (i == 0) line.moveTo(end.x, end.y) else line.lineTo(end.x, end.y)
        }
        drawPath(line, Gold, style = Stroke(width = 2.dp.toPx()))
        line.lineTo(end.x, size.height)
        line.lineTo(pad, size.height)
        line.close()
        drawPath(line, Brush.verticalGradient(listOf(Gold.copy(alpha = .22f), Color.Transparent)))
        val focus = points[selected]
        val center = Offset(pad + focus.x * (size.width - 2 * pad), focus.y * size.height)
        drawLine(Gold.copy(alpha=.45f),Offset(center.x,0f),Offset(center.x,size.height),1.dp.toPx())
        drawCircle(Gold.copy(alpha=.15f),pad*2.4f,center)
        drawCircle(Gold, pad, center)
    }
    Text(description, color=Gold,style=MaterialTheme.typography.labelMedium)
}

@Composable
private fun Allocation(ledger: Ledger, latest: List<Balance>) {
    val groups = latest.groupBy {
        when (it.provider) {
            "Wise", "TNG" -> "Wallets"
            "Public Mutual" -> "Unit trusts"
            in brokers -> "Brokerages"
            else -> "Bank accounts"
        }
    }.mapValues { (_, rows) -> rows.sumOf { ledger.myr(it.total, it.currency) ?: 0.0 } }
    val parts = groups.filterValues { it > 0.0 }.toList().sortedByDescending { it.second }
    val total = parts.sumOf { it.second }
    val palette = listOf(Gold, Mint, Color(0xff99b4e1), Coral)
    val gains = latest.flatMap { it.holdings }.mapNotNull { h -> h.gain?.let { ledger.myr(it, h.currency) } }
    if (parts.isEmpty()) return
    Panel {
        Label("Asset allocation")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(84.dp)) {
                var start = -90f
                parts.forEachIndexed { i, part ->
                    val sweep = (360.0 * part.second / total).toFloat()
                    drawArc(palette[i], start, if (parts.size == 1) sweep else max(.2f, sweep - 2f),
                        false, style = Stroke(10.dp.toPx()))
                    start += sweep
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                parts.forEachIndexed { i, part ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(7.dp).background(palette[i], CircleShape))
                        Text(part.first, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Text("%.1f%%".format(Locale.US, part.second * 100 / total), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        if (groups.any { it.value < 0 }) Text("Only positive category balances are shown.", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (gains.isNotEmpty()) {
            HorizontalDivider(color = LineTone)
            ValueRow("Investment gain", money(gains.sum()), "Reported positions only")
        }
    }
}

@Composable
internal fun MonthNavigation(month: YearMonth, modifier: Modifier, move: (YearMonth) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        IconButton({ move(month.minusMonths(1)) }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous month") }
        Text(month.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)), style = MaterialTheme.typography.titleSmall)
        IconButton({ move(month.plusMonths(1)) }, enabled = month < YearMonth.from(today())) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next month")
        }
    }
}

@Composable
private fun FlowSummary(flow: CashFlow) {
    val savings = flow.income - flow.expenses
    val hidden = LocalHidden.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Income" to flow.income, "Expenses" to flow.expenses, "Savings" to savings).forEach { (name, amount) ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, color = Muted, style = MaterialTheme.typography.labelMedium)
                Text(money(amount, hidden = hidden), style = MaterialTheme.typography.titleSmall,
                    color = if (name != "Savings" || hidden) Ink else if (savings < 0.0) Coral else Mint)
            }
        }
    }
}

@Composable
private fun CashFlowPanel(month: YearMonth, flow: CashFlow, hasData: Boolean, move: (YearMonth) -> Unit, show: (String) -> Unit) {
    Panel {
        MonthNavigation(month, Modifier.fillMaxWidth(), move)
        FlowSummary(flow)
        if (!hasData) Text("Import a statement or add an entry in Activity.", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (!LocalHidden.current && flow.byCategory.isNotEmpty()) {
            HorizontalDivider(color = LineTone)
            Label("Spending by category")
            flow.byCategory.toList().sortedByDescending { it.second }.forEach { (category, amount) ->
                Column(Modifier.fillMaxWidth().clickable { show(category) }.padding(vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(category, style = MaterialTheme.typography.bodyMedium)
                        Text(money(amount), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(7.dp))
                    LinearProgressIndicator(progress = { (amount / flow.expenses).toFloat() },
                        modifier = Modifier.fillMaxWidth().height(5.dp), color = Gold, trackColor = LineTone)
                }
            }
        }
    }
}
