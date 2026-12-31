package com.zlhng.kafra

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import java.util.UUID

internal const val PLANNER_KEY = "planner"

@Serializable
internal enum class TaskPriority(val label: String) { HIGH("High"), NORMAL("Normal"), LOW("Low") }

@Serializable
internal enum class TaskRepeat(val label: String) {
    ONCE("Once"), DAILY("Daily"), WEEKDAYS("Weekdays"), WEEKLY("Weekly"), MONTHLY("Monthly")
}

@Serializable
internal data class PlannerTask(
    val title: String,
    val due: String,
    val time: String = "",
    val priority: TaskPriority = TaskPriority.NORMAL,
    val repeat: TaskRepeat = TaskRepeat.ONCE,
    val remind: Boolean = false,
    val completed: Set<String> = emptySet(),
    val id: String = UUID.randomUUID().toString(),
    // Due date to the day it was ticked. Overdue work is often finished later.
    val doneOn: Map<String, String> = emptyMap()
)

@Serializable
internal data class DayPlanner(
    val tasks: List<PlannerTask> = emptyList(),
    val morningEnabled: Boolean = true,
    val morningTime: String = "07:00",
    val journalEnabled: Boolean = false,
    val journalTime: String = "21:00"
)

// CalendarAgenda only needs a stable key and a sortable time. Empty times are all-day.
data class AgendaTask(val id: String, val time: String)

internal data class TaskOccurrence(val task: PlannerTask, val date: LocalDate) {
    val done: Boolean get() = date.toString() in task.completed
}

internal fun DayPlanner.toggle(occurrence: TaskOccurrence, on: LocalDate = today()): DayPlanner {
    val key = occurrence.date.toString()
    return copy(tasks = tasks.map { task ->
        if (task.id != occurrence.task.id) task
        else if (key in task.completed) task.copy(completed = task.completed - key, doneOn = task.doneOn - key)
        else task.copy(completed = task.completed + key, doneOn = task.doneOn + (key to on.toString()))
    })
}

private fun YearMonth.onDay(day: Int): LocalDate = atDay(minOf(day, lengthOfMonth()))

// Anchor monthly recurrences to the original day, e.g. Jan 31 → Feb 28 → Mar 31.
internal fun PlannerTask.onOrAfter(date: LocalDate): LocalDate? {
    val start = runCatching { LocalDate.parse(due) }.getOrNull() ?: return null
    val from = maxOf(date, start)
    return when (repeat) {
        TaskRepeat.ONCE -> start.takeIf { it >= date }
        TaskRepeat.DAILY -> from
        TaskRepeat.WEEKDAYS -> when (from.dayOfWeek) {
            DayOfWeek.SATURDAY -> from.plusDays(2)
            DayOfWeek.SUNDAY -> from.plusDays(1)
            else -> from
        }
        TaskRepeat.WEEKLY -> from.with(TemporalAdjusters.nextOrSame(start.dayOfWeek))
        TaskRepeat.MONTHLY -> {
            val month = YearMonth.from(from)
            month.onDay(start.dayOfMonth).takeIf { it >= from } ?: month.plusMonths(1).onDay(start.dayOfMonth)
        }
    }
}

private fun PlannerTask.latestDue(date: LocalDate): LocalDate? {
    val start = runCatching { LocalDate.parse(due) }.getOrNull() ?: return null
    if (date < start) return null
    return when (repeat) {
        TaskRepeat.ONCE -> start
        TaskRepeat.DAILY -> date
        TaskRepeat.WEEKDAYS -> when (date.dayOfWeek) {
            DayOfWeek.SATURDAY -> date.minusDays(1)
            DayOfWeek.SUNDAY -> date.minusDays(2)
            else -> date
        }
        TaskRepeat.WEEKLY -> date.with(TemporalAdjusters.previousOrSame(start.dayOfWeek))
        TaskRepeat.MONTHLY -> {
            val month = YearMonth.from(date)
            month.onDay(start.dayOfMonth).takeIf { it <= date } ?: month.minusMonths(1).onDay(start.dayOfMonth)
        }
    }.takeIf { it >= start }
}

// Only today carries overdue work. A recurring task carries until its next occurrence.
internal fun DayPlanner.agenda(date: LocalDate, today: LocalDate): List<TaskOccurrence> =
    tasks.mapNotNull { task ->
        val due = task.latestDue(date) ?: return@mapNotNull null
        val occurrence = TaskOccurrence(task, due)
        occurrence.takeIf { due == date || (date == today && !it.done) }
    }.sortedWith(compareBy({ it.date }, { it.task.time }, { it.task.priority }, { it.task.title }))

private fun parsePlannerTime(time: String): LocalTime? = runCatching { LocalTime.parse(time) }.getOrNull()

private fun PlannerTask.nextIncomplete(from: LocalDate): LocalDate? {
    var date = onOrAfter(from) ?: return null
    while (date.toString() in completed) {
        date = onOrAfter(date.plusDays(1)) ?: return null
    }
    return date
}

internal fun DayPlanner.upcoming(after: LocalDate): List<TaskOccurrence> =
    tasks.mapNotNull { task ->
        task.nextIncomplete(after.plusDays(1))?.let { TaskOccurrence(task, it) }
    }.sortedWith(compareBy({ it.date }, { it.task.time }, { it.task.priority }, { it.task.title }))

internal fun DayPlanner.nextReminder(after: LocalDateTime): LocalDateTime? {
    fun firstDay(time: LocalTime): LocalDate =
        if (time > after.toLocalTime()) after.toLocalDate() else after.toLocalDate().plusDays(1)
    val morning = parsePlannerTime(morningTime)?.takeIf { morningEnabled }?.let { firstDay(it).atTime(it) }
    val journal = parsePlannerTime(journalTime)?.takeIf { journalEnabled }?.let { firstDay(it).atTime(it) }
    val nextTask = tasks.mapNotNull { task ->
        if (!task.remind) return@mapNotNull null
        val time = parsePlannerTime(task.time) ?: return@mapNotNull null
        task.nextIncomplete(firstDay(time))?.atTime(time)
    }.minOrNull()
    return listOfNotNull(morning, journal, nextTask).minOrNull()
}
