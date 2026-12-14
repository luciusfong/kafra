package com.zlhng.kafra

import java.time.LocalDate
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.util.Locale

internal data class StatementLine(
    val date: String = "",
    val description: String = "",
    val amount: String = "",
    val currency: String = "",
    val category: String = "",
    val transfer: Boolean? = null,
    val warning: String = "",
)

internal data class StatementData(
    val rows: List<StatementLine>,
    val closing: String = "",
    val asOf: String = "",
    val currency: String = "",
    val note: String = "",
)

internal class StatementProblem(val detail: String) : Exception()

internal const val statementMaxRows = 5000
internal const val statementMaxChars = 2_000_000
private val dayFormats = listOf("uuuu-M-d", "d/M/uuuu", "d-M-uuuu", "d.M.uuuu", "d MMM uuuu", "d-MMM-uuuu")
    .map { DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.ENGLISH)
        .withResolverStyle(ResolverStyle.STRICT) }
private val timeSuffix = Regex("""(?:T|\s+)\d{1,2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?: ?[AP]M|Z)?$""", RegexOption.IGNORE_CASE)

internal fun statementDate(value: String): String? {
    val text = value.trim().replace(timeSuffix, "")
    if (text.length !in 8..12) return null
    for (formatter in dayFormats) {
        try {
            return LocalDate.parse(text, formatter).toString()
        } catch (_: java.time.DateTimeException) {
            // Continue with the next supported day-first format.
        }
    }
    return null
}

private val moneyPattern = Regex("""([+-])?(?:(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,8})?)([+-]|CR|DR)?""")

internal fun statementAmount(value: String): String? {
    val input = value.trim().uppercase(Locale.ROOT)
    if (input.length !in 1..40) return null
    val brackets = input.startsWith('(') && input.endsWith(')')
    val raw = if (brackets) input.drop(1).dropLast(1).trim() else input
    val number = raw.removePrefix("RM").trim().replace(" DR", "DR").replace(" CR", "CR")
    val match = moneyPattern.matchEntire(number) ?: return null
    val start = match.groupValues[1]
    val end = match.groupValues[2]
    if ((start.isNotEmpty() && end.isNotEmpty()) || (brackets && start + end != "")) return null
    val magnitude = number.removePrefix(start).removeSuffix(end).replace(",", "").toBigDecimalOrNull() ?: return null
    if (magnitude.precision() > 15) return null
    val signed = if (brackets || start == "-" || end == "-" || end == "DR") -magnitude else magnitude
    return signed.stripTrailingZeros().toPlainString()
}

internal fun csvRecords(text: String): List<List<String>> {
    val input = text.removePrefix("\uFEFF")
    val first = input.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    val separator = listOf(',', ';', '\t').maxBy { ch -> first.count { it == ch } }
    val records = mutableListOf<List<String>>()
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    var inQuotes = false
    var closedQuote = false
    var index = 0
    fun endCell() {
        if (cells.size >= 200 || cell.length > 16_384) throw StatementProblem("A CSV field or row is too large.")
        cells.add(cell.toString().trim())
        cell.clear()
        closedQuote = false
    }
    fun endRecord() {
        endCell()
        if (cells.any { it.isNotBlank() }) records.add(cells.toList())
        cells.clear()
        if (records.size > statementMaxRows + 1) throw StatementProblem("Split this file into groups of 5,000 rows or fewer.")
    }
    while (index < input.length) {
        val ch = input[index++]
        when {
            inQuotes && ch == '"' && input.getOrNull(index) == '"' -> {
                cell.append('"')
                index++
            }
            inQuotes && ch == '"' -> {
                inQuotes = false
                closedQuote = true
            }
            inQuotes -> cell.append(ch)
            ch == separator -> endCell()
            ch == '\n' || ch == '\r' -> {
                if (ch == '\r' && input.getOrNull(index) == '\n') index++
                endRecord()
            }
            closedQuote && !ch.isWhitespace() -> throw StatementProblem("Check the quotes and column separators in the CSV.")
            ch == '"' && cell.isBlank() -> {
                cell.clear()
                inQuotes = true
            }
            else -> cell.append(ch)
        }
    }
    if (inQuotes) throw StatementProblem("A CSV cell is missing its closing quote.")
    endRecord()
    return records
}

