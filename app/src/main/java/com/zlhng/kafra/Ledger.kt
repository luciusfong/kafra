package com.zlhng.kafra

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs

@Serializable
data class Ledger(
    val accounts: List<Balance> = emptyList(),
    val entries: List<Entry> = emptyList(),
    val rates: Map<String, Double> = emptyMap(),
    val rateDate: String = ""
)

/** One dated valuation. Total already includes cash, positions and their gains. */
@Serializable
data class Balance(
    val provider: String, val name: String, val currency: String, val total: Double, val date: String,
    val holdings: List<Holding> = emptyList(), val cash: Double? = null,
    val id: String = provider + "|" + name + "|" + currency
)

@Serializable
data class Holding(
    val symbol: String, val units: Double, val value: Double, val currency: String, val gain: Double? = null
)

/** Entries explain cash flow. They never modify a reported account valuation. */
@Serializable
data class Entry(
    val provider: String, val date: String, val description: String, val amount: Double,
    val currency: String = "MYR", val category: String = "Other",
    val id: String = UUID.randomUUID().toString(), val transfer: Boolean = false,
    val accountId: String = "", val reviewed: Boolean = false
)

fun Ledger.withBalances(items: List<Balance>): Ledger =
    copy(accounts = (accounts + items).associateBy { it.id to it.date }.values.toList())

fun Ledger.withEntries(items: List<Entry>): Ledger =
    copy(entries = (entries + items).associateBy { it.id }.values.toList())

fun Vault.recordBalances(items: List<Balance>) = update("ledger", Ledger()) { it.withBalances(items) }
fun Vault.recordEntries(items: List<Entry>) = update("ledger", Ledger()) { it.withEntries(items) }

/** One most recent observation per account, even after importing an older statement. */
fun Ledger.latest(): List<Balance> = accounts.groupBy { it.id }.values.map { rows -> rows.maxBy { it.date } }

/** Transactions can be imported without a closing balance. Never invent a zero valuation for them. */
internal data class ActivityAccount(val provider: String, val name: String, val currency: String, val id: String)
internal fun Balance.asAccount() = ActivityAccount(provider, name, currency, id)

internal fun Ledger.activityAccounts(): List<ActivityAccount> {
    val labels = latest().associateTo(linkedMapOf()) { it.id to it.asAccount() }
    for (e in entries) {
        if (e.accountId.isBlank() || e.accountId in labels) continue
        val parts = e.accountId.split('|')
        val label = if (parts.size == 3) parts[1] else "Activity"
        val currency = if (parts.size == 3) parts.last() else e.currency
        labels[e.accountId] = ActivityAccount(e.provider, label, currency, e.accountId)
    }
    return labels.values.toList()
}

internal fun Ledger.myr(amount: Double, currency: String): Double? =
    if (currency == "MYR") amount else rates[currency]?.takeIf { it.isFinite() && it > 0 }?.times(amount)

fun Ledger.netWorth(): Double = latest().sumOf { myr(it.total, it.currency) ?: 0.0 }

/** Carry balances and debts forward between observations, keeping FX constant across the chart. */
internal fun Ledger.worthSeries(debts: List<Debt> = emptyList()): List<Pair<String, Double>> {
    val current = mutableMapOf<String, Double>()
    val observed = accounts.map { Triple(it.date, it.id, myr(it.total, it.currency)) } +
        debts.flatMap { debt -> debt.history.map { Triple(it.date, "debt|" + debt.id, myr(-it.amount, debt.currency)) } }
    return observed.groupBy { it.first }.toSortedMap().mapNotNull { (date, items) ->
        items.forEach { (_, id, value) -> if (value != null) current[id] = value else current.remove(id) }
        if (current.isEmpty()) null else date to current.values.sum()
    }
}

val wealthCategories = listOf("Food", "Groceries", "Transport", "Shopping", "Bills", "Health",
    "Entertainment", "Housing", "Travel", "Education", "Fees", "Salary", "Interest", "Dividend", "Other")

private val rules = listOf(
    "Salary" to "salary|payroll|gaji",
    "Interest" to "interest|faedah",
    "Dividend" to "dividend|distribution",
    "Fees" to "fees?|commission|service charge|stamp duty",
    "Transport" to "toll|parking|petronas|shell|grabcar|rapidkl|mrt|lrt|fuel",
    "Groceries" to "grocer(?:y|ies)?|jaya grocer|lotus|supermarket|99 speedmart|aeon|mydin",
    "Food" to "food|grabfood|foodpanda|starbucks|restaurant|restoran|cafe|coffee|mcdonald|kfc",
    "Health" to "clinic|klinik|pharmacy|hospital|medical|dental",
    "Shopping" to "shopee|lazada|zalora|uniqlo",
    "Bills" to "electricity|water bill|unifi|tnb|tenaga nasional|maxis|celcom|digi|internet",
    "Housing" to "rent|rental|mortgage",
    "Education" to "tuition|university|school",
    "Travel" to "airasia|hotel|flight|agoda",
    "Entertainment" to "netflix|spotify|cinema|gsc"
).map { (category, words) -> category to Regex("""\b($words)\b""", RegexOption.IGNORE_CASE) }

fun guessCategory(description: String): String =
    rules.firstOrNull { it.second.containsMatchIn(description) }?.first ?: "Other"

