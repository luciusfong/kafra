package com.zlhng.kafra

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.UUID

internal const val CLAIMS = "claims"

@Serializable
internal enum class ClaimStatus(val label: String) { DRAFT("Draft"), SUBMITTED("Submitted"), PAID("Paid") }

/** Both dates count, so travel days and weekends in between are included. */
@Serializable
internal data class Trip(
    val start: String, val end: String, val place: String, val km: Double = 0.0, val perDiem: Boolean = true,
    val purpose: String = "", val id: String = UUID.randomUUID().toString()
)

@Serializable
internal data class ClaimCost(
    val date: String, val label: String, val amount: Double, val id: String = UUID.randomUUID().toString()
)

/** Amounts are in MYR. Rates are copied in, so a later rate change leaves older claims alone. */
@Serializable
internal data class Claim(
    val title: String, val rate: Double, val daily: Double, val trips: List<Trip> = emptyList(),
    val costs: List<ClaimCost> = emptyList(), val status: ClaimStatus = ClaimStatus.DRAFT,
    val submitted: String = "", val paid: String = "", val id: String = UUID.randomUUID().toString()
)

@Serializable
internal data class ClaimBook(
    val rate: Double = 0.65, val daily: Double = 80.0, val employee: String = "", val vehicle: String = "",
    val claims: List<Claim> = emptyList()
)

internal fun cents(value: BigDecimal): Double = value.setScale(2, RoundingMode.HALF_UP).toDouble()
private fun Double.exact() = BigDecimal.valueOf(this)

internal fun Trip.days(): List<LocalDate> {
    val from = runCatching { LocalDate.parse(start) }.getOrNull() ?: return emptyList()
    val to = runCatching { LocalDate.parse(end) }.getOrNull() ?: return emptyList()
    return generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.take(366).toList()
}

internal fun Claim.mileage(trip: Trip): Double = cents(trip.km.exact() * rate.exact())

/** A day shared by two trips, such as returning and leaving again, is paid once. */
internal fun Claim.allowanceDays(): Set<LocalDate> = trips.filter { it.perDiem }.flatMap { it.days() }.toSet()

internal data class ClaimTotal(val km: Double, val mileage: Double, val days: Int, val allowance: Double, val costs: Double) {
    val total: Double get() = cents(BigDecimal.valueOf(mileage) + BigDecimal.valueOf(allowance) + BigDecimal.valueOf(costs))
}

internal fun Claim.total(): ClaimTotal {
    val days = allowanceDays().size
    return ClaimTotal(
        trips.fold(BigDecimal.ZERO) { sum, trip -> sum + trip.km.exact() }.toDouble(),
        cents(trips.fold(BigDecimal.ZERO) { sum, trip -> sum + mileage(trip).exact() }),
        days, cents(daily.exact() * BigDecimal(days)),
        cents(costs.fold(BigDecimal.ZERO) { sum, cost -> sum + cost.amount.exact() }))
}

internal fun Claim.period(): Pair<String, String>? {
    val dates = trips.flatMap { listOf(it.start, it.end) } + costs.map { it.date }
    return if (dates.isEmpty()) null else dates.min() to dates.max()
}

/** Per diem days that another claim already covers. */
internal fun ClaimBook.repeatedDays(claim: Claim): List<LocalDate> {
    val other = claims.filter { it.id != claim.id }.flatMap { it.allowanceDays() }.toSet()
    return claim.allowanceDays().filter { it in other }.sorted()
}

internal fun ClaimBook.sum(status: ClaimStatus): Double =
    cents(claims.filter { it.status == status }.fold(BigDecimal.ZERO) { sum, claim -> sum + claim.total().total.exact() })

internal fun ClaimBook.edit(id: String, change: (Claim) -> Claim): ClaimBook =
    copy(claims = claims.map { if (it.id == id) change(it) else it })

internal fun Claim.moved(to: ClaimStatus, on: String): Claim = when (to) {
    ClaimStatus.DRAFT -> copy(status = to, submitted = "", paid = "")
    ClaimStatus.SUBMITTED -> copy(status = to, submitted = submitted.ifBlank { on }, paid = "")
    ClaimStatus.PAID -> copy(status = to, paid = on)
}

// Spreadsheets run text that starts with these characters as a formula.
private fun cell(text: String): String {
    val safe = if (text.firstOrNull() in setOf('=', '+', '-', '@', '\t', '\r')) "'$text" else text
    return if (safe.any { it in ",\"\r\n" }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
}

private fun Double.plain() = BigDecimal.valueOf(this).setScale(2, RoundingMode.HALF_UP).toPlainString()

internal fun Claim.csv(book: ClaimBook): String {
    val sum = total()
    val rows = buildList {
        add(listOf("Claim", title))
        if (book.employee.isNotBlank()) add(listOf("Employee ID", book.employee))
        if (book.vehicle.isNotBlank()) add(listOf("Vehicle", book.vehicle))
        add(emptyList())
        add(listOf("Type", "From", "To", "Details", "Purpose", "Quantity", "Rate (MYR)", "Amount (MYR)"))
        trips.sortedBy { it.start }.filter { it.km > 0 }.forEach {
            add(listOf("Mileage (km)", it.start, it.end, it.place, it.purpose, it.km.asText(), rate.asText(), mileage(it).plain()))
        }
        // List each day once, under the first trip that covers it.
        val counted = mutableSetOf<LocalDate>()
        trips.sortedBy { it.start }.filter { it.perDiem }.forEach { trip ->
            val days = trip.days().filter { counted.add(it) }
            if (days.isNotEmpty()) add(listOf("Per diem (days)", days.first().toString(), days.last().toString(), trip.place,
                trip.purpose, days.size.toString(), daily.asText(), cents(BigDecimal(days.size) * BigDecimal.valueOf(daily)).plain()))
        }
        costs.sortedBy { it.date }.forEach { add(listOf("Expense", it.date, it.date, it.label, "", "", "", it.amount.plain())) }
        add(listOf("Total", "", "", "", "", "", "", sum.total.plain()))
    }
    return "\uFEFF" + rows.joinToString("\r\n") { row -> row.joinToString(",", transform = ::cell) } + "\r\n"
}