internal fun parseStatementCsv(text: String): StatementData {
    if (text.length > statementMaxChars) throw StatementProblem("Split this CSV into smaller files.")
    val records = csvRecords(text)
    val headers = records.firstOrNull().orEmpty().map { it.lowercase(Locale.ROOT).replace(Regex("[^a-z]"), "") }
    fun column(vararg names: String) = names.firstNotNullOfOrNull { name ->
        headers.indexOf(name).takeIf { it >= 0 }
    } ?: -1
    val date = column("date", "transactiondate", "postingdate", "valuedate", "datetime", "createdon")
    val memo = column("description", "transactiondescription", "details", "merchant", "narrative", "payee", "reference")
    val amount = column("amount", "transactionamount", "signedamount", "amountmyr", "amountrm")
    val debit = column("debit", "debitamount", "withdrawal", "withdrawals", "moneyout")
    val credit = column("credit", "creditamount", "deposit", "deposits", "moneyin")
    val currency = column("currency", "currencycode", "ccy")
    val closing = column("closingbalance", "runningbalance", "balance")
    val category = column("category")
    val transfer = column("transfer", "istransfer")
    if (date < 0 || memo < 0 || (amount < 0 && (credit < 0 || debit < 0))) {
        throw StatementProblem("Use a CSV with Date, Description and signed Amount, or separate Debit and Credit columns. Currency is optional.")
    }
    if (records.size <= 1) throw StatementProblem("There are no transactions below the CSV header.")
    val rows = records.drop(1).map { fields ->
        fun value(index: Int) = fields.getOrNull(index).orEmpty()
        fun splitValue(index: Int) = value(index).takeUnless { it.isBlank() || it == "-" } ?: "0"
        val signed = if (amount >= 0) statementAmount(value(amount)) else {
            val dr = statementAmount(splitValue(debit))?.toBigDecimal()
            val cr = statementAmount(splitValue(credit))?.toBigDecimal()
            when {
                dr == null || cr == null -> null
                dr.signum() != 0 && cr.signum() == 0 -> dr.abs().negate().toPlainString()
                cr.signum() > 0 && dr.signum() == 0 -> cr.toPlainString()
                else -> null
            }
        }
        val warning = when {
            fields.size != headers.size -> "Columns differ from the header. Check the entire row."
            signed == null -> "Check the amount and its direction."
            else -> ""
        }
        StatementLine(
            date = statementDate(value(date)) ?: value(date),
            description = value(memo).replace(Regex("\\s+"), " "),
            amount = signed ?: value(amount),
            currency = value(currency).uppercase(Locale.ROOT),
            category = value(category),
            transfer = when (value(transfer).lowercase(Locale.ROOT)) {
                "true", "yes", "1" -> true
                "false", "no", "0" -> false
                else -> null
            },
            warning = warning,
        )
    }
    val currencies = rows.map { it.currency }.distinct()
    val latest = rows.maxOfOrNull { statementDate(it.date).orEmpty() }.orEmpty()
    val balanceCandidates = rows.indices.filter { rows[it].date == latest }
        .mapNotNull { records[it + 1].getOrNull(closing)?.let(::statementAmount) }.distinct()
    // Avoid guessing which intraday transaction is last when rows have no time or sequence.
    val suggestion = balanceCandidates.singleOrNull().takeIf { currencies.size == 1 && latest.isNotEmpty() }
    return StatementData(
        rows, suggestion.orEmpty(), latest, currencies.singleOrNull().orEmpty(),
        "Check the signs and currencies. Expenses must be negative. Missing currencies use the account currency.",
    )
}

private const val pdfDay = """(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[./-]\d{1,2}(?:[./-]\d{2,4})?|\d{1,2}[ -][a-zA-Z]{3}[ -]\d{4})"""
private val pdfRow = Regex("""^($pdfDay)\s+(.+)$""")
private val pdfClosing = Regex("""(?i)^(?:closing balance|ending balance|baki akhir|baki penutup|net asset value)\s*:?\s*(.*)$""")
private val pdfAsOf = Regex("""(?i)^(?:statement date|as of|tarikh penyata)\s*:?\s*($pdfDay)$""")
private val explicitDirection = Regex("""(?:^[+-]|^\(|[+-]$|(?:CR|DR)$)""", RegexOption.IGNORE_CASE)
private val pdfValue = Regex("""(?i)(?:^|\s)(?:(RM|MYR|USD|SGD|HKD|EUR|GBP|AUD|CNY)\s*)?(\(?[+-]?[\d,]+\.\d{2}(?:[+-]|\s?CR|\s?DR)?\)?)$""")
private val pdfOpening = Regex("""(?i)^(?:opening balance|balance brought forward|baki awal|baki dibawa|baki b/b|beginning balance)\b""")

/** Conservative text extraction. Never guess debit vs credit from the visual position of a PDF column. */
internal fun parseStatementText(text: String): StatementData {
    if (text.isBlank()) throw StatementProblem("No selectable text found. Use a CSV or enter this statement manually.")
    val rows = mutableListOf<StatementLine>()
    var closing = ""
    var currency = ""
    var asOf = ""
    var skipped = 0
    fun code(raw: String) = raw.uppercase(Locale.ROOT).let { if (it == "RM") "MYR" else it }
    for (raw in text.lineSequence()) {
        val line = raw.trim().replace('\u00a0', ' ')
        pdfAsOf.matchEntire(line)?.let { asOf = statementDate(it.groupValues[1]).orEmpty() }
        val dated = pdfRow.matchEntire(line)
        val body = dated?.groupValues?.get(2)?.trim() ?: line
        if (pdfClosing.matches(body)) {
            val value = pdfValue.find(body) ?: continue
            closing = statementAmount(value.groupValues[2]).orEmpty()
            currency = code(value.groupValues[1])
            if (dated != null) asOf = statementDate(dated.groupValues[1]) ?: asOf
            continue
        }
        if (dated == null || pdfOpening.containsMatchIn(body)) continue
        val last = pdfValue.find(body)
        if (last == null) {
            skipped++
            continue
        }
        val prefix = body.substring(0, last.range.first).trim()
        val previous = pdfValue.find(prefix)
        val value = previous ?: last
        val description = if (previous == null) prefix else prefix.substring(0, previous.range.first).trim()
        val original = value.groupValues[2]
        val warning = when {
            !explicitDirection.containsMatchIn(original) -> "Unsigned amount. Check debit or credit against the PDF."
            previous != null -> "Check amount and running balance columns against the PDF."
            else -> ""
        }
        if (rows.size == statementMaxRows) throw StatementProblem("Split the statement into smaller files.")
        rows.add(
            StatementLine(
                date = statementDate(dated.groupValues[1]) ?: dated.groupValues[1],
                description = description,
                amount = statementAmount(original) ?: original,
                currency = code(value.groupValues[1]),
                warning = warning,
            )
        )
    }
    return StatementData(
        rows, closing, asOf, currency,
        "PDF extraction can miss rows or shift columns. Compare every line and the closing balance with your statement." +
            if (skipped > 0) " Skipped $skipped dated lines without a readable amount." else "",
    )
}
