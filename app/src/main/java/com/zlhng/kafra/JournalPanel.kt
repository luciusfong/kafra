package com.zlhng.kafra

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

/** Follows the date selected in the agenda above it. */
@Composable
internal fun JournalPanel(vault: Vault, date: LocalDate, current: LocalDate, planner: DayPlanner) {
    val journal = vault.observe(JOURNAL_KEY, Journal())
    val ledger = vault.observe("ledger", Ledger())
    val google = vault.observe(GOOGLE_KEY, GoogleCache())
    var writing by remember { mutableStateOf<LocalDate?>(null) }
    var past by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf(false) }
    fun draft(day: LocalDate) = journalDraft(day, planner, google.agenda[day.toString()].orEmpty(), ledger)
    val entry = journal.days[date.toString()]
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle("Journal", "Weekly review") { review = true }
        Panel {
            Label(shortDate(date.toString()))
            when {
                date > current -> Text("Choose today or an earlier day to write.", color = Muted)
                entry != null -> Text(entry, maxLines = 8, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                else -> Text(remember(date, planner, ledger, google) { draft(date) }.ifEmpty { "Nothing recorded for this day yet." },
                    color = Muted, maxLines = 8, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (date <= current) Button({ writing = date }) { Text(if (entry == null) "Write entry" else "Edit entry") }
                if (journal.days.isNotEmpty()) TextButton({ past = true }) { Text("Past entries") }
            }
        }
    }
    if (past) PastEntries(journal, { past = false }) { past = false; writing = it }
    if (review) WeekSheet(vault, current, planner, ledger, journal) { review = false }
    writing?.let { day ->
        EntrySheet(day, journal.days[day.toString()], draft(day), { writing = null }) { text ->
            vault.update(JOURNAL_KEY, Journal()) { it.with(day, text) }
        }
    }
}

@Composable
private fun EntrySheet(date: LocalDate, saved: String?, draft: String, close: () -> Unit, save: (String) -> Unit) {
    val initial = remember { saved ?: if (draft.isEmpty()) "" else draft + "\n\nNotes\n" }
    var text by remember { mutableStateOf(initial) }
    // A tap outside the sheet closes it, so keep anything that was typed.
    val leave = { if (text != initial) save(text); close() }
    Sheet(shortDate(date.toString()), leave) {
        OutlinedTextField(text, { text = it.take(20_000) }, Modifier.fillMaxWidth(), label = { Text("Journal entry") },
            minLines = 8, shape = RoundedCornerShape(14.dp))
        if (saved != null && draft.isNotEmpty()) TextButton({ text = (text.trimEnd() + "\n\n" + draft).trim() }) {
            Text("Add recorded activity")
        }
        Text("Closing this page keeps your changes. Entries are encrypted on this device and included in backups.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        Button({ save(text); close() }, Modifier.fillMaxWidth(), enabled = text.isNotBlank()) { Text("Save entry") }
        if (saved != null) DeleteButton("Delete entry") { save(""); close() }
    }
}

@Composable
private fun PastEntries(journal: Journal, close: () -> Unit, open: (LocalDate) -> Unit) {
    var words by remember { mutableStateOf("") }
    val found = remember(journal, words) { journal.search(words) }
    Sheet("Past entries", close) {
        Field(words, { words = it.take(100) }, "Search")
        if (found.isEmpty()) Text("No matching entries.", color = Muted)
        found.take(60).forEach { (date, text) -> NoteRow(date, text) { open(LocalDate.parse(date)) } }
        if (found.size > 60) Text("Showing the latest 60 of ${found.size}. Search to find older entries.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun NoteRow(date: String, text: String, open: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (open == null) Modifier else Modifier.clickable(onClick = open)).padding(vertical = 4.dp)) {
        Text(shortDate(date), color = Gold, style = MaterialTheme.typography.labelMedium)
        Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun WeekSheet(vault: Vault, current: LocalDate, planner: DayPlanner, ledger: Ledger, journal: Journal, close: () -> Unit) {
    val plan = vault.observe(PLAN_KEY, MoneyPlan())
    var start by remember { mutableStateOf(weekStart(current)) }
    val week = remember(start, current, planner, ledger, journal) { weekReview(start, current, planner, ledger, journal) }
    Sheet("Weekly review", close) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ start = start.minusWeeks(1) }) { Icon(Icons.Outlined.ChevronLeft, "Previous week") }
            Text(shortDate(week.start.toString()) + " – " + shortDate(week.end.toString()), Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall)
            IconButton({ start = start.plusWeeks(1) }, enabled = start < weekStart(current)) {
                Icon(Icons.Outlined.ChevronRight, "Next week")
            }
        }

        Label("Tasks")
        Text("${week.finished.size} done · ${week.open.size} still open", style = MaterialTheme.typography.titleMedium)
        week.finished.forEach { Text("✓ " + it.title, color = Mint, style = MaterialTheme.typography.bodyMedium) }
        week.open.forEach { Text("○ " + it.task.title, color = Muted, style = MaterialTheme.typography.bodyMedium) }

        HorizontalDivider(color = LineTone)
        Label("Money")
        ValueRow("Spent", money(week.flow.expenses), if (week.previous.expenses <= 0) "No spending recorded the week before" else {
            val change = week.flow.expenses - week.previous.expenses
            money(abs(change)) + (if (change > 0) " more" else " less") + " than the week before"
        })
        ValueRow("Income", money(week.flow.income), "Transfers excluded")
        week.flow.byCategory.toList().sortedByDescending { it.second }.take(3).forEach { (category, amount) ->
            ValueRow(category, money(amount), "This week")
        }

        if (plan.budgets.isNotEmpty()) {
            val day = minOf(week.end, current)
            val month = YearMonth.from(day)
            val lines = remember(plan, ledger, day) { plan.budgetLines(ledger.flowBetween(month.atDay(1), day)) }
            HorizontalDivider(color = LineTone)
            Label("Month budget by " + shortDate(day.toString()))
            lines.forEach { ValueRow(it.category, if (it.left < 0) money(-it.left) + " over" else money(it.left) + " left",
                money(it.spent) + " of " + money(it.limit)) }
        }
        if (start == weekStart(current)) {
            if (plan.goals.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                Label("Goals now")
                plan.goals.forEach { goal ->
                    val saved = goal.savedIn(ledger)
                    ValueRow(goal.name, saved?.let { "${(it * 100 / goal.target).coerceIn(0.0, 100.0).toInt()}%" } ?: "—",
                        saved?.let { money(it) + " of " + money(goal.target) } ?: "Balance unavailable")
                }
            }
            val bills = plan.billsDue(current.plusDays(7))
            if (bills.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                Label("Bills ahead")
                bills.forEach { ValueRow(it.bill.name, money(it.bill.amount, it.bill.currency), dueLabel(it.date, current)) }
            }
        }

        HorizontalDivider(color = LineTone)
        Label("Journal")
        if (week.notes.isEmpty()) Text("No entries this week.", color = Muted)
        week.notes.forEach { (date, text) -> NoteRow(date, text) }
    }
}
