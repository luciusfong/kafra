package com.zlhng.kafra

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

private sealed interface PlanDialog {
    data object Budgets : PlanDialog
    data class BillEdit(val bill: Bill?) : PlanDialog
    data class DebtEdit(val debt: Debt?) : PlanDialog
    data class GoalEdit(val goal: Goal?) : PlanDialog
}

/** Reschedules alerts, asking for notification access only when a reminder was just requested. */
@Composable
internal fun rememberReminders(): (Boolean) -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (remindersAllowed(context)) scheduleToday(context)
        else Toast.makeText(context, "Turn on Kafra notifications in Android settings for reminders.", Toast.LENGTH_LONG).show()
    }
    return { request ->
        if (!request || remindersAllowed(context)) scheduleToday(context)
        else if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else notificationSettings(context)
    }
}

@Composable
internal fun PlanPanel(
    vault: Vault, ledger: Ledger, plan: MoneyPlan, month: YearMonth, flow: CashFlow,
    move: (YearMonth) -> Unit, remind: (Boolean) -> Unit
) {
    var dialog by remember { mutableStateOf<PlanDialog?>(null) }
    val now = today()
    fun change(edit: (MoneyPlan) -> MoneyPlan) = vault.update(PLAN_KEY, MoneyPlan(), edit)
    fun changeBill(bill: Bill, edit: (Bill) -> Bill) {
        change { it.copy(bills = it.bills.map { row -> if (row.id == bill.id) edit(row) else row }) }
        remind(false)
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        CushionPanel(remember(plan, ledger, now) { plan.cushion(ledger, now.plusDays(30)) })

        SectionTitle("Bills", "Add bill") { dialog = PlanDialog.BillEdit(null) }
        Panel {
            if (plan.bills.isEmpty()) Text("Add instalments, cards, utilities and subscriptions to get a reminder before they are due.",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
            plan.bills.sortedBy { it.nextDue()?.toString() ?: "9999" }.forEachIndexed { index, bill ->
                if (index > 0) HorizontalDivider(color = LineTone)
                BillRow(bill, now, { dialog = PlanDialog.BillEdit(bill) }, { changeBill(bill, Bill::markPaid) },
                    { changeBill(bill, Bill::undoPaid) })
            }
        }

        SectionTitle("Budgets", if (plan.budgets.isEmpty()) "Set budgets" else "Edit budgets") { dialog = PlanDialog.Budgets }
        BudgetPanel(plan, month, flow, move)

        SectionTitle("Debts", "Add debt") { dialog = PlanDialog.DebtEdit(null) }
        Panel {
            if (plan.debts.isEmpty()) Text("Add loans and card balances. They are subtracted from your net worth.",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
            plan.debts.sortedByDescending { it.latest?.amount ?: 0.0 }.forEach { debt ->
                val owed = debt.latest
                ValueRow(debt.name, money(owed?.amount ?: 0.0, debt.currency), debtDetail(debt, now)) {
                    dialog = PlanDialog.DebtEdit(debt)
                }
            }
            if (plan.debts.size > 1) {
                HorizontalDivider(color = LineTone)
                ValueRow("Total debts", money(ledger.owed(plan.debts)), "In MYR at the latest rates")
            }
        }

        SectionTitle("Goals", "Add goal") { dialog = PlanDialog.GoalEdit(null) }
        Panel {
            if (plan.goals.isEmpty()) Text("Set a target such as a house down payment or an emergency fund.",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
            plan.goals.forEachIndexed { index, goal ->
                if (index > 0) HorizontalDivider(color = LineTone)
                GoalRow(goal, goal.savedIn(ledger), now) { dialog = PlanDialog.GoalEdit(goal) }
            }
        }
    }
    val close = { dialog = null }
    when (val d = dialog) {
        PlanDialog.Budgets -> BudgetForm(ledger, plan, close) { budgets -> change { it.copy(budgets = budgets) } }
        is PlanDialog.BillEdit -> BillForm(d.bill, close) { bill ->
            change { it.copy(bills = it.bills.replace(d.bill, bill) { row -> row.id }) }
            remind(bill?.remind == true)
        }
        is PlanDialog.DebtEdit -> DebtForm(d.debt, close) { debt ->
            change { it.copy(debts = it.debts.replace(d.debt, debt) { row -> row.id }) }
        }
        is PlanDialog.GoalEdit -> GoalForm(d.goal, ledger, plan, close) { goal ->
            change { it.copy(goals = it.goals.replace(d.goal, goal) { row -> row.id }) }
        }
        null -> Unit
    }
}

/** Replace in place, append a new row, or remove the old one when [new] is null. */
internal fun <T> List<T>.replace(old: T?, new: T?, id: (T) -> String): List<T> = when {
    old == null -> this + listOfNotNull(new)
    new == null -> filterNot { id(it) == id(old) }
    else -> map { if (id(it) == id(old)) new else it }
}

private fun debtDetail(debt: Debt, now: LocalDate): String = buildList {
    add(debt.kind)
    val owed = debt.latest ?: return@buildList
    val payment = debt.payment
    val rate = debt.rate
    if (owed.amount <= 0) add("Paid off")
    else if (payment != null && rate != null) {
        val months = payoffMonths(owed.amount, rate, payment)
        add(if (months == null) "Payment does not clear this debt" else "Clears about " +
            now.plusMonths(months.toLong()).let { "${it.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase)} ${it.year}" })
    }
    add(shortDate(owed.date))
}.joinToString(" · ")

@Composable
private fun Meter(fraction: Double, color: Color) = LinearProgressIndicator(
    progress = { fraction.coerceIn(0.0, 1.0).toFloat() }, modifier = Modifier.fillMaxWidth().height(5.dp),
    color = color, trackColor = LineTone)

@Composable
private fun CushionPanel(cushion: Cushion?) = Panel {
    Label("Cash after bills · next 30 days")
    if (cushion == null) {
        Text("Add a bank or wallet account to see what is left after your bills.", color = Muted, style = MaterialTheme.typography.bodyMedium)
        return@Panel
    }
    Text(money(cushion.left), color = if (cushion.left < 0) Coral else Mint, style = MaterialTheme.typography.headlineMedium)
    Text("Cash ${money(cushion.cash)} · Unpaid bills ${money(cushion.bills)}", style = MaterialTheme.typography.bodyMedium)
    Text("Oldest balance ${shortDate(cushion.asOf)}. Update balances after paying bills." +
        if (cushion.incomplete) " Excludes missing FX rates." else "",
        color = if (cushion.incomplete) Coral else Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun BillRow(bill: Bill, now: LocalDate, open: () -> Unit, pay: () -> Unit, undo: () -> Unit) {
    val next = bill.nextDue()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(onClick = open).padding(vertical = 4.dp)) {
            Text(bill.name, fontWeight = FontWeight.Medium)
            Text(money(bill.amount, bill.currency) + " · " + bill.repeat.label, color = Muted, style = MaterialTheme.typography.bodySmall)
            Text(next?.let { dueLabel(it, now) } ?: "Paid", style = MaterialTheme.typography.bodySmall,
                color = if (next == null) Mint else if (next < now) Coral else if (next <= now.plusDays(7)) Gold else Muted)
        }
        Column(horizontalAlignment = Alignment.End) {
            if (next != null) TextButton(pay) { Text("Mark paid") }
            if (bill.lastPaid() != null) TextButton(undo) { Text("Undo last", color = Muted) }
        }
    }
}

@Composable
private fun BudgetPanel(plan: MoneyPlan, month: YearMonth, flow: CashFlow, move: (YearMonth) -> Unit) = Panel {
    if (plan.budgets.isEmpty()) {
        Text("Set a monthly limit for each category you want to watch.", color = Muted, style = MaterialTheme.typography.bodyMedium)
        return@Panel
    }
    val lines = plan.budgetLines(flow)
    val limit = lines.sumOf { it.limit }
    val spent = lines.sumOf { it.spent }
    MonthNavigation(month, Modifier.fillMaxWidth(), move)
    Text(if (spent <= limit) money(limit - spent) + " left" else money(spent - limit) + " over",
        color = if (spent > limit) Coral else Mint, style = MaterialTheme.typography.headlineSmall)
    Text("Spent ${money(spent)} of ${money(limit)}", color = Muted, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(color = LineTone)
    lines.forEach { line ->
        val used = line.spent / line.limit
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(line.category, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(if (line.left < 0) money(-line.left) + " over" else money(line.left) + " left",
                    color = if (line.left < 0) Coral else Ink, style = MaterialTheme.typography.bodyMedium)
            }
            Meter(used, if (used > 1) Coral else if (used >= .8) Gold else Mint)
            Text("${money(line.spent)} of ${money(line.limit)}", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    val other = flow.expenses - spent
    if (other > 0.005) Text("${money(other)} spent in categories without a budget.", color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun GoalRow(goal: Goal, saved: Double?, now: LocalDate, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(goal.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
            if (saved != null) Text("${(saved * 100 / goal.target).coerceIn(0.0, 100.0).toInt()}%", color = Gold)
        }
        if (saved == null) {
            Text("Linked account or its exchange rate is unavailable.", color = Coral, style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Meter(saved / goal.target, if (saved >= goal.target) Mint else Gold)
        Text("${money(saved)} of ${money(goal.target)}", style = MaterialTheme.typography.bodySmall)
        val monthly = goal.monthlyNeeded(saved, now)
        val detail = when {
            saved >= goal.target -> "Goal reached"
            goal.by.isBlank() -> ""
            monthly == null -> "Target date passed on ${shortDate(goal.by)}"
            else -> "Set aside ${money(monthly)} a month to finish by ${shortDate(goal.by)}"
        }
        if (detail.isNotEmpty()) Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun BudgetForm(ledger: Ledger, plan: MoneyPlan, close: () -> Unit, save: (Map<String, Double>) -> Unit) {
    val values = remember { mutableStateMapOf<String, String>().apply { plan.budgets.forEach { put(it.key, it.value.asText()) } } }
    val previous = YearMonth.from(today()).minusMonths(1).toString()
    val last = remember(ledger) { ledger.flow(ledger.classified().filter { it.date.startsWith(previous) }).byCategory }
    var error by remember { mutableStateOf("") }
    Sheet("Monthly budgets", close) {
        Text("Limits are in MYR and apply to every month. Leave a category empty to skip it.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        budgetCategories.forEach { category ->
            Amount(values[category].orEmpty(), category + last[category]?.let { " · last month " + money(it) }.orEmpty()) {
                values[category] = it
            }
        }
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val filled = values.filterValues { it.isNotBlank() }.mapValues { it.value.number() }
            val wrong = filled.filterValues { it == null || it <= 0 }.keys
            error = if (wrong.isEmpty()) "" else "Enter a positive amount or leave it empty: " + wrong.joinToString() + "."
            if (wrong.isEmpty()) {
                save(filled.mapValues { it.value!! })
                close()
            }
        }, Modifier.fillMaxWidth()) { Text("Save budgets") }
    }
}

@Composable
private fun BillForm(original: Bill?, close: () -> Unit, save: (Bill?) -> Unit) {
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var amount by remember { mutableStateOf(original?.amount.asText()) }
    var currency by remember { mutableStateOf(original?.currency ?: "MYR") }
    var due by remember { mutableStateOf(original?.let { it.nextDue()?.toString() ?: it.due } ?: today().toString()) }
    var repeat by remember { mutableStateOf(original?.repeat ?: BillRepeat.MONTHLY) }
    var remind by remember { mutableStateOf(original?.remind ?: true) }
    var lead by remember { mutableIntStateOf(original?.lead ?: 1) }
    var error by remember { mutableStateOf("") }
    Sheet(if (original == null) "New bill" else "Edit bill", close) {
        Field(name, { name = it.take(64) }, "Bill name")
        Amount(amount, "Amount · $currency") { amount = it }
        CurrencyCode(currency) { currency = it }
        DateRow(due, "Next due date") { due = it }
        ChoiceRow(BillRepeat.entries.map { it.label }, repeat.label) { pick -> repeat = BillRepeat.entries.first { it.label == pick } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Remind me at 9 AM", Modifier.weight(1f))
            Switch(remind, { remind = it })
        }
        if (remind) {
            val leads = mapOf("Due day only" to 0, "1 day before" to 1, "3 days before" to 3, "7 days before" to 7)
            ChoiceRow(leads.keys.toList(), leads.entries.firstOrNull { it.value == lead }?.key.orEmpty()) { lead = leads.getValue(it) }
        }
        Text("You also get a reminder on the due day. Marking a bill as paid does not add a transaction, so an imported statement will not count it twice.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val number = amount.number()
            error = when {
                name.isBlank() -> "Enter a bill name."
                number == null || number <= 0 -> "Enter a positive amount."
                !currency.validCurrency() -> "Enter a valid currency code."
                else -> ""
            }
            if (error.isEmpty() && number != null) {
                val base = original?.rescheduled(due, repeat) ?: Bill(name, number, due, repeat = repeat)
                save(base.copy(name = name.trim(), amount = number, currency = currency, remind = remind, lead = lead))
                close()
            }
        }, Modifier.fillMaxWidth()) { Text("Save bill") }
        if (original != null) DeleteButton("Delete bill") { save(null); close() }
    }
}

@Composable
private fun DebtForm(original: Debt?, close: () -> Unit, save: (Debt?) -> Unit) {
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var kind by remember { mutableStateOf(original?.kind ?: debtKinds.first()) }
    var currency by remember { mutableStateOf(original?.currency ?: "MYR") }
    var owed by remember { mutableStateOf(original?.latest?.amount.asText()) }
    var date by remember { mutableStateOf(today().toString()) }
    var rate by remember { mutableStateOf(original?.rate.asText()) }
    var payment by remember { mutableStateOf(original?.payment.asText()) }
    var history by remember { mutableStateOf(original?.history.orEmpty()) }
    var error by remember { mutableStateOf("") }
    Sheet(if (original == null) "New debt" else "Update debt", close) {
        Field(name, { name = it.take(64) }, "Debt name")
        ChoiceRow(debtKinds, kind) { kind = it }
        if (original == null) CurrencyCode(currency) { currency = it }
        DateRow(date, "Balance date") { date = it }
        Amount(owed, "Amount owed · $currency") { owed = it }
        Text("Skip a card that you already track as a negative account balance, or it will count twice.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        Amount(payment, "Monthly payment (optional)") { payment = it }
        Amount(rate, "Effective yearly rate % (optional)") { rate = it }
        Text("With both filled in, Kafra estimates the payoff date. A flat rate quoted on a car loan is lower than its effective rate. Add the instalment under Bills to be reminded.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val number = owed.number()
            val yearly = rate.number()
            val monthly = payment.number()
            error = when {
                name.isBlank() -> "Enter a debt name."
                !currency.validCurrency() -> "Enter a valid currency code."
                LocalDate.parse(date) > today() -> "Choose today or an earlier date."
                number == null || number < 0 -> "Enter the amount owed, or 0 if it is paid off."
                payment.isNotBlank() && (monthly == null || monthly <= 0) -> "Enter a positive payment or leave it empty."
                rate.isNotBlank() && (yearly == null || yearly !in 0.0..100.0) -> "Enter a rate from 0 to 100 or leave it empty."
                else -> ""
            }
            if (error.isEmpty() && number != null) {
                save(Debt(name.trim(), kind, currency, history.filterNot { it.date == date } + Owed(date, number),
                    yearly, monthly, original?.id ?: UUID.randomUUID().toString()))
                close()
            }
        }, Modifier.fillMaxWidth()) { Text("Save debt") }
        if (history.size > 1) {
            Label("History")
            history.sortedByDescending { it.date }.forEach { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(shortDate(row.date) + " · " + money(row.amount, currency), Modifier.weight(1f))
                    TextButton({ history = history - row }) { Text("Remove", color = Coral) }
                }
            }
            Text("Removed entries are deleted when you save.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (original != null) DeleteButton("Delete debt and history") { save(null); close() }
    }
}

@Composable
private fun GoalForm(original: Goal?, ledger: Ledger, plan: MoneyPlan, close: () -> Unit, save: (Goal?) -> Unit) {
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var target by remember { mutableStateOf(original?.target.asText()) }
    var saved by remember { mutableStateOf(original?.saved?.takeIf { it > 0 }.asText()) }
    var account by remember { mutableStateOf(original?.accountId.orEmpty()) }
    var dated by remember { mutableStateOf(original?.by?.isNotBlank() == true) }
    var finish by remember { mutableStateOf(original?.by?.ifBlank { null } ?: today().plusYears(1).toString()) }
    var error by remember { mutableStateOf("") }
    val taken = plan.goals.filter { it.id != original?.id }.map { it.accountId }
    val accounts = ledger.latest().filter { it.id !in taken }
    var showMenu by remember { mutableStateOf(false) }
    Sheet(if (original == null) "New goal" else "Edit goal", close) {
        Field(name, { name = it.take(64) }, "Goal name")
        Amount(target, "Target · MYR") { target = it }
        Label("Saved so far")
        Box {
            OutlinedButton({ showMenu = true }, Modifier.fillMaxWidth()) {
                Text(if (account.isBlank()) "Enter the amount myself" else accounts.firstOrNull { it.id == account }
                    ?.let { it.provider + " · " + it.name } ?: "Linked account unavailable")
            }
            DropdownMenu(showMenu, { showMenu = false }) {
                DropdownMenuItem(text = { Text("Enter the amount myself") }, onClick = { account = ""; showMenu = false })
                accounts.forEach { row ->
                    DropdownMenuItem(text = { Text(row.provider + " · " + row.name + " · " + row.currency) },
                        onClick = { account = row.id; showMenu = false })
                }
            }
        }
        if (account.isBlank()) Amount(saved, "Saved · MYR") { saved = it }
        else Text("Uses the full balance of this account. Each account can support one goal.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Target date", Modifier.weight(1f))
            Switch(dated, { dated = it })
        }
        if (dated) DateRow(finish, "Finish by") { finish = it }
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val goal = target.number()
            val current = if (saved.isBlank()) 0.0 else saved.number()
            error = when {
                name.isBlank() -> "Enter a goal name."
                goal == null || goal <= 0 -> "Enter a positive target."
                account.isBlank() && (current == null || current < 0) -> "Enter the amount saved or leave it empty."
                else -> ""
            }
            if (error.isEmpty() && goal != null) {
                save(Goal(name.trim(), goal, current ?: 0.0, if (dated) finish else "", account,
                    original?.id ?: UUID.randomUUID().toString()))
                close()
            }
        }, Modifier.fillMaxWidth()) { Text("Save goal") }
        if (original != null) DeleteButton("Delete goal") { save(null); close() }
    }
}
