package com.zlhng.kafra

import android.app.DatePickerDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.util.Currency
import java.util.Locale
import kotlin.math.abs

internal fun Double?.asText() = this?.toBigDecimal()?.stripTrailingZeros()?.toPlainString().orEmpty()
internal fun String.number() = trim().toBigDecimalOrNull()?.toDouble()?.takeIf { it.isFinite() && abs(it) < 1e16 }
internal fun String.validCurrency() = length == 3 && runCatching { Currency.getInstance(this) }.isSuccess

@Composable
internal fun Amount(value: String, label: String, modifier: Modifier = Modifier, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 32) change(it) }, modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
internal fun CurrencyCode(value: String, change: (String) -> Unit) {
    Field(value, { change(it.trim().uppercase(Locale.ROOT).take(3)) }, "Currency · 3 letters")
}

@Composable
internal fun DateRow(value: String, label: String = "Date", change: (String) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Label(label)
        OutlinedButton({
            val day = LocalDate.parse(value)
            DatePickerDialog(context, { _, year, m, d -> change(LocalDate.of(year, m + 1, d).toString()) },
                day.year, day.monthValue - 1, day.dayOfMonth).show()
        }) { Text(shortDate(value)) }
    }
}

@Composable
internal fun ChoiceRow(values: List<String>, selected: String, pick: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { choice -> Tag(choice, choice == selected) { pick(choice) } }
    }
}

@Composable
internal fun DeleteButton(label: String, remove: () -> Unit) {
    var armed by remember { mutableStateOf(false) }
    if (!armed) TextButton({ armed = true }) { Text(label, color = Coral) }
    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ armed = false }) { Text("Cancel") }
        TextButton(remove) { Text("Confirm deletion", color = Coral) }
    }
}

internal fun initialName(provider: String): String = when {
    provider == "Public Mutual" -> "Unit trusts"
    provider in brokers -> "Portfolio"
    provider == "TNG" || provider == "Wise" -> "Wallet"
    else -> "Savings"
}

