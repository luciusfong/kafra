package com.zlhng.kafra

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class PlannerTest {
    private val friday = LocalDate.parse("2026-12-11")
    private val monday = friday.plusDays(3)

    @Test fun overdueCarriesOnlyIntoTodayAndCompletingRemovesIt() {
        val single = PlannerTask("Check document", friday.toString())
        val plan = DayPlanner(tasks = listOf(single))
        val old = plan.agenda(monday, monday).single()
        assertEquals(friday, old.date)
        assertTrue(plan.agenda(monday.plusDays(1), monday).isEmpty())
        val done = plan.toggle(old)
        assertTrue(done.agenda(monday, monday).isEmpty())
        assertTrue(done.agenda(friday, monday).single().done)
        assertEquals(plan, done.toggle(old))
    }

    @Test fun recurringTaskUsesOneOccurrenceAndKeepsIndependentCompletion() {
        val task = PlannerTask("Email follow-up", friday.toString(), repeat = TaskRepeat.WEEKLY)
        val plan = DayPlanner(tasks = listOf(task))
        val old = plan.agenda(monday, monday).single()
        val done = plan.toggle(old)
        assertTrue(done.agenda(monday, monday).isEmpty())
        val next = done.agenda(friday.plusDays(7), monday).single()
        assertFalse(next.done)
        val muchLater = monday.plusWeeks(60)
        assertEquals(friday.plusWeeks(60), plan.agenda(muchLater, muchLater).single().date)
    }

    @Test fun weekdaysSkipWeekendEvenWhenFirstDayIsSaturday() {
        val saturday = friday.plusDays(1)
        val weekday = PlannerTask("Stand up", saturday.toString(), repeat = TaskRepeat.WEEKDAYS)
        assertEquals(monday, weekday.onOrAfter(saturday))
        assertTrue(DayPlanner(tasks = listOf(weekday)).agenda(saturday, saturday).isEmpty())
        assertEquals(monday.plusDays(1), weekday.onOrAfter(monday.plusDays(1)))
    }

    @Test fun monthlyClampsWithoutDriftingTheDayOfMonth() {
        val monthly = PlannerTask("Pay bill", "2024-01-31", repeat = TaskRepeat.MONTHLY)
        assertEquals(LocalDate.parse("2024-02-29"), monthly.onOrAfter(LocalDate.parse("2024-02-02")))
        assertEquals(LocalDate.parse("2024-03-31"), monthly.onOrAfter(LocalDate.parse("2024-03-01")))
        assertEquals(LocalDate.parse("2025-02-28"), monthly.onOrAfter(LocalDate.parse("2025-02-01")))
        val day = LocalDate.parse("2024-03-01")
        assertEquals(day.minusDays(1), DayPlanner(tasks = listOf(monthly)).agenda(day, day).single().date)
    }

    @Test fun deadlinesSortByTimeThenPriority() {
        val group = listOf(
            PlannerTask("Review", monday.toString(), "11:00", TaskPriority.NORMAL),
            PlannerTask("Submit", monday.toString(), "11:00", TaskPriority.HIGH),
            PlannerTask("Meet", monday.toString(), "08:00", TaskPriority.LOW),
            PlannerTask("Read", monday.toString()),
            PlannerTask("Overdue", friday.toString(), "16:00")
        )
        val titles = DayPlanner(tasks = group).agenda(monday, monday).map { it.task.title }
        assertEquals(listOf("Overdue", "Read", "Meet", "Submit", "Review"), titles)
    }

    @Test fun reminderUsesNextLocalDayAndSkipsFinishedOrUnscheduledTasks() {
        val start = LocalDateTime.parse("2026-12-14T06:59")
        val seven = start.plusMinutes(1)
        assertEquals(seven, DayPlanner().nextReminder(start))
        assertEquals(seven.plusDays(1), DayPlanner().nextReminder(seven))
        val task = PlannerTask("Call", monday.toString(), "07:30", remind = true)
        val silent = PlannerTask("Prepare", monday.toString(), "07:15")
        val plan = DayPlanner(tasks = listOf(task, silent))
        assertEquals(seven.plusMinutes(30), plan.nextReminder(seven))
        val completed = plan.toggle(TaskOccurrence(task, monday))
        assertEquals(seven.plusDays(1), completed.nextReminder(seven))
        assertNull(completed.copy(morningEnabled = false).nextReminder(start))
    }

    @Test fun remindersCombineAndRestoreFromBackup() {
        val task = PlannerTask("Call", friday.toString(), "07:00", repeat = TaskRepeat.WEEKDAYS, remind = true)
        val plan = DayPlanner(tasks = listOf(task))
        val morning = friday.atTime(7, 0)
        assertEquals(morning, plan.nextReminder(morning.minusSeconds(1)))
        val silent = plan.copy(morningEnabled = false)
        assertEquals(monday.atTime(7, 0), silent.nextReminder(morning))
        val completed = silent.toggle(TaskOccurrence(task, monday))
        assertEquals(monday.plusDays(1).atTime(7, 0), completed.nextReminder(morning))
        assertEquals(completed, Json.decodeFromString<DayPlanner>(Json.encodeToString(completed)))
    }

    @Test fun upcomingOffersOneFutureDatePerTaskAndSkipsCompletedDays() {
        val repeating = PlannerTask("Review", friday.toString(), repeat = TaskRepeat.DAILY)
        val done = PlannerTask("Sent", monday.toString(), completed = setOf(monday.toString()))
        val plan = DayPlanner(tasks = listOf(repeating, done, PlannerTask("Later", monday.toString())))
            .toggle(TaskOccurrence(repeating, friday.plusDays(1)))
        assertEquals(listOf(friday.plusDays(2), monday), plan.upcoming(friday).map { it.date })
    }
}
