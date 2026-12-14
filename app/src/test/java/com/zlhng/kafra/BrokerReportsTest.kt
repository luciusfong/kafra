package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test

class BrokerReportsTest {
    @Test fun convertsQuotedUnitsToRinggitPerUnit() {
        val rates = parseBnm("""
            {"data":[
              {"currency_code":"USD","unit":1,"rate":{"middle_rate":4.5,"date":"2026-04-07"}},
              {"currency_code":"JPY","unit":100,"rate":{"middle_rate":2.8,"date":"2026-04-07"}},
              {"currency_code":"EUR","unit":1,"rate":{"middle_rate":null,"date":"2026-04-07"}}
            ],"meta":{"quote":"rm"}}
        """.trimIndent())
        assertEquals("2026-04-07", rates.date)
        assertEquals(4.5, rates.rates.getValue("USD"), 0.0)
        assertEquals(0.028, rates.rates.getValue("JPY"), 1e-10)
        assertEquals(1.0, rates.rates.getValue("MYR"), 0.0)
        assertFalse("EUR" in rates.rates)
    }

    @Test fun skipsSessionWithoutPublishedMidrate() {
        val body = """{"data":[{"currency_code":"USD","unit":1,"rate":{"middle_rate":null}}],"meta":{"quote":"rm"}}"""
        assertThrows(BrokerFailure::class.java) { parseBnm(body) }
        assertThrows(IllegalArgumentException::class.java) { parseBnm(body.replace("rm", "fx")) }
    }

    @Test fun distinguishesFlexRequestFromPendingAndExpiredResponses() {
        val request = """<FlexStatementResponse><Status>Success</Status><ReferenceCode>42</ReferenceCode></FlexStatementResponse>"""
        assertEquals(FlexReply.Request("42"), parseFlex(request))
        val pending = """<FlexStatementResponse><Status>Fail</Status><ErrorCode>1019</ErrorCode></FlexStatementResponse>"""
        assertEquals(FlexReply.Pending, parseFlex(pending))
        assertThrows(BrokerFailure::class.java) { parseFlex(pending.replace("1019", "1012")) }
    }

    private val report = """
        <FlexQueryResponse><FlexStatements count="1">
          <FlexStatement accountId="U01234567" toDate="20260407">
           <AccountInformation currency="USD"/>
           <EquitySummaryInBase>
            <EquitySummaryByReportDateInBase reportDate="20260407" cash="-12.5" total="105.7"/>
            <EquitySummaryByReportDateInBase reportDate="20260406" cash="20.5" total="86.4"/>
           </EquitySummaryInBase>
           <OpenPositions>
            <OpenPosition currency="HKD" symbol="ABC" position="2.5" positionValue="912.1"
              levelOfDetail="SUMMARY" fifoPnlUnrealized="-1.60"/>
            <OpenPosition symbol="ABC" levelOfDetail="LOT"/>
           </OpenPositions>
          </FlexStatement>
        </FlexStatements></FlexQueryResponse>
    """.trimIndent()

    @Test fun onlyLatestReportNavCountsTowardWealth() {
        val b = (parseFlex(report) as FlexReply.Ready).balances.single()
        assertEquals("2026-04-07", b.date)
        assertEquals("USD", b.currency)
        assertEquals(-12.5, b.cash!!, 0.0)
        assertEquals(Holding("ABC", 2.5, 912.1, "HKD", -1.60), b.holdings.single())
        assertFalse(b.id.contains("U01234567"))
        assertEquals("Account •4567", b.name)
        val ledger = Ledger(rates = mapOf("USD" to 4.0)).withBalances(listOf(b, b))
        assertEquals(422.8, ledger.netWorth(), 1e-8)
    }

    @Test fun rejectsXmlEntitiesAndMissingNavWithoutInventingBalances() {
        assertThrows(IllegalArgumentException::class.java) {
            parseFlex("<!DOCTYPE FlexQueryResponse>" + report)
        }
        assertThrows(BrokerFailure::class.java) { parseFlex(report.replace("total=", "ignored=")) }
        assertThrows(BrokerFailure::class.java) { parseFlex(report.replace("""currency="USD"""", "")) }
    }

    @Test fun preservesUnsignedIdAndAuthoritativeMoomooBalance() {
        val id = moomooAccounts(moomooResult("""
            {"s":"ok","d":{"accounts":[{"account_id":18446744073709551610}]}}
        """)).single()
        assertEquals("18446744073709551610", id)
        val funds = moomooResult("""{"s":"ok","d":{"cash":"90","currency":"MYR","total_assets":"140.5"}}""")
        val positions = moomooResult("""
            {"s":"ok","d":[{"code":"US.ABC","currency":"USD","qty":"1","market_val":"12.5",
                "unrealized_pl":"-0.5","pl_val":"2.0","pl_val_valid":true}]}
        """)
        val b = moomooBalance(id, funds, positions, "2026-04-07")
        assertEquals(140.5, Ledger(accounts = listOf(b)).netWorth(), 0.0)
        assertEquals(Holding("US.ABC", 1.0, 12.5, "USD", -0.5), b.holdings.single())
        val failure = assertThrows(BrokerFailure::class.java) {
            moomooResult("""{"s":"error","errmsg":"sensitive error"}""")
        }
        assertFalse(failure.reason.contains("sensitive"))
    }

    @Test fun enforcesReadOnlyScopeAndKeepsOriginalRefreshToken() {
        val response = """{"access_token":"test","scope":"trade:read accid:123","expires_in":7200}"""
        assertEquals("original", parseMoomooToken(response, "client", "original").refresh)
        for (scope in listOf("trade:write", "trade:read trade:write", "trade:read quote:write", "quote:read")) {
            assertThrows(BrokerFailure::class.java) {
                parseMoomooToken(response.replace("trade:read",scope), "client", "original")
            }
        }
    }

    @Test fun requiresMatchingStateAndUniqueOAuthCode() {
        assertEquals("a+b", moomooCallback("/callback?state=s&code=a%2Bb", "s"))
        assertNull(moomooCallback("/callback?state=other&code=123", "s"))
        assertNull(moomooCallback("/callback?state=s&state=s&code=123", "s"))
        assertNull(moomooCallback("/other?state=s&code=123", "s"))
        assertEquals("", moomooCallback("/callback?state=s&code=123&code=456", "s"))
    }

    @Test fun usesUnpaddedPkceS256() {
        // RFC 7636 Appendix B test vector.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            brokerDigest("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }
}
