package com.zlhng.kafra

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private sealed interface ClaimEdit {
    data class TripEdit(val trip: Trip?) : ClaimEdit
    data class CostEdit(val cost: ClaimCost?) : ClaimEdit
}

private fun range(start: String, end: String) = if (start == end) shortDate(start) else shortDate(start) + " – " + shortDate(end)
private fun days(count: Int) = if (count == 1) "1 day" else "$count days"

@Composable
internal fun ClaimsPanel(vault: Vault) {
    val book = vault.observe(CLAIMS, ClaimBook())
    var openId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    fun change(edit: (ClaimBook) -> ClaimBook) = vault.update(CLAIMS, ClaimBook(), edit)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel {
            ValueRow("Awaiting payment", money(book.sum(ClaimStatus.SUBMITTED)), "Submitted claims")
            ValueRow("Not submitted", money(book.sum(ClaimStatus.DRAFT)), "Draft claims")
            TextButton({ details = true }) { Text("Rates and details") }
        }
        SectionTitle("Work claims", "New claim") { creating = true }
        Panel {
            if (book.claims.isEmpty()) Text("Record trips, mileage, per diem and receipts, then export the claim as a spreadsheet file.",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
            book.claims.sortedWith(compareBy<Claim> { it.status }.thenByDescending { it.period()?.second ?: "9999" }).forEach { claim ->
                ValueRow(claim.title, money(claim.total().total), listOfNotNull(claim.status.label,
                    claim.period()?.let { range(it.first, it.second) }).joinToString(" · ")) { openId = claim.id }
            }
        }
    }
    if (details) ClaimDetails(book, { details = false }) { change(it) }
    if (creating) NewClaim({ creating = false }) { title ->
        val claim = Claim(title, book.rate, book.daily)
        change { it.copy(claims = it.claims + claim) }
        creating = false
        openId = claim.id
    }
    book.claims.firstOrNull { it.id == openId }?.let { claim ->
        ClaimSheet(book, claim, { openId = null }, { edit -> change { it.edit(claim.id, edit) } }) {
            openId = null
            change { it.copy(claims = it.claims.filterNot { row -> row.id == claim.id }) }
        }
    }
}

@Composable
private fun NewClaim(close: () -> Unit, create: (String) -> Unit) {
    val now = today()
    var title by remember { mutableStateOf(now.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " ${now.year} claim") }
    Sheet("New claim", close) {
        Field(title, { title = it.take(64) }, "Claim name")
        Button({ create(title.trim()) }, Modifier.fillMaxWidth(), enabled = title.isNotBlank()) { Text("Create claim") }
    }
}

@Composable
private fun ClaimDetails(book: ClaimBook, close: () -> Unit, save: ((ClaimBook) -> ClaimBook) -> Unit) {
    var rate by remember { mutableStateOf(book.rate.asText()) }
    var daily by remember { mutableStateOf(book.daily.asText()) }
    var employee by remember { mutableStateOf(book.employee) }
    var vehicle by remember { mutableStateOf(book.vehicle) }
    var error by remember { mutableStateOf("") }
    Sheet("Rates and details", close) {
        Amount(rate, "Mileage · MYR per km") { rate = it }
        Amount(daily, "Per diem · MYR per day") { daily = it }
        Field(employee, { employee = it.take(40) }, "Employee ID (optional)")
        Field(vehicle, { vehicle = it.take(20) }, "Vehicle number (optional)")
        Text("New claims and drafts use these rates. Submitted and paid claims keep theirs. Your ID and vehicle appear only in exported claims.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val km = rate.number()
            val day = daily.number()
            error = if (km == null || km < 0 || day == null || day < 0) "Enter both rates, or 0 if one does not apply." else ""
            if (error.isEmpty() && km != null && day != null) {
                save { old ->
                    old.copy(rate = km, daily = day, employee = employee.trim(), vehicle = vehicle.trim(),
                        claims = old.claims.map { if (it.status == ClaimStatus.DRAFT) it.copy(rate = km, daily = day) else it })
                }
                close()
            }
        }, Modifier.fillMaxWidth()) { Text("Save details") }
    }
}

