package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test

class StatementImportTest {
    private val account = "CIMB|Everyday|MYR"
    private val first = StatementLine("2026-02-28", "Cafe", "-12.50")
    private fun check(rows: List<StatementLine>, ledger: Ledger = Ledger(), id: String = account) =
        reviewStatement(rows, ledger, "CIMB", id, "MYR")

    @Test fun quotedCsvWithBomAndMultilineDescriptions() {
        val statement = parseStatementCsv(
            "\uFEFFDate,Description,Amount,Currency,Running Balance\r\n" +
                "28-02-2026,\"Sale \"\"A\"\",\nSaturday\",\"-1,234.50\",usd,500.00\r\n" +
                "1/3/2026,Interest,0.25,USD,500.25\r\n"
        )
        assertEquals(2, statement.rows.size)
        assertEquals("Sale \"A\", Saturday", statement.rows[0].description)
        assertEquals("-1234.5", statement.rows[0].amount)
        assertEquals("USD", statement.currency)
        assertEquals("2026-03-01", statement.asOf)
        assertEquals("500.25", statement.closing)
    }

    @Test fun separatesCreditsAndDebitsAndRequiresReviewOfAmbiguousRows() {
        val result = parseStatementCsv(
            "Posting Date;Details;Debit;Credit\n" +
                "01/03/2026;MRT;2.10;0\n" +
                "02/03/2026;Pay;-;1520\n" +
                "03/03/2026;Unclear;12;12\n" +
                "04/03/2026;Wrong column count;2;0;0"
        )
        val reviewed = check(result.rows)
        assertEquals(-2.1, reviewed.first().entry!!.amount, 0.0)
        assertEquals(1520.0, reviewed[1].entry!!.amount, 0.0)
        assertTrue(reviewed.drop(2).none { it.selectable })
    }

    @Test fun noAmbiguousClosingBalanceSuggestions() {
        val header = "Date,Description,Amount,Currency,Balance\n"
        val firstRow = "2026-11-01,Fare,-3.00,MYR,52.00\n"
        val sameDay = "2026-11-01,Interest,0.15,MYR,52.15"
        val otherCurrency = "2026-11-03,Fee,-0.50,SGD,3.50"
        assertEquals("", parseStatementCsv(header + firstRow + sameDay).closing)
        assertEquals("", parseStatementCsv(header + firstRow + otherCurrency).closing)
    }

    @Test fun invalidCsvCannotSilentlyImport() {
        for (problem in listOf(
            "Date,Amount\n01/01/2026,-3",
            "Date,Description,Amount\n",
            "Date,Description,Amount\n1/1/2026,\"Unclosed,2",
            "Date,Description,Amount\n1/1/2026,\"Unexpected\"text,2",
        )) assertThrows(StatementProblem::class.java) { parseStatementCsv(problem) }
    }

    @Test fun strictDayFirstDatesAndSigns() {
        assertEquals("2024-02-29", statementDate("29/02/2024"))
        assertEquals("2026-02-01", statementDate("01/02/2026 20:15:55"))
        assertEquals("2026-02-01", statementDate("1 Feb 2026"))
        assertNull(statementDate("29/02/2025"))
        assertNull(statementDate("02/28/2026"))
        assertNull(statementDate("2/3"))
        assertEquals("-24.5", statementAmount("(RM24.50)"))
        assertEquals("-24.5", statementAmount("24.50 DR"))
        assertEquals("-24.5", statementAmount("24.50-"))
        assertEquals("24.5", statementAmount("24.50 CR"))
        listOf("-2+", "12,50", "NaN", "1e9", "∞", "(12+)", "2 CR DR")
            .forEach { assertNull(statementAmount(it)) }
    }

