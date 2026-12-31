package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class PlanTest {
    private fun day(text: String) = LocalDate.parse(text)
    private val rent = Bill("Rent", 900.0, "2026-01-31")

    @Test fun monthEndBillsReturnToTheirOriginalDay() {
        assertEquals(listOf("2026-01-31", "2026-02-28", "2026-03-31", "2026-04-30"),
            rent.dates().take(4).map { it.toString() }.toList())
        assertEquals(listOf("2026-01-31"), rent.copy(repeat = BillRepeat.ONCE).dates().map { it.toString() }.toList())
        assertEquals(day("2027-01-31"), rent.copy(repeat = BillRepeat.YEARLY).dates().elementAt(1))
        assertNull(rent.copy(due = "invalid").nextDue())
    }

    @Test fun payingAdvancesAndUndoRestoresTheSameOccurrence() {
        val paid = rent.markPaid().markPaid()
        assertEquals(day("2026-03-31"), paid.nextDue())
        assertEquals(day("2026-02-28"), paid.undoPaid().nextDue())
        assertEquals(rent, paid.undoPaid().undoPaid().undoPaid())
        val once = rent.copy(repeat = BillRepeat.ONCE).markPaid()
        assertNull(once.nextDue())
        assertEquals(once, once.markPaid())
    }

    @Test fun reschedulingShowsExactlyTheChosenDate() {
        val paid = rent.markPaid()
        assertSame(paid, paid.rescheduled("2026-02-28", BillRepeat.MONTHLY))
        assertEquals(day("2026-03-05"), paid.rescheduled("2026-03-05", BillRepeat.MONTHLY).nextDue())
        // Moving back onto a settled date reopens it.
        assertEquals(day("2026-01-31"), paid.rescheduled("2026-01-31", BillRepeat.MONTHLY).nextDue())
        assertEquals(day("2026-02-28"), paid.rescheduled("2026-02-28", BillRepeat.YEARLY).nextDue())
    }

    @Test fun billsDueIncludesOverdueAndStopsAtTheWindow() {
        val plan = MoneyPlan(bills = listOf(rent.markPaid(), Bill("Phone", 50.0, "2026-03-10"), Bill("Tax", 10.0, "2026-06-01")))
        assertEquals(listOf("Rent" to "2026-02-28", "Phone" to "2026-03-10", "Rent" to "2026-03-31"),
            plan.billsDue(day("2026-04-05")).map { it.bill.name to it.date.toString() })
        assertEquals("1 day overdue", dueLabel(day("2026-02-28"), day("2026-03-01")))
        assertEquals("Due today", dueLabel(day("2026-03-01"), day("2026-03-01")))
        assertEquals("Due tomorrow", dueLabel(day("2026-03-02"), day("2026-03-01")))
    }

    @Test fun remindBeforeAndOnTheDueDayThenMoveToTheNextOccurrence() {
        val plan = MoneyPlan(bills = listOf(rent.copy(lead = 3)))
        fun next(at: String) = plan.nextReminder(LocalDateTime.parse(at)).toString()
        assertEquals("2026-01-28T09:00", next("2026-01-01T00:00"))
        assertEquals("2026-01-31T09:00", next("2026-01-28T09:00"))
        assertEquals("2026-02-25T09:00", next("2026-01-31T09:00"))
        assertNull(MoneyPlan(bills = listOf(rent.copy(remind = false))).nextReminder(LocalDateTime.parse("2026-01-01T00:00")))
        assertNull(MoneyPlan(bills = listOf(rent.copy(repeat = BillRepeat.ONCE).markPaid()))
            .nextReminder(LocalDateTime.parse("2026-01-01T00:00")))
        assertEquals("2026-01-28T07:00", nextAlert(DayPlanner(), plan, LocalDateTime.parse("2026-01-27T10:00")).toString())
        assertEquals("2026-01-28T09:00", nextAlert(DayPlanner(), plan, LocalDateTime.parse("2026-01-28T07:00")).toString())
        assertNull(nextAlert(DayPlanner(morningEnabled = false), MoneyPlan(), LocalDateTime.parse("2026-01-28T07:00")))
    }

    @Test fun debtsReduceNetWorthFromTheirFirstDate() {
        val ledger = Ledger(rates = mapOf("USD" to 4.0)).withBalances(listOf(
            Balance("CIMB", "Savings", "MYR", 1_000.0, "2026-01-01"), Balance("CIMB", "Savings", "MYR", 1_500.0, "2026-03-01")))
        val debts = listOf(Debt("Car", "Car loan", history = listOf(Owed("2026-03-01", 300.0), Owed("2026-02-01", 400.0))),
            Debt("Card", "Credit card", "USD", listOf(Owed("2026-02-01", 10.0))))
        assertEquals(listOf("2026-01-01" to 1000.0, "2026-02-01" to 560.0, "2026-03-01" to 1160.0), ledger.worthSeries(debts))
        assertEquals(340.0, ledger.owed(debts), 0.001)
        assertEquals(300.0, debts.first().latest!!.amount, 0.0)
    }

    @Test fun budgetsUseCategorisedSpendingAndIgnoreTransfers() {
        val ledger = Ledger(entries = listOf(
            Entry("CIMB", "2026-03-02", "Lunch", -80.0, category = "Food"),
            Entry("CIMB", "2026-03-03", "Dinner", -40.0, category = "Food"),
            Entry("CIMB", "2026-03-04", "Food court savings", -500.0, category = "Food", transfer = true)))
        val lines = MoneyPlan(budgets = mapOf("Transport" to 200.0, "Food" to 100.0)).budgetLines(ledger.flow(ledger.classified()))
        assertEquals(listOf("Food", "Transport"), lines.map { it.category })
        assertEquals(-20.0, lines.first().left, 0.001)
        assertEquals(200.0, lines.last().left, 0.001)
        assertFalse("Salary" in budgetCategories)
    }

    @Test fun cushionCountsOnlyBankAndWalletCash() {
        val ledger = Ledger().withBalances(listOf(
            Balance("CIMB", "Savings", "MYR", 1_000.0, "2026-03-03"), Balance("TNG", "Wallet", "MYR", 50.0, "2026-03-01"),
            Balance("moomoo", "Portfolio", "MYR", 9_000.0, "2026-03-03")))
        val plan = MoneyPlan(bills = listOf(Bill("Loan", 700.0, "2026-03-10"), Bill("Cloud", 5.0, "2026-03-12", "USD")))
        val cushion = plan.cushion(ledger, day("2026-04-02"))!!
        assertEquals(350.0, cushion.left, 0.001)
        assertEquals("2026-03-01", cushion.asOf)
        assertTrue(cushion.incomplete)
        assertNull(plan.cushion(Ledger(), day("2026-04-02")))
    }

    @Test fun goalsTrackLinkedAccountsAndMonthlySavings() {
        val ledger = Ledger().withBalances(listOf(Balance("CIMB", "House", "MYR", 4_000.0, "2026-01-01")))
        val goal = Goal("Down payment", 10_000.0, saved = 1.0, by = "2027-01-01", accountId = "CIMB|House|MYR")
        assertEquals(4_000.0, goal.savedIn(ledger)!!, 0.0)
        assertNull(goal.savedIn(Ledger()))
        assertEquals(1.0, goal.copy(accountId = "").savedIn(Ledger())!!, 0.0)
        assertEquals(500.0, goal.monthlyNeeded(4_000.0, day("2026-01-01"))!!, 0.001)
        assertEquals(6_000.0, goal.monthlyNeeded(4_000.0, day("2026-12-20"))!!, 0.001)
        assertNull(goal.monthlyNeeded(4_000.0, day("2027-01-01")))
        assertNull(goal.monthlyNeeded(10_000.0, day("2026-01-01")))
    }

    @Test fun payoffHandlesInterestAndPaymentsThatAreTooSmall() {
        assertEquals(12, payoffMonths(1_200.0, 0.0, 100.0))
        assertEquals(13, payoffMonths(1_201.0, 0.0, 100.0))
        assertEquals(0, payoffMonths(0.0, 5.0, 100.0))
        // RM300,000 at 4% over 30 years has an instalment of RM1,432.25.
        assertEquals(360, payoffMonths(300_000.0, 4.0, 1_432.25))
        assertNull(payoffMonths(300_000.0, 4.0, 1_000.0))
        assertNull(payoffMonths(100.0, 5.0, 0.0))
    }

    @Test fun planSurvivesStorageAndListEdits() {
        val plan = MoneyPlan(mapOf("Food" to 500.0), listOf(Debt("Car", "Car loan", rate = 4.5, history = listOf(Owed("2026-01-01", 9.0)))),
            listOf(Goal("Trip", 100.0)), listOf(rent.markPaid()))
        assertEquals(plan, json.decodeFromString<MoneyPlan>(json.encodeToString(plan)))
        assertEquals(MoneyPlan(), json.decodeFromString<MoneyPlan>("{}"))
        val other = Bill("Phone", 1.0, "2026-01-01")
        val rows = listOf(rent, other)
        assertEquals(listOf(rent.copy(amount = 1.0), other), rows.replace(rent, rent.copy(amount = 1.0)) { it.id })
        assertEquals(listOf(other), rows.replace(rent, null) { it.id })
        assertEquals(rows, listOf(rent).replace(null, other) { it.id })
    }
}
