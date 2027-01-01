package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test

class ClaimsTest {
    private val first = Trip("2027-01-08", "2027-01-11", "Customer A", 84.5, purpose = "Buy-off")
    private val claim = Claim("January", 0.65, 80.0, listOf(first), listOf(ClaimCost("2027-01-08", "Toll", 12.6)))

    @Test fun perDiemCountsTravelDaysAndTheWeekend() {
        val sum = claim.total()
        assertEquals(4, sum.days)
        assertEquals(320.0, sum.allowance, 0.0)
        assertEquals(54.93, sum.mileage, 0.0)
        assertEquals(387.53, sum.total, 0.0)
        assertEquals(1, first.copy(end = first.start).days().size)
        assertTrue(first.copy(end = "2027-01-01").days().isEmpty())
        assertTrue(first.copy(start = "invalid").days().isEmpty())
    }

    @Test fun sharedDaysArePaidOnceAndMileageOnlyTripsAddNone() {
        val next = Trip("2027-01-11", "2027-01-12", "Customer B", 10.0)
        val local = Trip("2027-01-20", "2027-01-20", "Customer C", 20.0, perDiem = false)
        val sum = claim.copy(trips = listOf(first, next, local)).total()
        assertEquals(5, sum.days)
        assertEquals(114.5, sum.km, 0.0)
        assertEquals(74.43, sum.mileage, 0.0)
    }

    @Test fun anotherClaimCoveringTheSameDayIsReported() {
        val other = claim.copy(title = "Other", trips = listOf(first.copy(start = "2027-01-10", end = "2027-01-13")), id = "other")
        val book = ClaimBook(claims = listOf(claim, other))
        assertEquals(listOf("2027-01-10", "2027-01-11"), book.repeatedDays(claim).map { it.toString() })
        assertTrue(ClaimBook(claims = listOf(claim)).repeatedDays(claim).isEmpty())
    }

    @Test fun statusKeepsDatesAndSeparatesTotals() {
        val sent = claim.moved(ClaimStatus.SUBMITTED, "2027-02-01")
        val paid = sent.moved(ClaimStatus.PAID, "2027-02-20")
        assertEquals("2027-02-01" to "2027-02-20", paid.submitted to paid.paid)
        assertEquals(claim, paid.moved(ClaimStatus.DRAFT, ""))
        val book = ClaimBook(claims = listOf(claim, sent.copy(id = "sent"), paid.copy(id = "paid")))
        ClaimStatus.entries.forEach { assertEquals(387.53, book.sum(it), 0.0) }
        assertEquals("New", book.edit("sent") { it.copy(title = "New") }.claims[1].title)
        assertEquals("2027-01-08" to "2027-01-11", claim.period())
        assertEquals(book, json.decodeFromString<ClaimBook>(json.encodeToString(book)))
    }

    @Test fun csvAddsUpAndCannotRunFormulas() {
        val next = Trip("2027-01-11", "2027-01-12", "=SUM(1)", 10.0, purpose = "Repair, \"urgent\"")
        val full = claim.copy(trips = listOf(next, first))
        val csv = full.csv(ClaimBook(employee = "X1"))
        val lines = csv.removePrefix("\uFEFF").trim().lines()
        assertTrue("Employee ID,X1" in lines)
        assertFalse(csv.contains("Vehicle"))
        assertTrue("Mileage (km),2027-01-08,2027-01-11,Customer A,Buy-off,84.5,0.65,54.93" in lines)
        assertTrue("Per diem (days),2027-01-12,2027-01-12,'=SUM(1),\"Repair, \"\"urgent\"\"\",1,80,80.00" in lines)
        assertEquals("Total,,,,,,,474.03", lines.last())
        val amounts = lines.filter { it.startsWith("Mileage") || it.startsWith("Per diem") || it.startsWith("Expense") }
            .sumOf { it.substringAfterLast(',').toBigDecimal() }
        assertEquals(full.total().total.toBigDecimal().setScale(2), amounts)
    }
}