@Composable
internal fun BalanceForm(vault: Vault, provider: String, original: Balance?, update: Boolean, close: () -> Unit) {
    var name by remember { mutableStateOf(original?.name ?: initialName(provider)) }
    var currency by remember { mutableStateOf(original?.currency ?: if (provider == "IBKR") "USD" else "MYR") }
    var total by remember { mutableStateOf(original?.total.asText()) }
    var cash by remember { mutableStateOf(original?.cash.asText()) }
    var date by remember { mutableStateOf(if (original != null && !update) original.date else today().toString()) }
    val holdings = remember { original?.holdings.orEmpty().toMutableStateList() }
    val isFund = provider == "Public Mutual"
    var editing by remember { mutableStateOf<Int?>(null) }
    val index = editing
    var error by remember { mutableStateOf("") }
    val latest = vault.observe("ledger", Ledger())
    val key = original?.id ?: provider + "|" + name.trim() + "|" + currency
    val existing = latest.accounts.firstOrNull { it.id == key && it.date == date }
    if (index != null) {
        HoldingEditor(holdings.getOrNull(index), currency, isFund, { editing = null }, { holding ->
            if (holding == null) holdings.removeAt(index)
            else if (index == holdings.size) holdings.add(holding) else holdings[index] = holding
            editing = null
        })
        return
    }
    Sheet(if (original == null) "Add account" else if (update) "Update balance" else "Edit balance", close) {
        Label(wealthName(provider))
        if (original == null) {
            Field(name, { name = it.take(64) }, "Account name")
            CurrencyCode(currency) { currency = it }
        } else Text(name + " · " + currency, style = MaterialTheme.typography.titleMedium)
        DateRow(date) { date = it }
        Amount(total, "Total balance · " + currency) { total = it }
        if (provider in brokers || isFund) {
            Text("The total includes all positions and cash.", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (provider in brokers) Amount(cash, "Cash included (optional)") { cash = it }
            SectionTitle(if (isFund) "Funds" else "Holdings", "Add") { editing = holdings.size }
            holdings.forEachIndexed { i, holding ->
                OutlinedButton({ editing = i }, Modifier.fillMaxWidth()) {
                    Text(holding.symbol + " · " + money(holding.value, holding.currency))
                }
            }
            if (holdings.isNotEmpty() && holdings.all { it.currency == currency }) {
                val sum = holdings.sumOf { it.value } + (cash.number() ?: 0.0)
                TextButton({ total = sum.asText() }) { Text("Use calculated total " + money(sum, currency)) }
            }
        }
        if (existing != null && (original == null || update || original.date != date)) {
            Text("An entry exists for this date. Saving replaces that balance and its holdings.", color = Gold)
        }
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val amount = total.number()
            error = when {
                name.isBlank() || '|' in name -> "Enter a name without a vertical bar."
                !currency.validCurrency() -> "Enter a valid currency code."
                LocalDate.parse(date) > today() -> "Choose today or an earlier date."
                amount == null -> "Enter the account total, for example 1234.56."
                cash.isNotBlank() && cash.number() == null -> "Enter a valid cash amount or leave it empty."
                else -> ""
            }
            if (error.isEmpty() && amount != null) {
                val b = Balance(provider, name.trim(), currency, amount, date, holdings.toList(), cash.number(), key)
                vault.update("ledger", Ledger()) { ledger ->
                    val retained = if (!update && original != null) ledger.accounts.filterNot {
                        it.id == original.id && it.date == original.date
                    } else ledger.accounts
                    ledger.copy(accounts = retained).withBalances(listOf(b))
                }
                close()
            }
        }, Modifier.fillMaxWidth()) { Text(if (existing != null) "Replace balance" else "Save balance") }
        if (original != null && !update) DeleteButton("Delete this balance only") {
            vault.update("ledger", Ledger()) { ledger ->
                ledger.copy(accounts = ledger.accounts.filterNot { it.id == original.id && it.date == original.date })
            }
            close()
        }
    }
}

@Composable
private fun HoldingEditor(original: Holding?, base: String, fund: Boolean, close: () -> Unit, save: (Holding?) -> Unit) {
    var symbol by remember { mutableStateOf(original?.symbol.orEmpty()) }
    var units by remember { mutableStateOf(original?.units.asText()) }
    var currency by remember { mutableStateOf(original?.currency ?: base) }
    var value by remember { mutableStateOf(
        (if (fund && original != null && original.units != 0.0) original.value / original.units else original?.value).asText()
    ) }
    var gain by remember { mutableStateOf(original?.gain.asText()) }
    var error by remember { mutableStateOf("") }
    Sheet(if (fund) "Unit trust" else "Holding", close) {
        Field(symbol, { symbol = it.take(64) }, if (fund) "Fund name or code" else "Symbol")
        CurrencyCode(currency) { currency = it }
        Amount(units, "Units") { units = it }
        Amount(value, if (fund) "NAV per unit" else "Market value") { value = it }
        Amount(gain, "Gain or loss (optional)") { gain = it }
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val qty = units.number()
            val price = value.number()
            error = when {
                symbol.isBlank() -> "Enter a name or symbol."
                !currency.validCurrency() -> "Enter a valid currency code."
                qty == null || qty == 0.0 || (fund && qty < 0) -> "Enter valid units."
                price == null || (fund && price < 0) -> "Check the value."
                gain.isNotBlank() && gain.number() == null -> "Enter a signed gain or leave it empty."
                else -> ""
            }
            if (error.isEmpty() && qty != null && price != null) {
                save(Holding(symbol.trim(), qty, if (fund) price * qty else price, currency, gain.number()))
            }
        }, Modifier.fillMaxWidth()) { Text("Apply to balance") }
        if (original != null) DeleteButton("Remove holding") { save(null) }
    }
}

