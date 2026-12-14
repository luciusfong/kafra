package com.zlhng.kafra

import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

internal data class CheckedLine(
    val entry: Entry? = null,
    val issue: String = "",
    val existing: Boolean = false,
    val repeated: Boolean = false,
) {
    val selectable get() = entry != null && !existing
    val includeByDefault get() = selectable && !repeated
}

private val codePattern = Regex("[A-Z]{3}")
private val whitespace = Regex("\\s+")

internal fun statementIssue(row: StatementLine, base: String): String = when {
    statementDate(row.date) == null -> "Enter a date with the four-digit year."
    row.description.isBlank() -> "Enter a description."
    row.description.length > 500 -> "Shorten this description to 500 characters."
    statementAmount(row.amount).let { it == null || it == "0" } -> "Enter a non-zero signed amount."
    !codePattern.matches(row.currency.ifBlank { base }) -> "Enter a three-letter currency."
    else -> row.warning
}

private fun movementKey(date: String, memo: String, amount: Double, currency: String) =
    listOf(date, memo.trim().replace(whitespace, " ").lowercase(Locale.ROOT), amount.toString(), currency)

internal fun reviewStatement(
    rows: List<StatementLine>,
    ledger: Ledger,
    provider: String,
    accountId: String,
    base: String,
): List<CheckedLine> {
    val prior = ledger.entries.filter { it.provider == provider && (it.accountId.isBlank() || it.accountId == accountId) }
    // An imported item may have been moved to a different account during a correction.
    // Its original fingerprint still belongs to the ledger and cannot be inserted again.
    val ids = ledger.entries.mapTo(hashSetOf()) { it.id }
    val known = prior.mapTo(hashSetOf()) { movementKey(it.date, it.description, it.amount, it.currency) }
    val seen = mutableMapOf<List<String>, Int>()
    val digest = MessageDigest.getInstance("SHA-256")
    val encoder = Base64.getUrlEncoder().withoutPadding()
    return rows.map { row ->
        val issue = statementIssue(row, base)
        if (issue.isNotEmpty()) return@map CheckedLine(issue = issue)
        val date = statementDate(row.date)!!
        val amount = statementAmount(row.amount)!!.toDouble()
        val currency = row.currency.ifBlank { base }
        val memo = row.description.trim()
        val key = movementKey(date, memo, amount, currency)
        // Same-day repeated purchases are real possibilities. Offer the second for explicit inclusion.
        val index = seen.getOrDefault(key, 0)
        seen[key] = index + 1
        val parts = listOf(provider, accountId) + key + index.toString()
        val fingerprint = parts.joinToString("") { it.length.toString() + ":" + it }
        val id = "statement-" + encoder.encodeToString(digest.digest(fingerprint.toByteArray()))
        val item = Entry(
            provider, date, memo, amount, currency,
            category = wealthCategories.firstOrNull { it.equals(row.category, ignoreCase = true) } ?: guessCategory(memo),
            id = id,
            transfer = row.transfer ?: likelyTransfer(memo),
            accountId = accountId,
            reviewed = row.transfer != null,
        )
        CheckedLine(item, existing = id in ids, repeated = index > 0 || key in known)
    }
}

/** Preserve prior edits even if a second import finishes during preview. */
internal fun Ledger.importStatement(entriesToAdd: List<Entry>, closing: Balance?): Ledger {
    val known = entries.mapTo(hashSetOf()) { it.id }
    val updated = withEntries(entriesToAdd.filter { known.add(it.id) })
    if (closing == null || accounts.any { it.id == closing.id && it.date == closing.date }) return updated
    return updated.withBalances(listOf(closing))
}
