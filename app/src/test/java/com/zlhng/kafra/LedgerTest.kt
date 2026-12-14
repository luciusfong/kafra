package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test

class LedgerTest {
    private val day = "2026-06-15"
    private val rates = mapOf("USD" to 4.0, "SGD" to 3.0)
    private val bank = Balance("Maybank", "Home", "MYR", 1_000.0, day)
    private val broker = Balance("IBKR", "Portfolio", "USD", 600.0, day,
        listOf(Holding("ABC", 10.0, 500.0, "USD", 45.0)), cash = 100.0)

    @Test fun sumOnlyAccountTotalsAndUseLatestObservationRegardlessOfImportOrder() {
        val new = bank.copy(date = "2026-06-18", total = 900.0)
        val corrected = new.copy(total = 875.0)
        val wallet = Balance("Wise", "Wallet", "SGD", 50.0, day)
        val ledger = Ledger(rates = rates).withBalances(listOf(new, bank, broker, wallet, corrected))
        assertEquals(4, ledger.accounts.size)
        assertEquals(setOf(corrected, broker, wallet), ledger.latest().toSet())
        assertEquals(3425.0, ledger.netWorth(), 0.001)
        assertEquals(listOf(day to 3550.0, "2026-06-18" to 3425.0), ledger.worthSeries())
    }

    @Test fun noImplicitOneToOneForMissingOrInvalidRates() {
        val ledger = Ledger(accounts = listOf(bank, broker), rates = mapOf("MYR" to 2.0, "USD" to -4.0))
        assertEquals(1000.0, ledger.netWorth(), 0.001)
        assertNull(ledger.myr(5.0, "EUR"))
        assertNull(ledger.myr(1.0, "USD"))
        assertEquals(1.0, ledger.myr(1.0, "MYR")!!, 0.001)
    }

    @Test fun ledgerEntriesDoNotChangeReportedWorthAndEditsDoNotDuplicate() {
        val lunch = Entry("CIMB", day, "Cafe", -12.0)
        val fixed = lunch.copy(amount = -13.50, category = "Food")
        val ledger = Ledger(listOf(bank)).withEntries(listOf(lunch, fixed))
        assertEquals(listOf(fixed), ledger.entries)
        assertEquals(1000.0, ledger.netWorth(), 0.001)
        assertEquals(13.50, ledger.spending("2026-06"), 0.001)
    }

    @Test fun monthlySpendingConvertsCurrenciesAndExcludesInternalMovements() {
        val ledger = Ledger(entries = listOf(
            Entry("CIMB", "2026-05-28", "Payroll", 1000.0),
            Entry("Maybank", "2026-05-31", "Transfer", -100.0),
            Entry("TNG", "2026-06-01", "Reload", 100.0),
            Entry("CIMB", day, "IBKR deposit", -200.0),
            Entry("Wise", day, "Converted MYR to USD", -400.0),
            Entry("Wise", day, "Converted MYR to USD", 99.5, "USD"),
            Entry("TNG", day, "Lunch", -12.0, category = "Food"),
            Entry("Wise", day, "Coffee", -2.0, "SGD", "Food"),
            Entry("CIMB", day, "Salary", 1500.0),
            Entry("TNG", day, "Fee", -2.0, category = "Fees"),
            Entry("CIMB", day, "Payment", -15.0, transfer = true)
        ), rates = rates)
        assertEquals(20.0, ledger.spending("2026-06"), 0.001)
        assertEquals(0.0, ledger.spending("2026-05"), 0.001)
        val flow = ledger.flow(ledger.classified().filter { it.date.startsWith("2026-06") })
        assertEquals(1500.0, flow.income, 0.001)
        assertEquals(mapOf("Food" to 18.0, "Fees" to 2.0), flow.byCategory)
    }

    @Test fun matchOnlyOnceAndRespectReviewedRows() {
        val out = Entry("CIMB", day, "Transfer", -60.0)
        val second = out.copy(id = "second")
        val inWallet = Entry("TNG", day, "Reload", 60.0)
        val reviewed = Entry("Maybank", day, "TNG top up", -60.0, reviewed = true)
        val ledger = Ledger(entries = listOf(out, second, inWallet, reviewed))
        assertEquals(listOf(true, false, true, false), ledger.classified().map { it.transfer })
        assertEquals(120.0, ledger.spending("2026-06"), 0.001)
    }

    @Test fun avoidMatchingUnrelatedEqualAmounts() {
        val ledger = Ledger(entries = listOf(
            Entry("CIMB", day, "Dinner", -20.0),
            Entry("Wise", day, "Refund", 20.0),
            Entry("Maybank", "2026-06-20", "Transfer", -20.0)
        ))
        assertTrue(ledger.classified().none { it.transfer })
        assertEquals("Transport", guessCategory("Petronas KL"))
        assertEquals("Food", guessCategory("Cafe"))
        assertFalse(likelyTransfer("Transfer fees to IBKR"))
        assertTrue(likelyTransfer("TNG eWallet top up"))
    }

    @Test fun unrelatedCreditsDoNotHideFeesSubscriptionsOrPurchases() {
        val ledger = Ledger(entries = listOf(
            Entry("CIMB", day, "OpenAI subscription", -80.0),
            Entry("TNG", day, "Reload", 80.0),
            Entry("Wise", day, "Transfer fee to IBKR", -5.0, category = "Fees"),
            Entry("Maybank", day, "Transfer", 5.0),
            Entry("Maybank", day, "Lunch", -15.0),
            Entry("Wise", day, "Deposit", 15.0)
        ))
        assertTrue(ledger.classified().none { it.transfer })
        assertEquals(100.0, ledger.spending("2026-06"), 0.001)
        assertTrue(likelyTransfer("Subscription Public Mutual"))
        assertFalse(likelyTransfer("TNG eWallet music subscription"))
    }
}