    @Test fun pdfTextSeparatesClosingBalanceAndChecksMissingSignsAndYear() {
        val text = """
            Statement date: 28/02/2026
            01/02/2026 Opening balance 1,000.00
            03/02/2026 Coffee RM 3.50 DR
            05/02/2026 Allowance 150.00+
            10/02/2026 Item 13.50
            12/02/2026 Toll 3.00- 1,130.00
            23/02 Parking -4.00
            24/02/2026 Incomplete row
            Closing Balance: MYR 1,126.00
        """.trimIndent()
        val result = parseStatementText(text)
        assertEquals(5, result.rows.size)
        assertEquals("MYR", result.currency)
        assertEquals("1126", result.closing)
        assertEquals("2026-02-28", result.asOf)
        assertTrue(result.note.contains("Skipped 1"))
        val checked = check(result.rows)
        assertEquals("Coffee", checked[0].entry!!.description)
        assertEquals(-3.5, checked[0].entry!!.amount, 0.0)
        assertEquals(150.0, checked[1].entry!!.amount, 0.0)
        assertTrue(checked.drop(2).none { it.selectable })
        assertEquals("-3", result.rows[3].amount)
    }

    @Test fun imageOnlyPdfShowsActionableFailure() {
        assertThrows(StatementProblem::class.java) { parseStatementText(" \n\n") }
    }

    @Test fun duplicateDetectionWorksAcrossEquivalentFilesAndAccounts() {
        val rows = listOf(first, first.copy(description = " CAFE ", amount = "-12.5", currency = "MYR"))
        val checked = check(rows)
        assertTrue(checked[0].includeByDefault)
        assertTrue(checked[1].selectable)
        assertFalse(checked[1].includeByDefault)
        assertNotEquals(checked[0].entry!!.id, checked[1].entry!!.id)
        val ledger = Ledger().importStatement(checked.mapNotNull { it.entry }, null)
        assertTrue(check(rows.reversed(), ledger).all { it.existing && !it.selectable })
        assertTrue(check(listOf(first), ledger, "CIMB|Joint|MYR").single().includeByDefault)
        val manual = Ledger(entries = listOf(Entry("CIMB", first.date, "Cafe", -12.5)))
        assertTrue(check(listOf(first), manual).single().repeated)
        assertFalse(check(listOf(first), manual).single().includeByDefault)
    }

    @Test fun respectsExplicitTransferOverrides() {
        val lines = listOf(
            first.copy(description = "TNG top up", transfer = false),
            first.copy(description = "Transfer", transfer = true),
            first.copy(description = "IBKR deposit"),
        )
        val checked = check(lines).map { it.entry!! }
        assertTrue(checked[0].reviewed)
        assertFalse(checked[0].transfer)
        assertTrue(checked[1].reviewed && checked[1].transfer)
        assertTrue(!checked[2].reviewed && checked[2].transfer)
    }

    @Test fun movedEntryRetainsItsDuplicateProtectionAndAccountLabel() {
        val item = check(listOf(first)).single().entry!!
        val moved = item.copy(accountId = "CIMB|Other|MYR")
        val ledger = Ledger(entries = listOf(moved))
        assertEquals("Other", ledger.activityAccounts().single().name)
        assertTrue(check(listOf(first), ledger).single().existing)
        assertEquals(ledger, ledger.importStatement(listOf(item), null))
    }

    @Test fun importNeverReplacesCorrectionsOrAddsActivityToBalances() {
        val entry = check(listOf(first)).single().entry!!
        val prior = entry.copy(category = "Transport")
        val balance = Balance("CIMB", "Everyday", "MYR", 45.0, first.date)
        val ledger = Ledger(accounts = listOf(balance), entries = listOf(prior))
        val again = ledger.importStatement(listOf(entry), balance.copy(total = 999.0))
        assertEquals(ledger, again)
        assertEquals(45.0, again.netWorth(), 0.0)
        val later = again.importStatement(emptyList(), balance.copy(total = 70.0, date = "2026-03-01"))
        assertEquals(2, later.accounts.size)
        assertEquals(70.0, later.netWorth(), 0.0)
    }
}