private val ownMovement = Regex(
    """\b(own account|between accounts|internal transfer|self transfer|tng|touch ['’]?n[ '’]? go|ewallet|ibkr|interactive brokers|moomoo|public mutual|currency exchange|currency conversion|converted (?:to|from)|fx conversion)\b""",
    RegexOption.IGNORE_CASE
)
private val movement = Regex("""\b(top[- ]?up|reload|deposit|funding|withdrawal|transfer|duitnow|cash in|cash out|redemption|investment)\b""", RegexOption.IGNORE_CASE)
private val investmentProvider = Regex("""\b(public mutual|ibkr|moomoo|interactive brokers)\b""", RegexOption.IGNORE_CASE)
private val exchange = Regex("""\b(fx|exchanged?|converted|conversion)\b""", RegexOption.IGNORE_CASE)
private val fee = Regex("""\b(fees?|commission|service charge|stamp duty)\b""", RegexOption.IGNORE_CASE)

fun likelyTransfer(description: String): Boolean {
    val s = description.lowercase()
    if (fee.containsMatchIn(s)) return false
    return ownMovement.containsMatchIn(s) && (movement.containsMatchIn(s) ||
        exchange.containsMatchIn(s) || ("subscription" in s && investmentProvider.containsMatchIn(s)) ||
        "own account" in s || "between accounts" in s)
}

// Equal amounts alone are weak evidence. In particular, a payroll deposit must not
// cancel a card purchase or transfer fee of the same amount in another account.
private fun Entry.possibleMovement(): Boolean {
    if (reviewed || transfer) return transfer
    if (category == "Fees" || category == "Salary" || fee.containsMatchIn(description)) return false
    return movement.containsMatchIn(description) || exchange.containsMatchIn(description) ||
        likelyTransfer(description)
}

/** One-to-one matching across accounts. A review always takes precedence over inference. */
internal fun Ledger.classified(): List<Entry> {
    val matched = mutableSetOf<String>()
    val pending = entries.filter { it.possibleMovement() }
    val incoming = pending.filter { it.amount > 0 }.groupBy { it.date }
    for (debit in pending.filter { it.amount < 0 }.sortedBy { it.date }) {
        val date = runCatching { LocalDate.parse(debit.date) }.getOrNull() ?: continue
        val match = sequenceOf(0L, 1L, -1L, 2L, -2L, 3L, -3L)
            .flatMap { incoming[date.plusDays(it).toString()].orEmpty().asSequence() }
            .firstOrNull { credit ->
                if (credit.id in matched) return@firstOrNull false
                if (debit.currency == credit.currency) {
                    val different = debit.provider != credit.provider ||
                        (debit.accountId.isNotBlank() && credit.accountId.isNotBlank() && debit.accountId != credit.accountId)
                    different && abs(credit.amount + debit.amount) < 0.005
                } else {
                    val sent = myr(-debit.amount, debit.currency) ?: return@firstOrNull false
                    val got = myr(credit.amount, credit.currency) ?: return@firstOrNull false
                    (exchange.containsMatchIn(debit.description) || exchange.containsMatchIn(credit.description)) &&
                        abs(sent - got) <= 0.03 * sent
                }
            } ?: continue
        matched += match.id
        matched += debit.id
    }
    return entries.map {
        if (!it.reviewed && !it.transfer && (it.id in matched || likelyTransfer(it.description)))
            it.copy(transfer = true) else it
    }
}

internal data class CashFlow(val income: Double, val expenses: Double, val byCategory: Map<String, Double>)

internal fun Ledger.flow(rows: List<Entry>): CashFlow {
    var income = 0.0
    val byCategory = mutableMapOf<String, Double>()
    rows.filterNot { it.transfer }.forEach { entry ->
        val amount = myr(entry.amount, entry.currency) ?: return@forEach
        if (amount >= 0) income += amount
        else byCategory[entry.category] = byCategory.getOrDefault(entry.category, 0.0) - amount
    }
    return CashFlow(income, byCategory.values.sum(), byCategory)
}

fun Ledger.spending(month: String): Double = flow(classified().filter { it.date.startsWith(month) }).expenses

internal fun Ledger.briefing(debts: List<Debt> = emptyList()): String {
    if (accounts.isEmpty() && entries.isEmpty()) return "Add your accounts in Wealth to see your daily recap."
    val yesterday = today().minusDays(1).toString()
    val rows = classified().filter { it.date == yesterday }
    val series = worthSeries(debts)
    val now = series.lastOrNull()
    val prior = series.lastOrNull { it.first < yesterday }
    val missing = latest().any { myr(it.total, it.currency) == null } || rows.any { myr(it.amount, it.currency) == null } ||
        debts.any { myr(1.0, it.currency) == null }
    return buildString {
        if (rows.isEmpty()) append("No transactions recorded yesterday.")
        else append("Yesterday’s spending ${money(flow(rows).expenses)}.")
        if (now != null) {
            append(" Net worth ${money(now.second)} as of ${now.first}.")
            if (prior != null && now.first >= yesterday) {
                val change = now.second - prior.second
                append(" ${if (change >= 0) "Up" else "Down"} ${money(abs(change))} since ${prior.first}.")
            }
        }
        if (missing) append(" Totals exclude missing FX rates.")
    }
}
