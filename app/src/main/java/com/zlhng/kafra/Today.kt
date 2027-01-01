package com.zlhng.kafra

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val longDay = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)
private val shortDay = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val monthName = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)

private fun pickDate(context: Context, date: LocalDate, change: (LocalDate) -> Unit) {
    DatePickerDialog(context, { _, year, month, day ->
        change(LocalDate.of(year, month + 1, day))
    }, date.year, date.monthValue - 1, date.dayOfMonth).show()
}

private fun pickTime(context: Context, value: String, change: (String) -> Unit) {
    val time = runCatching { LocalTime.parse(value) }.getOrDefault(LocalTime.of(9, 0))
    TimePickerDialog(context, { _, hour, minute ->
        change(LocalTime.of(hour, minute).toString())
    }, time.hour, time.minute, true).show()
}

internal fun notificationSettings(context: Context) {
    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
}

@Composable
fun TodayScreen(vault: Vault) {
    val context = LocalContext.current
    val plan = vault.observe(PLANNER_KEY, DayPlanner())
    var current by remember { mutableStateOf(today()) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val date = picked?.let { LocalDate.parse(it) } ?: current
    var editing by remember { mutableStateOf<PlannerTask?>(null) }
    var preferences by rememberSaveable { mutableStateOf(false) }
    var upcomingOpen by rememberSaveable { mutableStateOf(false) }
    var permitted by remember { mutableStateOf(remindersAllowed(context)) }
    val hidden = LocalHidden.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permitted = remindersAllowed(context)
        if (permitted) scheduleToday(context)
        else Toast.makeText(context, "Turn on Kafra notifications in Android settings for reminders.", Toast.LENGTH_LONG).show()
    }
    LifecycleResumeEffect(context) {
        current = today()
        permitted = remindersAllowed(context)
        if (permitted) scheduleToday(context)
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            current = today()
        }
    }
    fun reschedule(request: Boolean = false) {
        if (!request || permitted) scheduleToday(context)
        else if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else notificationSettings(context)
    }
    fun select(day: LocalDate) { picked = day.takeUnless { it == current }?.toString() }

    val occurrences = remember(plan, date, current) { plan.agenda(date, current) }
    val upcoming = remember(plan, current) { plan.upcoming(current) }
    val byId = occurrences.associateBy { it.task.id }
    val agenda = occurrences.map { AgendaTask(it.task.id, if (it.date < date) "" else it.task.time) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            PageTitle("Today", current.format(longDay)) {
                IconButton(onClick = { preferences = true }) {
                    Icon(
                        if (plan.morningEnabled && permitted) Icons.Outlined.NotificationsActive
                        else Icons.Outlined.NotificationsNone,
                        "Briefing reminders", tint = Gold
                    )
                }
            }
        }
        item {
            TodayBriefing(vault, current, plan, permitted) { preferences = true }
        }
        item {
            SectionTitle("Agenda", if (hidden) null else "Add task") {
                editing = PlannerTask("", date.toString())
            }
        }
        item {
            Panel {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { select(date.minusDays(1)) }) {
                        Icon(Icons.Outlined.ChevronLeft, "Previous day")
                    }
                    TextButton(
                        onClick = { pickDate(context, date, ::select) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(date.format(shortDay), style = MaterialTheme.typography.titleSmall)
                    }
                    IconButton(onClick = { select(date.plusDays(1)) }) {
                        Icon(Icons.Outlined.ChevronRight, "Next day")
                    }
                }
                if (hidden) {
                    Text("Agenda hidden", color = Muted)
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val count = occurrences.count { !it.done }
                        val overdue = occurrences.count { it.date < date }
                        Text(
                            buildString {
                                append(if (count == 1) "1 open task" else "$count open tasks")
                                if (overdue > 0) append("  ·  $overdue overdue")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (overdue > 0) Coral else Muted,
                            modifier = Modifier.weight(1f)
                        )
                        if (date != current) {
                            TextButton(onClick = { select(current) }) { Text("Today") }
                        } else Label("MYT")
                    }
                    CalendarAgenda(vault, date, agenda) { row ->
                        byId[row.id]?.let { occurrence ->
                            PlannerRow(occurrence, date, onOpen = { editing = occurrence.task }) {
                                vault.update(PLANNER_KEY, DayPlanner()) { it.toggle(occurrence) }
                                reschedule()
                            }
                        }
                    }
                    if (upcoming.isNotEmpty()) {
                        HorizontalDivider(color = LineTone)
                        TextButton(onClick = { upcomingOpen = true }) {
                            Text("Upcoming tasks (${upcoming.size})")
                            Icon(Icons.Outlined.ChevronRight, null)
                        }
                    }
                }
            }
        }
        if (!hidden) {
            item { JournalPanel(vault, date, current, plan) }
            item {
                GooglePanel(vault) { subject ->
                    select(current)
                    editing = PlannerTask(subject, current.toString())
                }
            }
        }
        item { HeadlinesPanel(vault) }
    }
    if (preferences) {
        ReminderSheet(plan, permitted, { preferences = false }) { enabled, time, journal, evening ->
            vault.update(PLANNER_KEY, DayPlanner()) {
                it.copy(morningEnabled = enabled, morningTime = time, journalEnabled = journal, journalTime = evening)
            }
            preferences = false
            reschedule(enabled || journal)
        }
    }
    if (upcomingOpen && !hidden) {
        Sheet("Upcoming tasks", { upcomingOpen = false }) {
            upcoming.forEach { row ->
                Row(Modifier.fillMaxWidth().clickable {
                    select(row.date)
                    upcomingOpen = false
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.task.title)
                        Text(
                            "${row.date.format(shortDay)}  ·  ${row.task.time.ifEmpty { "All day" }}",
                            color = Muted, style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Icon(Icons.Outlined.ChevronRight, "Go to date", tint = Gold)
                }
            }
        }
    }
    if (!hidden) editing?.let { item ->
        TaskSheet(item, plan.tasks.any { it.id == item.id }, { editing = null }) { result ->
            vault.update(PLANNER_KEY, DayPlanner()) { old ->
                val remaining = old.tasks.filterNot { it.id == item.id }
                old.copy(tasks = if (result == null) remaining else remaining + result)
            }
            if (result != null && result.due != item.due) select(LocalDate.parse(result.due))
            editing = null
            reschedule(result?.remind == true)
        }
    }
}

