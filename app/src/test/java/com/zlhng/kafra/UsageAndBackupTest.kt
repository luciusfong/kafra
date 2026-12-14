package com.zlhng.kafra

import org.junit.Assert.*
import org.junit.Test

class UsageAndBackupTest {
    @Test fun onlyCountVisibleChatPromptsInLocalMonth() {
        val chat = """[{"mapping":{"a":{"message":{"create_time":1735660800,"author":{"role":"user"}}},
            "b":{"message":{"create_time":1735660800,"author":{"role":"assistant"}}},
            "c":{"message":{"author":{"role":"user"},"metadata":{"is_visually_hidden_from_conversation":true},"create_time":1735660800}}}}]"""
        val claude = """[{"chat_messages":[{"sender":"human","created_at":"2024-12-31T16:00:00Z"},
            {"sender":"assistant","created_at":"2024-12-31T16:00:00Z"}]}]"""
        val gemini = """[{"title":"Prompted sample","time":"2024-12-31T16:00:00Z"},
            {"title":"Viewed sample","time":"2025-01-01T00:00:00Z"}]"""
        listOf("ChatGPT" to chat, "Claude" to claude,"Gemini" to gemini).forEach { (provider,raw) ->
            assertEquals(mapOf("2025-01" to 1),parseChatUsage(provider,raw.byteInputStream()))
        }
    }
    @Test fun idempotentBillsAndChatCounts() {
        val old=AiHistory().saved(AiMonth("Claude","2026-02",subscription=20.0))
        val csv="date,input_tokens,output_tokens,cost,currency\n2026-02-02,12,20,0.01,USD\n2026-02-03,5,4,0.03,USD"
        val imported=parseAiCsv(csv,"Claude",old).single()
        assertEquals(17L,imported.input)
        assertEquals(24L,imported.output)
        assertEquals(0.04,imported.api!!,0.000001)
        assertEquals(20.0,imported.subscription!!,0.0)
        assertEquals(imported,parseAiCsv(csv,"Claude",old.saved(imported)).single())
        val months=old.saved(imported).withPrompts("Claude",mapOf("2026-02" to 7))
        assertEquals(7,months.withPrompts("Claude",mapOf("2026-02" to 7)).records.single().prompts)
        assertThrows(IllegalArgumentException::class.java) {
            parseAiCsv(csv.replace("0.03,USD","0.03,MYR"),"Claude",old)
        }
    }
    @Test fun paymentMatchesDoNotAffectCashFlow() {
        val ledger=Ledger(entries=listOf(Entry("CIMB","2026-02-01","OPENAI *CHATGPT",-88.0),
            Entry("Wise","2026-02-02","GOOGLE *GEMINI",-80.0),Entry("CIMB","2026-02-03","ANTHROPIC",-84.0)))
        aiProviders.forEach { assertEquals(1,ledger.aiPayments(it,"2026-02").size) }
        assertEquals(252.0,ledger.spending("2026-02"),0.01)
    }
    @Test fun renewalWindowKeepsTheLatestDatePerProvider() {
        val now=java.time.LocalDate.parse("2026-02-27")
        val records=AiHistory(listOf(AiMonth("Claude","2026-01",nextBill="2026-03-01"),
            AiMonth("Claude","2026-02",nextBill="2026-03-03"),
            AiMonth("Gemini","2026-02",nextBill="2026-04-04")))
        assertEquals("2026-03-03",records.renewals(now).single().nextBill)
    }
    @Test fun pagesPreserveUnicode() {
        val data = "账簿".repeat(460_000)
        val rows=chunks("ledger",data)
        assertTrue(rows.size>8)
        assertEquals(data,reassemble(rows))
        assertEquals("",reassemble(chunks("key","")))
        assertThrows(IllegalStateException::class.java) { reassemble(rows.drop(1)) }
    }
    @Test fun encryptedBackupRejectsWrongPasswordsAndModification() {
        val text = "sample, not an actual financial record".toByteArray()
        val key = "synthetic test passphrase".toCharArray()
        val encoded = Backup.seal(text,key)
        assertFalse(encoded.decodeToString().contains("synthetic"))
        assertArrayEquals(text,Backup.open(encoded,key))
        assertThrows(Exception::class.java) { Backup.open(encoded,"wrong password".toCharArray()) }
        encoded[encoded.lastIndex]=(encoded.last()+1).toByte()
        assertThrows(Exception::class.java) { Backup.open(encoded,key) }
    }
}
