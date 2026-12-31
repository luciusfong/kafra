package com.zlhng.kafra

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.ln1p

internal const val PLAN_KEY = "plan"

/** Budgets are monthly MYR limits by spending category and apply to every month. */
@Serializable
internal data class MoneyPlan(
    val budgets: Map<String, Double> = emptyMap(),
    val debts: List<Debt> = emptyList(),
    val goals: List<Goal> = emptyList(),
    val bills: List<Bill> = emptyList()
)

@Serializable
internal data class Owed(val date: String, val amount: Double)

/** Dated amounts owed, stored as positive numbers. They reduce net worth. */
@Serializable
internal data class Debt(
    val name: String, val kind: String, val currency: String = "MYR", val history: List<Owed> = emptyList(),
    val rate: Double? = null, val payment: Double? = null, val id: String = UUID.randomUUID().toString()
) {
    val latest: Owed? get() = history.maxByOrNull { it.date }
}

/** MYR target. A linked account supplies the saved amount in place of the typed one. */
@Serializable
internal data class Goal(
    val name: String, val target: Double, val saved: Double = 0.0, val by: String = "",
    val accountId: String = "", val id: String = UUID.randomUUID().toString()
)

@Serializable
internal enum class BillRepeat(val label: String, val months: Long) {
    MONTHLY("Monthly", 1), QUARTERLY("Quarterly", 3), YEARLY("Yearly", 12), ONCE("Once", 0)
}

/** [due] anchors the schedule. [paid] holds the due dates that were settled. */
@Serializable
internal data class Bill(
    val name: String, val amount: Double, val due: String, val currency: String = "MYR",
    val repeat: BillRepeat = BillRepeat.MONTHLY, val remind: Boolean = true, val lead: Int = 1,
    val paid: Set<String> = emptySet(), val id: String = UUID.randomUUID().toString()
)

internal val debtKinds = listOf("Home loan", "Car loan", "Credit card", "Personal loan", "Study loan", "Pay later", "Other")
internal val budgetCategories = wealthCategories - setOf("Salary", "Interest", "Dividend")
private val spendable = setOf("CIMB", "Maybank", "TNG", "Wise")
private val billAlert: LocalTime = LocalTime.of(9, 0)

// Always count from the anchor, so a bill due on the 31st returns to the 31st after February.
internal fun Bill.dates(): Sequence<LocalDate> {
    val start = runCatching { LocalDate.parse(due) }.getOrNull() ?: return emptySequence()
    return if (repeat == BillRepeat.ONCE) sequenceOf(start)
    else generateSequence(0L) { it + 1 }.map { start.plusMonths(it * repeat.months) }
}

internal fun Bill.unpaid(): Sequence<LocalDate> = dates().filterNot { it.toString() in paid }
internal fun Bill.nextDue(): LocalDate? = unpaid().firstOrNull()

internal fun Bill.markPaid(): Bill = nextDue()?.let { copy(paid = paid + it.toString()) } ?: this
internal fun Bill.lastPaid(): String? = paid.maxOrNull()?.takeIf { it >= due }
internal fun Bill.undoPaid(): Bill = lastPaid()?.let { copy(paid = paid - it) } ?: this

/** A new date or frequency restarts the schedule at the date shown in the form. */
internal fun Bill.rescheduled(next: String, frequency: BillRepeat): Bill {
    val shown = nextDue()?.toString() ?: due
    return if (next == shown && frequency == repeat) this
    else copy(due = next, repeat = frequency, paid = paid.filterTo(mutableSetOf()) { it < next })
}

internal data class BillDue(val bill: Bill, val date: LocalDate)

/** Every unpaid occurrence up to [through], including overdue ones. */
internal fun MoneyPlan.billsDue(through: LocalDate): List<BillDue> = bills.flatMap { bill ->
    bill.unpaid().takeWhile { it <= through }.map { BillDue(bill, it) }.toList()
}.sortedWith(compareBy({ it.date }, { it.bill.name }))

internal fun MoneyPlan.nextReminder(after: LocalDateTime): LocalDateTime? = bills.filter { it.remind }.mapNotNull { bill ->
    bill.unpaid().flatMap { sequenceOf(it.minusDays(bill.lead.toLong()), it) }
        .map { it.atTime(billAlert) }.firstOrNull { it > after }
}.minOrNull()

