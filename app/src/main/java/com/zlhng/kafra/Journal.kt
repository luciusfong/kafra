package com.zlhng.kafra

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

internal const val JOURNAL_KEY = "journal"

/** One free-form entry per ISO date. */
@Serializable
internal data class Journal(val days: Map<String, String> = emptyMap())

internal fun Journal.with(date: LocalDate, text: String): Journal =
    copy(days = if (text.isBlank()) days - date.toString() else days + (date.toString() to text.trim()))

internal fun Journal.search(words: String): List<Pair<String, String>> =
    days.toList().filter { words.isBlank() || it.second.contains(words.trim(), ignoreCase = true) }.sortedByDescending { it.first }

internal data class Finished(val title: String, val date: String)

/** Uses the day a task was ticked. Older records only know the due date. */
internal fun DayPlanner.finished(from: LocalDate, to: LocalDate): List<Finished> = tasks.flatMap { task ->
    task.completed.map { Finished(task.title, task.doneOn[it] ?: it) }
}.filter { it.date >= from.toString() && it.date <= to.toString() }.sortedWith(compareBy({ it.date }, { it.title }))

internal fun Ledger.flowBetween(from: LocalDate, to: LocalDate): CashFlow =
    flow(classified().filter { it.date >= from.toString() && it.date <= to.toString() })

/** A starting point built from recorded activity. Empty when nothing was recorded. */
internal fun journalDraft(date: LocalDate, planner: DayPlanner, events: List<Appointment>, ledger: Ledger): String {
    val done = planner.finished(date, date).map { "- " + it.title }
    val meetings = events.sortedBy { it.time }.map { "- " + it.time.ifBlank { "All day" } + " " + it.title }
    val flow = ledger.flowBetween(date, date)
    val sections = buildList {
        if (done.isNotEmpty()) add("Done\n" + done.joinToString("\n"))
        if (meetings.isNotEmpty()) add("Calendar\n" + meetings.joinToString("\n"))
        if (flow.expenses > 0) add("Spent " + money(flow.expenses) + "\n" + flow.byCategory.toList()
            .sortedByDescending { it.second }.joinToString("\n") { "- " + it.first + " " + money(it.second) })
    }
    return sections.joinToString("\n\n")
}

internal fun weekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

internal data class WeekReview(
    val start: LocalDate, val end: LocalDate, val finished: List<Finished>, val open: List<TaskOccurrence>,
    val flow: CashFlow, val previous: CashFlow, val notes: List<Pair<String, String>>
)

/** Monday to Sunday. Open tasks were due in this week, up to [today], and are still not done. */
internal fun weekReview(start: LocalDate, today: LocalDate, planner: DayPlanner, ledger: Ledger, journal: Journal): WeekReview {
    val end = start.plusDays(6)
    val open = (0L..6L).map { start.plusDays(it) }.filter { it <= today }.flatMap { day ->
        planner.agenda(day, today).filter { it.date == day && !it.done }
    }
    return WeekReview(start, end, planner.finished(start, end), open, ledger.flowBetween(start, end),
        ledger.flowBetween(start.minusDays(7), start.minusDays(1)),
        journal.days.toList().filter { it.first >= start.toString() && it.first <= end.toString() }.sortedBy { it.first })
}
