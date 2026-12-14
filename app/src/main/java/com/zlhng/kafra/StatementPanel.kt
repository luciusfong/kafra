package com.zlhng.kafra

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
private fun StatementHint(value: String, warning: Boolean = false) {
    Text(value, color = if (warning) Coral else Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun StatementPanel(vault: Vault, provider: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val senderKey = "statements.sender.$provider"
    var senders by remember(provider) { mutableStateOf(vault.read(senderKey, "")) }
    var matches by remember { mutableStateOf<List<MailFile>?>(null) }
    var password by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf<ByteArray?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<StatementData?>(null) }

    fun work(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: StatementProblem) {
                error = e.detail
            } catch (_: Exception) {
                error = "Cannot read this statement. Try another PDF or a UTF-8 CSV."
            } finally {
                busy = false
            }
        }
    }

    fun open(key: String = "", source: suspend () -> ByteArray) = work {
        val bytes = withContext(Dispatchers.IO) { source() }
        try {
            preview = withContext(Dispatchers.IO) { decodeStatement(context, bytes, key) }
            locked = null
        } catch (_: InvalidPasswordException) {
            locked = bytes
            if (key.isNotEmpty()) error = "The password didn’t unlock this PDF."
        } finally {
            if (locked !== bytes) bytes.fill(0)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) open { statementBytes(context, uri) }
    }
    val data = preview
    if (data != null) {
        StatementPreview(vault, provider, data, onClose) { preview = null }
        return
    }

    Sheet("Import · " + wealthName(provider), onClose) {
        if (error.isNotBlank()) StatementHint(error, warning = true)
        val protected = locked
        when {
            busy -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                StatementHint("Reading your selection…")
            }
            protected != null -> {
                StatementHint("This PDF is locked. The password is used on this device and isn’t saved.")
                Field(password, { password = it }, "PDF password", secret = true)
                Button(onClick = {
                    open(password) { protected }
                    password = ""
                }, enabled = password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Unlock PDF") }
                TextButton(onClick = {
                    protected.fill(0)
                    password = ""
                    locked = null
                    error = ""
                }) { Text("Choose another file") }
            }
            else -> {
                StatementHint("Use a text PDF or a CSV with Date, Description, Amount and optional Currency. Review the results before saving.")
                Button(onClick = {
                    picker.launch(arrayOf("application/pdf", "text/csv", "text/plain", "text/tab-separated-values",
                        "application/vnd.ms-excel", "application/octet-stream"))
                }, modifier = Modifier.fillMaxWidth()) { Text("Choose statement") }
                HorizontalDivider(color = LineTone)
                Label("Gmail attachments")
                StatementHint("Connect Gmail in Today. Enter trusted email addresses or exact domains, separated by commas. Verify each sender before opening.")
                Field(senders, { senders = it; matches = null; error = "" }, "Statement senders")
                OutlinedButton(onClick = {
                    work {
                        val filter = senders.split(',', ';').map { it.trim() }.filter(String::isNotEmpty)
                        try {
                            senderFilters(filter)
                        } catch (_: IllegalArgumentException) {
                            throw StatementProblem("Enter 1–12 exact email addresses or domains.")
                        }
                        matches = try {
                            withContext(Dispatchers.IO) { findMailFiles(context, filter) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            throw StatementProblem("Gmail search failed. Check your connection and Gmail access in Today.")
                        }
                        vault.put(senderKey, senders.trim())
                    }
                }, enabled = senders.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Find statements") }
                if (matches?.isEmpty() == true) StatementHint("No matching PDF or CSV attachments.")
                matches.orEmpty().forEach { mail ->
                    Column(Modifier.fillMaxWidth().clickable {
                        open {
                            try {
                                loadMailFile(context, mail)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                throw StatementProblem("Cannot download this attachment. Check Gmail access in Today or choose a file.")
                            }
                        }
                    }.padding(vertical = 8.dp)) {
                        Text(mail.name, color = Gold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        StatementHint(mail.sender + " · " + mail.date)
                    }
                }
            }
        }
    }
}

private const val rowsPerPage = 6

@Composable
private fun StatementPreview(
    vault: Vault, provider: String, data: StatementData, onClose: () -> Unit, otherFile: () -> Unit,
) {
    val ledger = vault.observe("ledger", Ledger())
    val accounts = remember(ledger.accounts, ledger.entries) { ledger.activityAccounts().filter { it.provider == provider } }
    val preferred = accounts.filter { data.currency.isBlank() || it.currency == data.currency }.singleOrNull()
    var name by remember { mutableStateOf(preferred?.name ?: initialName(provider)) }
    var base by remember {
        mutableStateOf(preferred?.currency ?: data.currency.ifBlank { if (provider == "IBKR") "USD" else "MYR" })
    }
    var closing by remember(base) { mutableStateOf(data.closing.takeIf { data.currency.isBlank() || data.currency == base }.orEmpty()) }
    var asOf by remember { mutableStateOf(data.asOf) }
    var includeClosing by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf(data.rows) }
    var editing by remember { mutableIntStateOf(-1) }
    var page by remember { mutableIntStateOf(0) }
    val account = accounts.firstOrNull { it.name == name.trim() && it.currency == base }
    val accountId = account?.id ?: "$provider|" + name.trim() + "|" + base
    val validAccount = name.isNotBlank() && '|' !in name && base.matches(Regex("[A-Z]{3}"))
    val choices = remember(accountId) { mutableStateMapOf<Int, Boolean>() }
    val checked by produceState<List<CheckedLine>?>(null, rows, ledger.entries, accountId, base) {
        value = null
        value = withContext(Dispatchers.Default) { reviewStatement(rows, ledger, provider, accountId, base) }
    }
    val report = checked
    val editingIndex = editing
    if (editingIndex >= 0) {
        StatementEditor(rows.getOrNull(editingIndex) ?: StatementLine(), base, { editing = -1 }) { updated ->
            rows = rows.toMutableList().apply {
                if (editingIndex == size) add(updated) else set(editingIndex, updated)
            }
            choices.remove(editingIndex)
            page = editingIndex / rowsPerPage
            editing = -1
        }
        return
    }

    val date = statementDate(asOf)
    val total = statementAmount(closing)?.toDoubleOrNull()
    val prior = ledger.accounts.find { it.id == accountId && it.date == date }
    val balance = if (includeClosing && date != null && date <= today().toString() && total != null && prior == null) {
        Balance(provider, name.trim(), base, total, date, id = accountId)
    } else null
    fun picked(index: Int, check: CheckedLine) =
        check.selectable && (choices[index] ?: check.includeByDefault)
    val selected = report.orEmpty().mapIndexedNotNull { i, check -> check.entry?.takeIf { picked(i, check) } }
    val maxPage = (rows.size - 1).coerceAtLeast(0) / rowsPerPage
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }

    if (saving) {
        Sheet("Saving statement", {}) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        return
    }
    Sheet("Review · " + wealthName(provider), onClose) {
        StatementHint(data.note)
        if (accounts.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                accounts.forEach { item ->
                    Tag(item.name + " · " + item.currency, item.id == accountId) {
                        name = item.name
                        base = item.currency
                    }
                }
            }
        }
        Field(name, { name = it.take(60) }, "Account name")
        Field(base, { base = it.uppercase(Locale.ROOT).take(3) }, "Account currency")
        if (!validAccount) StatementHint("Use a name without | and a three-letter currency.", true)
        HorizontalDivider(color = LineTone)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Save closing balance", Modifier.weight(1f))
            Switch(includeClosing, { includeClosing = it })
        }
        if (includeClosing) {
            Field(closing, { closing = it }, "Closing balance in $base")
            Field(asOf, { asOf = it }, "Balance date · YYYY-MM-DD")
            if (prior != null) {
                StatementHint("A balance for this date already exists. Edit it in Accounts or turn off this option.", true)
            } else if (balance == null) {
                StatementHint("Enter a valid amount and a date no later than today.", true)
            }
        } else {
            StatementHint("Transactions explain spending. Only a closing balance updates net worth.")
        }

        HorizontalDivider(color = LineTone)
        Label("Transactions · " + rows.size)
        if (report == null || report.size != rows.size) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            val flagged = report.count { it.issue.isNotEmpty() }
            val duplicates = report.count { it.existing || it.repeated }
            if (rows.isEmpty()) StatementHint("No transactions recognized. Add rows or record just the closing balance.")
            if (flagged > 0) StatementHint("$flagged need correction and will be skipped until reviewed.", true)
            if (duplicates > 0) StatementHint("$duplicates possible duplicates. Previously imported rows are locked. Select any genuine repeats.")
            if (rows.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { choices.clear() }) { Text("Select new") }
                    TextButton(onClick = { rows.indices.forEach { choices[it] = false } }) { Text("Clear selection") }
                }
            }
            val start = page * rowsPerPage
            for (i in start until minOf(start + rowsPerPage, report.size)) {
                val check = report[i]
                StatementReviewRow(
                    rows[i], check, picked(i, check),
                    { choices[i] = it }, { editing = i },
                )
            }
            if (maxPage > 0) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ page-- }, enabled = page > 0) { Text("Previous") }
                    Text((page + 1).toString() + " / " + (maxPage + 1))
                    TextButton({ page++ }, enabled = page < maxPage) { Text("Next") }
                }
            }
            if (rows.size < statementMaxRows) {
                TextButton({ editing = rows.size }) { Text("Add missing transaction") }
            }
            if (saveError) StatementHint("Could not save this statement. Please try again.", true)
            val canSave = validAccount && (!includeClosing || balance != null) && (selected.isNotEmpty() || balance != null)
            Button(onClick = {
                saving = true
                scope.launch {
                    try {
                        withContext(Dispatchers.Default) {
                            vault.update("ledger", Ledger()) { it.importStatement(selected, balance) }
                        }
                        onClose()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        saveError = true
                        saving = false
                    }
                }
            }, enabled = canSave, modifier = Modifier.fillMaxWidth()) {
                Text(if (selected.isEmpty() && balance != null) "Save balance"
                    else "Save " + selected.size + " of " + rows.size + if (balance != null) " + balance" else "")
            }
        }
        TextButton(otherFile) { Text("Choose another file") }
    }
}