internal fun nextAlert(planner: DayPlanner, plan: MoneyPlan, after: LocalDateTime): LocalDateTime? =
    listOfNotNull(planner.nextReminder(after), plan.nextReminder(after)).minOrNull()

/** Generic wording for the lock screen. Null when there is nothing left to do. */
internal fun alertText(planner: DayPlanner, plan: MoneyPlan, slot: LocalDateTime, written: Boolean): String? {
    val time = slot.toLocalTime().toString()
    if (planner.morningEnabled && planner.morningTime == time) return "Open your daily briefing and agenda."
    val before = slot.minusSeconds(1)
    val tasksOnly = planner.copy(morningEnabled = false, journalEnabled = false)
    return listOfNotNull(
        "a task due".takeIf { tasksOnly.nextReminder(before) == slot },
        "a bill to pay".takeIf { plan.nextReminder(before) == slot },
        "a journal entry to write".takeIf { planner.journalEnabled && planner.journalTime == time && !written }
    ).ifEmpty { return null }.joinToString(" and ", "You have ", ".")
}

internal fun dueLabel(date: LocalDate, today: LocalDate): String {
    val days = ChronoUnit.DAYS.between(today, date)
    return when {
        days < -1 -> "${-days} days overdue"
        days == -1L -> "1 day overdue"
        days == 0L -> "Due today"
        days == 1L -> "Due tomorrow"
        else -> "Due " + shortDate(date.toString())
    }
}

internal data class BudgetLine(val category: String, val limit: Double, val spent: Double) {
    val left: Double get() = limit - spent
}

internal fun MoneyPlan.budgetLines(flow: CashFlow): List<BudgetLine> = budgets.map { (category, limit) ->
    BudgetLine(category, limit, flow.byCategory[category] ?: 0.0)
}.sortedByDescending { it.spent / it.limit }

/** Bank and wallet cash left after unpaid bills. Null when there is no such account. */
internal data class Cushion(val cash: Double, val bills: Double, val asOf: String, val incomplete: Boolean) {
    val left: Double get() = cash - bills
}

internal fun MoneyPlan.cushion(ledger: Ledger, through: LocalDate): Cushion? {
    val accounts = ledger.latest().filter { it.provider in spendable }
    if (accounts.isEmpty()) return null
    val cash = accounts.map { ledger.myr(it.total, it.currency) }
    val due = billsDue(through).map { ledger.myr(it.bill.amount, it.bill.currency) }
    return Cushion(cash.sumOf { it ?: 0.0 }, due.sumOf { it ?: 0.0 }, accounts.minOf { it.date }, null in cash || null in due)
}

internal fun Ledger.owed(debts: List<Debt>): Double =
    debts.sumOf { debt -> myr(debt.latest?.amount ?: 0.0, debt.currency) ?: 0.0 }

/** Null when a linked account has gone or its exchange rate is missing. */
internal fun Goal.savedIn(ledger: Ledger): Double? = if (accountId.isBlank()) saved
    else ledger.latest().firstOrNull { it.id == accountId }?.let { ledger.myr(it.total, it.currency) }

/** Amount to set aside each month. Null without a future target date or once the goal is met. */
internal fun Goal.monthlyNeeded(saved: Double, today: LocalDate): Double? {
    val end = runCatching { LocalDate.parse(by) }.getOrNull() ?: return null
    if (end <= today || saved >= target) return null
    return (target - saved) / ChronoUnit.MONTHS.between(today, end).coerceAtLeast(1)
}

/** Months to clear a reducing balance at an effective yearly [rate]. Null when it takes over 100 years. */
internal fun payoffMonths(owed: Double, rate: Double, payment: Double): Int? {
    if (owed <= 0) return 0
    if (payment <= 0) return null
    val monthly = rate / 1200
    val months = when {
        monthly <= 0.0 -> owed / payment
        payment <= owed * monthly -> return null
        else -> -ln(1 - monthly * owed / payment) / ln1p(monthly)
    }
    return ceil(months - 1e-9).takeIf { it <= 1200 }?.toInt()
}