@Composable
private fun ClaimSheet(book: ClaimBook, claim: Claim, close: () -> Unit, change: ((Claim) -> Claim) -> Unit, delete: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(claim to book)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        .use { it.write(latest.first.csv(latest.second).toByteArray()) }
                }.isSuccess
            }
            Toast.makeText(context, if (saved) "Claim exported." else "Could not save the file. Try another folder.", Toast.LENGTH_LONG).show()
        }
    }
    var editing by remember { mutableStateOf<ClaimEdit?>(null) }
    when (val item = editing) {
        is ClaimEdit.TripEdit -> return TripForm(item.trip, { editing = null }) { trip ->
            change { it.copy(trips = it.trips.replace(item.trip, trip) { row -> row.id }) }
            editing = null
        }
        is ClaimEdit.CostEdit -> return CostForm(item.cost, { editing = null }) { cost ->
            change { it.copy(costs = it.costs.replace(item.cost, cost) { row -> row.id }) }
            editing = null
        }
        null -> Unit
    }
    val draft = claim.status == ClaimStatus.DRAFT
    val sum = claim.total()
    Sheet(claim.title, close) {
        Text(money(sum.total), color = Gold, style = MaterialTheme.typography.headlineMedium)
        Text(listOf(claim.status.label, when (claim.status) {
            ClaimStatus.DRAFT -> ""
            ClaimStatus.SUBMITTED -> shortDate(claim.submitted)
            ClaimStatus.PAID -> shortDate(claim.paid)
        }).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
        ValueRow("Mileage", money(sum.mileage), sum.km.asText() + " km at " + money(claim.rate))
        ValueRow("Per diem", money(sum.allowance), days(sum.days) + " at " + money(claim.daily))
        ValueRow("Expenses", money(sum.costs), "Tolls, parking, hotel and other receipts")
        val repeated = book.repeatedDays(claim)
        if (repeated.isNotEmpty()) Text("Per diem for " + repeated.take(3).joinToString { shortDate(it.toString()) } +
            (if (repeated.size > 3) " and ${repeated.size - 3} more days" else "") + " is also in another claim.", color = Coral)

        SectionTitle("Trips", if (draft) "Add trip" else null) { editing = ClaimEdit.TripEdit(null) }
        if (claim.trips.isEmpty()) Text("No trips yet.", color = Muted)
        claim.trips.sortedBy { it.start }.forEach { trip ->
            ClaimRow(trip.place, range(trip.start, trip.end), listOfNotNull("${trip.km.asText()} km".takeIf { trip.km > 0 },
                days(trip.days().size).takeIf { trip.perDiem }).joinToString(" · "), draft) { editing = ClaimEdit.TripEdit(trip) }
        }
        SectionTitle("Receipts", if (draft) "Add expense" else null) { editing = ClaimEdit.CostEdit(null) }
        if (claim.costs.isEmpty()) Text("No expenses yet.", color = Muted)
        claim.costs.sortedBy { it.date }.forEach { cost ->
            ClaimRow(cost.label, shortDate(cost.date), money(cost.amount), draft) { editing = ClaimEdit.CostEdit(cost) }
        }

        HorizontalDivider(color = LineTone)
        when (claim.status) {
            ClaimStatus.DRAFT -> Button({ change { it.moved(ClaimStatus.SUBMITTED, today().toString()) } }, Modifier.fillMaxWidth(),
                enabled = sum.total > 0) { Text("Mark as submitted") }
            ClaimStatus.SUBMITTED -> Button({ change { it.moved(ClaimStatus.PAID, today().toString()) } }, Modifier.fillMaxWidth()) {
                Text("Mark as paid")
            }
            ClaimStatus.PAID -> Unit
        }
        OutlinedButton({
            runCatching { export.launch(claim.title.replace(Regex("[^\\p{L}\\p{N} ._-]"), " ").trim().ifEmpty { "Claim" } + ".csv") }
                .onFailure { Toast.makeText(context, "No app can save files on this phone.", Toast.LENGTH_LONG).show() }
        }, Modifier.fillMaxWidth(), enabled = sum.total > 0) { Text("Export CSV") }
        Text("An exported file is not encrypted. Marking a claim does not send it or add a transaction.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        if (!draft) TextButton({ change { it.moved(ClaimStatus.DRAFT, "") } }) { Text("Reopen to edit") }
        DeleteButton("Delete claim", delete)
    }
}

@Composable
private fun ClaimRow(title: String, detail: String, value: String, editable: Boolean, edit: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(listOf(detail, value).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (editable) TextButton(edit) { Text("Edit") }
    }
}

@Composable
private fun TripForm(original: Trip?, close: () -> Unit, save: (Trip?) -> Unit) {
    var place by remember { mutableStateOf(original?.place.orEmpty()) }
    var purpose by remember { mutableStateOf(original?.purpose.orEmpty()) }
    var start by remember { mutableStateOf(original?.start ?: today().toString()) }
    var end by remember { mutableStateOf(original?.end ?: today().toString()) }
    var km by remember { mutableStateOf(original?.km?.takeIf { it > 0 }.asText()) }
    var perDiem by remember { mutableStateOf(original?.perDiem ?: true) }
    var error by remember { mutableStateOf("") }
    Sheet(if (original == null) "New trip" else "Edit trip", close) {
        Field(place, { place = it.take(100) }, "Place or customer")
        Field(purpose, { purpose = it.take(200) }, "Purpose (optional)")
        DateRow(start, "First day") { start = it; if (end < it) end = it }
        DateRow(end, "Last day") { end = it }
        Amount(km, "Total distance in km") { km = it }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Claim per diem", Modifier.weight(1f))
            Switch(perDiem, { perDiem = it })
        }
        val count = Trip(start, end, place).days().size
        if (perDiem && count > 0) Text(days(count) + ", including travel days and weekends.", color = Muted,
            style = MaterialTheme.typography.bodySmall)
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val distance = if (km.isBlank()) 0.0 else km.number()
            error = when {
                place.isBlank() -> "Enter a place or customer."
                end < start -> "The last day is before the first day."
                LocalDate.parse(start).plusDays(365) < LocalDate.parse(end) -> "A trip can last up to a year."
                distance == null || distance < 0 -> "Enter the distance in km, for example 84.5."
                distance == 0.0 && !perDiem -> "Enter a distance or claim per diem."
                else -> ""
            }
            if (error.isEmpty() && distance != null) {
                val trip = Trip(start, end, place.trim(), distance, perDiem, purpose.trim())
                save(if (original == null) trip else trip.copy(id = original.id))
            }
        }, Modifier.fillMaxWidth()) { Text("Save trip") }
        if (original != null) DeleteButton("Delete trip") { save(null) }
    }
}

@Composable
private fun CostForm(original: ClaimCost?, close: () -> Unit, save: (ClaimCost?) -> Unit) {
    var label by remember { mutableStateOf(original?.label.orEmpty()) }
    var date by remember { mutableStateOf(original?.date ?: today().toString()) }
    var amount by remember { mutableStateOf(original?.amount.asText()) }
    var error by remember { mutableStateOf("") }
    Sheet(if (original == null) "New expense" else "Edit expense", close) {
        val kinds = listOf("Toll", "Parking", "Hotel", "Flight", "Taxi", "Meal")
        ChoiceRow(kinds, label) { label = it }
        Field(label, { label = it.take(100) }, "Expense")
        DateRow(date) { date = it }
        Amount(amount, "Amount · MYR") { amount = it }
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val number = amount.number()
            error = when {
                label.isBlank() -> "Enter what the expense was for."
                number == null || number <= 0 -> "Enter a positive amount."
                else -> ""
            }
            if (error.isEmpty() && number != null) {
                val cost = ClaimCost(date, label.trim(), number)
                save(if (original == null) cost else cost.copy(id = original.id))
            }
        }, Modifier.fillMaxWidth()) { Text("Save expense") }
        if (original != null) DeleteButton("Delete expense") { save(null) }
    }
}