@Composable
private fun TodayBriefing(
    vault: Vault, current: LocalDate, plan: DayPlanner, permitted: Boolean, preferences: () -> Unit
) {
    val ledger = vault.observe("ledger", Ledger())
    val wealthPlan = vault.observe(PLAN_KEY, MoneyPlan())
    val hidden = LocalHidden.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val month = YearMonth.from(current).toString()
    val latest = remember(ledger) { ledger.latest().sortedByDescending { it.date } }
    val rows = remember(ledger, current) {
        ledger.classified().filter { it.date.startsWith(month) && it.date <= current.toString() }
    }
    val flow = remember(ledger, rows) { ledger.flow(rows) }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.WbSunny, null, tint = Gold, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(9.dp))
            Label("Daily briefing")
            Spacer(Modifier.weight(1f))
            Text(
                if (!plan.morningEnabled) "Off" else if (!permitted) "Enable ${plan.morningTime}" else "${plan.morningTime} MYT",
                color = Gold, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clickable(onClick = preferences).padding(vertical = 6.dp)
            )
        }
        if (hidden) {
            Text("Financial details hidden", color = Muted)
        } else {
            Text(remember(ledger, wealthPlan, current) { ledger.briefing(wealthPlan.debts) }, style = MaterialTheme.typography.bodyLarge)
            if (rows.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                val cash = flow.income - flow.expenses
                Label("${current.format(monthName)} cash flow")
                Text(money(cash), color = if (cash < 0) Coral else Mint, style = MaterialTheme.typography.headlineSmall)
                Text(
                    "In ${money(flow.income)}   ·   Out ${money(flow.expenses)}",
                    color = Muted, style = MaterialTheme.typography.bodySmall
                )
                if (rows.any { !it.transfer && ledger.myr(it.amount, it.currency) == null }) {
                    Text("Excludes transactions with missing FX rates.", color = Coral, style = MaterialTheme.typography.bodySmall)
                }
            }
            val over = wealthPlan.budgetLines(flow).filter { it.left < 0 }
            if (over.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                Label("Over budget")
                over.forEach {
                    Text("${it.category} · ${money(-it.left)} over", color = Coral, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val due = wealthPlan.billsDue(current.plusDays(7))
            if (due.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                Label("Bills this week")
                due.forEach {
                    Text("${it.bill.name} · ${money(it.bill.amount, it.bill.currency)} · ${dueLabel(it.date, current)}",
                        color = if (it.date < current) Coral else Ink, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val renewals = vault.observe("ai", AiHistory()).renewals(current)
            if (renewals.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                Label("Upcoming AI bills")
                renewals.forEach { item ->
                    Text("${item.provider} · ${if (item.nextBill == current.toString()) "Due today" else shortDate(item.nextBill)}",
                        style=MaterialTheme.typography.bodyMedium, color=Gold)
                }
            }
            if (latest.isNotEmpty()) {
                HorizontalDivider(color = LineTone)
                Row(
                    Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val updated = latest.count { it.date == current.toString() }
                    Text("$updated of ${latest.size} accounts updated today", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        "Account dates", tint = Gold)
                }
                if (expanded) latest.forEach { account ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${account.provider} · ${account.name}", Modifier.weight(1f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Text(account.date, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeadlinesPanel(vault: Vault) {
    val context = LocalContext.current
    val headlines = todayHeadlines(vault).take(3)
    Panel {
        Label("Markets & headlines")
        if (headlines.isEmpty()) Text("Refresh the feeds in Discover for headlines.", color = Muted)
        headlines.forEachIndexed { index, (title, url) ->
            if (index > 0) HorizontalDivider(color = LineTone)
            Row(Modifier.fillMaxWidth().clickable {
                val uri = Uri.parse(url)
                if (uri.scheme == "https" || uri.scheme == "http") {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure {
                        Toast.makeText(context, "No browser available.", Toast.LENGTH_SHORT).show()
                    }
                }
            }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Outlined.OpenInNew, "Open article", tint = Gold, modifier = Modifier.size(17.dp))
            }
        }
    }
}

@Composable
private fun PlannerRow(occurrence: TaskOccurrence, date: LocalDate, onOpen: () -> Unit, onCheck: () -> Unit) {
    val task = occurrence.task
    val overdue = occurrence.date < date
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = occurrence.done, onCheckedChange = { onCheck() },
            modifier = Modifier.semantics { contentDescription = task.title })
        Column(Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 4.dp)) {
            Text(task.title, color = if (occurrence.done) Muted else Ink,
                textDecoration = if (occurrence.done) TextDecoration.LineThrough else null,
                style = MaterialTheme.typography.bodyLarge)
            val label = buildList {
                if (overdue) add("Due ${occurrence.date.format(dayMonth)}")
                add(task.time.ifEmpty { "All day" })
                if (task.priority != TaskPriority.NORMAL) add("${task.priority.label} priority")
                if (task.repeat != TaskRepeat.ONCE) add(task.repeat.label)
            }
            Text(label.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
                color = when {
                    occurrence.done -> Muted
                    overdue -> Coral
                    task.priority == TaskPriority.HIGH -> Gold
                    else -> Muted
                })
        }
        if (task.remind && !occurrence.done) Icon(
            Icons.Outlined.NotificationsNone, "Reminder set", tint = Muted, modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ReminderSheet(
    plan: DayPlanner, permitted: Boolean, close: () -> Unit, save: (Boolean, String, Boolean, String) -> Unit
) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(plan.morningEnabled) }
    var time by remember { mutableStateOf(plan.morningTime) }
    var journal by remember { mutableStateOf(plan.journalEnabled) }
    var evening by remember { mutableStateOf(plan.journalTime) }
    Sheet("Daily reminders", close) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Morning briefing", Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        if (enabled) {
            OutlinedButton(onClick = { pickTime(context, time) { time = it } }, Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Schedule, null)
                Spacer(Modifier.width(8.dp))
                Text("$time Malaysia time")
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Evening journal", Modifier.weight(1f))
            Switch(checked = journal, onCheckedChange = { journal = it })
        }
        if (journal) {
            OutlinedButton(onClick = { pickTime(context, evening) { evening = it } }, Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Schedule, null)
                Spacer(Modifier.width(8.dp))
                Text("$evening Malaysia time")
            }
        }
        Text(
            "Reminders keep balances, message subjects and task names private. Android may delay alerts to save battery.",
            color = Muted, style = MaterialTheme.typography.bodyMedium
        )
        if (!permitted) {
            Text("Notifications are off for Kafra.", color = Coral, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { notificationSettings(context) }) { Text("Android notification settings") }
        }
        Button(onClick = { save(enabled, time, journal, evening) }, Modifier.fillMaxWidth()) {
            Text(if ((enabled || journal) && !permitted) "Enable notifications" else "Save reminders")
        }
    }
}

@Composable
internal fun TaskSheet(
    task: PlannerTask, existing: Boolean, close: () -> Unit, save: (PlannerTask?) -> Unit
) {
    val context = LocalContext.current
    var draft by remember(task.id) { mutableStateOf(task) }
    var deleting by remember { mutableStateOf(false) }
    val repeats = draft.repeat != TaskRepeat.ONCE
    val due = LocalDate.parse(draft.due)
    val first = draft.onOrAfter(due) ?: due
    val title = when {
        !existing -> "Add task"
        task.repeat != TaskRepeat.ONCE -> "Edit recurring task"
        else -> "Edit task"
    }
    Sheet(title, close) {
        Field(draft.title, { draft = draft.copy(title = it) }, "Task", Modifier.fillMaxWidth())
        Label(if (repeats) "Starts" else "Deadline")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                pickDate(context, due) { draft = draft.copy(due = it.toString()) }
            }, modifier = Modifier.weight(1f)) {
                Text(due.format(shortDay))
            }
            OutlinedButton(onClick = {
                pickTime(context, draft.time) { draft = draft.copy(time = it) }
            }) {
                Text(if (draft.time.isEmpty()) "Set time" else "${draft.time} MYT")
            }
        }
        if (draft.time.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { draft = draft.copy(time = "", remind = false) }) {
                    Text("Make all day")
                }
                Spacer(Modifier.weight(1f))
                Text("Remind me", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(8.dp))
                Switch(checked = draft.remind, onCheckedChange = { draft = draft.copy(remind = it) })
            }
            if (draft.remind) {
                Text("A private alert around the selected time in Malaysia.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        } else {
            Text("Set a time to add a reminder.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Label("Priority")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskPriority.entries.forEach { item ->
                Tag(item.label, draft.priority == item) { draft = draft.copy(priority = item) }
            }
        }
        Label("Repeat")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskRepeat.entries.forEach { item ->
                Tag(item.label, draft.repeat == item) { draft = draft.copy(repeat = item) }
            }
        }
        if (first != due) {
            Text("Starts on ${first.format(shortDay)}.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (existing && task.repeat != TaskRepeat.ONCE) {
            Text("Changes apply to the whole series. Check a task in the agenda to finish one occurrence.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (deleting) {
            Text(if (task.repeat == TaskRepeat.ONCE) "Delete this task?" else "Delete all occurrences of this task?")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = { deleting = false }) { Text("Cancel") }
                TextButton(onClick = { save(null) }) { Text("Delete", color = Coral) }
            }
        } else {
            Button(onClick = {
                save(draft.copy(
                    title = draft.title.trim(),
                    due = first.toString(),
                    remind = draft.remind && draft.time.isNotEmpty()
                ))
            }, modifier = Modifier.fillMaxWidth(), enabled = draft.title.isNotBlank()) {
                Text(if (existing) "Save changes" else "Add task")
            }
            if (existing) TextButton(onClick = { deleting = true }) {
                Text(if (task.repeat == TaskRepeat.ONCE) "Delete task" else "Delete series", color = Coral)
            }
        }
    }
}