@Composable
internal fun EntryForm(vault: Vault, accounts: List<ActivityAccount>, original: Entry?, account: ActivityAccount?, close: () -> Unit) {
    val initial = account ?: accounts.firstOrNull { it.id == original?.accountId } ?: if (original == null) accounts.firstOrNull() else null
    var selected by remember { mutableStateOf(initial) }
    var provider by remember { mutableStateOf(original?.provider ?: initial?.provider ?: "CIMB") }
    var currency by remember { mutableStateOf(original?.currency ?: initial?.currency ?: "MYR") }
    var description by remember { mutableStateOf(original?.description.orEmpty()) }
    var date by remember { mutableStateOf(original?.date ?: today().toString()) }
    var amount by remember { mutableStateOf(original?.amount?.let { abs(it) }.asText()) }
    var credit by remember { mutableStateOf((original?.amount ?: -1.0) > 0) }
    var transfer by remember { mutableStateOf(original?.transfer) }
    var category by remember { mutableStateOf(original?.category) }
    var error by remember { mutableStateOf("") }
    var showMenu by remember { mutableStateOf(false) }
    Sheet(if (original == null) "Add transaction" else "Edit transaction", close) {
        Box {
            OutlinedButton({ showMenu = true }, Modifier.fillMaxWidth()) {
                Text(wealthName(provider) + selected?.let { " · " + it.name }.orEmpty())
            }
            DropdownMenu(showMenu, { showMenu = false }) {
                accounts.forEach { a ->
                    DropdownMenuItem(text = { Text(a.provider + " · " + a.name + " · " + a.currency) }, onClick = {
                        selected = a
                        provider = a.provider
                        currency = a.currency
                        showMenu = false
                    })
                }
                institutions.filter { source -> accounts.none { it.provider == source } }.forEach {
                    DropdownMenuItem(text = { Text(wealthName(it)) }, onClick = {
                        selected = null
                        provider = it
                        currency = if (it == "IBKR") "USD" else "MYR"
                        showMenu = false
                    })
                }
            }
        }
        DateRow(date) { date = it }
        Field(description, { description = it.take(500) }, "Description")
        CurrencyCode(currency) { currency = it }
        ChoiceRow(listOf("Money out", "Money in"), if (credit) "Money in" else "Money out") { credit = it == "Money in" }
        Amount(amount, "Amount · " + currency) { amount = it }
        val excluded = transfer ?: likelyTransfer(description)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Transfer between my accounts", Modifier.weight(1f))
            Switch(excluded, { transfer = it })
        }
        val kind = category ?: guessCategory(description)
        if (!excluded) {
            Label("Category")
            ChoiceRow(wealthCategories, kind) { category = it }
        }
        Text("Transfers are excluded from spending and income. Transactions leave your balance history unchanged.",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        if (error.isNotEmpty()) Text(error, color = Coral)
        Button({
            val number = amount.number()
            error = when {
                description.isBlank() -> "Enter a description."
                !currency.validCurrency() -> "Enter a valid currency code."
                LocalDate.parse(date) > today() -> "Choose today or an earlier date."
                number == null || number <= 0 -> "Enter a positive amount."
                else -> ""
            }
            if (error.isEmpty() && number != null) {
                val a = selected
                val entry = Entry(provider, date, description.trim(), if (credit) number else -number, currency, kind,
                    transfer = excluded, accountId = a?.id ?: provider + "|" + initialName(provider) + "|" + currency,
                    reviewed = transfer != null)
                vault.recordEntries(listOf(if (original == null) entry else entry.copy(id = original.id)))
                close()
            }
        }, Modifier.fillMaxWidth()) { Text("Save transaction") }
        if (original != null) DeleteButton("Delete transaction") {
            vault.update("ledger", Ledger()) { it.copy(entries = it.entries.filterNot { row -> row.id == original.id }) }
            close()
        }
    }
}
