package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class JournalTest {
    private val monday = LocalDate.parse("2026-12-14")
    private val wednesday = monday.plusDays(2)
    private val report = PlannerTask("Send report", monday.toString())
    private val ledger = Ledger(entries = listOf(
        Entry("CIMB", wednesday.toString(), "Lunch", -12.0, category = "Food"),
        Entry("CIMB", wednesday.toString(), "Toll", -20.0, category = "Transport"),
        Entry("CIMB", monday.minusDays(1).toString(), "Shoes", -100.0, category = "Shopping")))

    @Test fun lateWorkCountsOnTheDayItWasTicked() {
        val plan = DayPlanner(tasks = listOf(report))
        val done = plan.toggle(TaskOccurrence(report, monday), wednesday)
        assertTrue(done.finished(monday, monday).isEmpty())
        assertEquals("Send report", done.finished(wednesday, wednesday).single().title)
        assertEquals(plan, done.toggle(TaskOccurrence(report, monday), wednesday))
        // Records from before completion days were kept fall back to the due date.
        val old = DayPlanner(tasks = listOf(report.copy(completed = setOf(monday.toString()))))
        assertEquals(1, old.finished(monday, monday).size)
    }

    @Test fun draftListsWorkCalendarAndSpending() {
        val plan = DayPlanner(tasks = listOf(report)).toggle(TaskOccurrence(report, monday), wednesday)
        val events = listOf(Appointment("14:00", "Buy-off", "Line 2"), Appointment("", "Leave", ""))
        assertEquals("Done\n- Send report\n\nCalendar\n- All day Leave\n- 14:00 Buy-off\n\n" +
            "Spent RM 32.00\n- Transport RM 20.00\n- Food RM 12.00", journalDraft(wednesday, plan, events, ledger))
        assertEquals("", journalDraft(monday, DayPlanner(), emptyList(), ledger))
    }

    @Test fun entriesAreTrimmedRemovedAndSearchable() {
        val journal = Journal().with(monday, " Fixed the gantry \n").with(wednesday, "Rest day")
        assertEquals("Fixed the gantry", journal.days[monday.toString()])
        assertEquals(listOf(wednesday.toString(), monday.toString()), journal.search("").map { it.first })
        assertEquals(monday.toString(), journal.search("GANTRY").single().first)
        assertEquals(setOf(wednesday.toString()), journal.with(monday, "  ").days.keys)
        assertEquals(journal, json.decodeFromString<Journal>(json.encodeToString(journal)))
    }

    @Test fun weekRunsMondayToSundayAndLeavesFutureTasksOut() {
        assertEquals(monday, weekStart(monday))
        assertEquals(monday, weekStart(monday.plusDays(6)))
        val planner = DayPlanner(tasks = listOf(report, PlannerTask("Old", monday.minusDays(1).toString()),
            PlannerTask("Friday", monday.plusDays(4).toString()), PlannerTask("Call", wednesday.toString())))
            .toggle(TaskOccurrence(report, monday), wednesday)
        val journal = Journal().with(monday.minusDays(1), "Before").with(wednesday, "Middle")
        val week = weekReview(monday, wednesday, planner, ledger, journal)
        assertEquals(listOf("Send report"), week.finished.map { it.title })
        assertEquals(listOf("Call"), week.open.map { it.task.title })
        assertEquals(32.0, week.flow.expenses, 0.001)
        assertEquals(100.0, week.previous.expenses, 0.001)
        assertEquals(listOf("Middle"), week.notes.map { it.second })
    }

    @Test fun eveningReminderIsOptionalAndSkipsWrittenDays() {
        val nine = LocalDateTime.parse("2026-12-14T21:00")
        assertEquals(LocalDateTime.parse("2026-12-15T07:00"), DayPlanner().nextReminder(nine.minusHours(1)))
        val planner = DayPlanner(journalEnabled = true, tasks = listOf(report.copy(time = "21:00", remind = true)))
        assertEquals(nine, planner.nextReminder(nine.minusHours(1)))
        assertEquals("You have a task due and a journal entry to write.", alertText(planner, MoneyPlan(), nine, false))
        assertEquals("You have a task due.", alertText(planner, MoneyPlan(), nine, true))
        assertNull(alertText(planner.copy(tasks = emptyList()), MoneyPlan(), nine, true))
        assertEquals("Open your daily briefing and agenda.", alertText(planner, MoneyPlan(), nine.withHour(7), false))
        val bill = MoneyPlan(bills = listOf(Bill("Rent", 1.0, "2026-12-14")))
        assertEquals("You have a bill to pay.", alertText(planner, bill, nine.withHour(9), false))
    }
}