@Composable
private fun StatementReviewRow(
    line: StatementLine, check: CheckedLine, selected: Boolean, choose: (Boolean) -> Unit, edit: () -> Unit,
) {
    val entry = check.entry
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = selected, onCheckedChange = choose, enabled = check.selectable)
        Column(Modifier.weight(1f).clickable(enabled = !check.existing, onClick = edit).padding(vertical = 6.dp)) {
            Text(line.description.ifBlank { "Missing description" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            StatementHint(line.date + if (entry == null) "" else " · " + if (entry.transfer) "Transfer" else entry.category)
            if (entry != null) {
                Text(money(entry.amount, entry.currency), color = if (entry.amount < 0) Ink else Mint)
            } else Text(line.amount.take(32), color = Muted)
            when {
                check.issue.isNotBlank() -> StatementHint(check.issue, true)
                check.existing -> StatementHint("Already imported")
                check.repeated -> StatementHint("Possible duplicate", true)
            }
        }
        if (!check.existing) TextButton(edit) { Text("Edit") }
    }
}

@Composable
private fun StatementEditor(
    source: StatementLine, base: String, close: () -> Unit, apply: (StatementLine) -> Unit,
) {
    var row by remember { mutableStateOf(source.copy(warning = "", currency = source.currency.ifBlank { base })) }
    val issue = statementIssue(row, base)
    Sheet("Check transaction", close) {
        if (source.warning.isNotBlank()) StatementHint(source.warning, true)
        Field(row.date, { row = row.copy(date = it) }, "Date · YYYY-MM-DD")
        Field(row.description, { row = row.copy(description = it) }, "Description")
        Field(row.amount, { row = row.copy(amount = it) }, "Signed amount · use − for spending")
        Field(row.currency, { row = row.copy(currency = it.uppercase(Locale.ROOT).take(3)) }, "Currency")
        Label("Classification")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tag("Auto", row.transfer == null) { row = row.copy(transfer = null) }
            Tag("Transfer", row.transfer == true) { row = row.copy(transfer = true) }
            Tag("Income or expense", row.transfer == false) { row = row.copy(transfer = false) }
        }
        if (row.transfer != true) {
            Label("Category")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Tag("Auto", row.category.isBlank()) { row = row.copy(category = "") }
                wealthCategories.forEach { option ->
                    Tag(option, row.category.equals(option, true)) { row = row.copy(category = option) }
                }
            }
        }
        if (issue.isNotEmpty()) StatementHint(issue, true)
        Button(onClick = {
            apply(row.copy(date = statementDate(row.date)!!, amount = statementAmount(row.amount)!!))
        }, enabled = issue.isBlank(), modifier = Modifier.fillMaxWidth()) { Text("Confirm row") }
    }
}
