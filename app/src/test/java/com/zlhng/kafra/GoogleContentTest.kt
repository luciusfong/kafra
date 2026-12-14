package com.zlhng.kafra

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

class GoogleContentTest {
    private val zone = ZoneId.of("Asia/Kuala_Lumpur")

    @Test fun statementSearchRequiresExactSenderAndSafeSearchTerms() {
        val mail = JSONObject("""{
            "id":"1234","internalDate":"1704067200000","payload":{
              "headers":[{"name":"From","value":"Statements <Reports@Example.test>"}],
              "parts":[{"parts":[
                {"filename":"bill.PDF","body":{"attachmentId":"id1"}},
                {"filename":"image.svg","body":{"attachmentId":"id2"}},
                {"filename":"trades.csv","body":{"attachmentId":"id3"}},
                {"filename":"empty.pdf","body":{}}
              ]}]}
        }""")
        val files = statementFiles(mail, senderFilters(listOf("@example.test")), zone)
        assertEquals(listOf("bill.PDF", "trades.csv"), files.map { it.name })
        assertEquals("2024-01-01", files.first().date)
        assertEquals("reports@example.test", files.first().sender)
        assertEquals(files, statementFiles(mail, senderFilters(listOf("reports@EXAMPLE.test")), zone))
        assertTrue(statementFiles(mail, setOf("someone@example.test", "ample.test"), zone).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { senderFilters(listOf("x@test.test OR in:inbox")) }
        assertThrows(IllegalArgumentException::class.java) { senderFilters(emptyList()) }
        assertNull(mailAddress("a@example.com?body=malicious"))
    }

    @Test fun messagesAreRankedAfterDeduplicatingThreads() {
        val first = inboxItem(JSONObject("""{
            "threadId":"a","internalDate":"2","labelIds":["UNREAD","IMPORTANT"],
            "payload":{"headers":[{"name":"Subject","value":"New update"}]}}"""))
        val action = first.copy(id = "b", unread = false, important = false, subject = "Please review")
        val earlier = action.copy(id = "a", millis = 1)
        val third = first.copy(id = "c", unread = false)
        assertEquals(listOf(action, first, third), rankInbox(listOf(earlier, third, action, first)))
        assertTrue(first.copy(starred = true).needsAction())
    }

    @Test fun conversationPrefersPlainTextAndNeverIncludesAttachments() {
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString("Review tomorrow.\n> Quoted text".toByteArray())
        val thread = JSONObject("""{"messages":[
            {"internalDate":"20", "snippet":"Fallback &amp; other", "payload":{"mimeType":"text/html"}},
            {"internalDate":"10", "payload":{"parts":[
              {"mimeType":"text/plain","filename":"private.txt","body":{"data":"c2VjcmV0"}},
              {"mimeType":"text/plain","body":{"data":"$encoded"}}]}}
        ]}""")
        val excerpt = threadExcerpt(thread)
        assertTrue(excerpt.startsWith("Review tomorrow."))
        assertTrue(excerpt.endsWith("Fallback & other"))
        assertFalse(excerpt.contains("Quoted") || excerpt.contains("secret"))
    }

    @Test fun calendarUsesLocalTimeAndSkipsDeclinedMeetings() {
        val date = LocalDate.parse("2026-02-02")
        val event = JSONObject("""{"summary":"Test","start":{"dateTime":"2026-02-01T18:30:00Z"}}""")
        assertEquals("02:30", appointment(event, date, zone)?.time)
        event.put("start", JSONObject("""{"dateTime":"2026-02-01T05:00:00Z"}"""))
        assertEquals("00:00", appointment(event, date, zone)?.time)
        event.put("start", JSONObject("""{"date":"2026-02-02"}"""))
        assertEquals("", appointment(event, date, zone)?.time)
        event.put("attendees", org.json.JSONArray("""[{"self":true,"responseStatus":"declined"}]"""))
        assertNull(appointment(event, date, zone))
        assertNull(appointment(JSONObject("""{"start":{"date":"2026-02-02"},"status":"cancelled"}"""), date, zone))
    }

    @Test fun disconnectDropsOnlyOneCacheAndRelinkingChangesGeneration() {
        val grant = GoogleGrant("user@example.test")
        val cache = GoogleCache(grant, grant, listOf(InboxItem("a","sender","subject","snippet",0,true,false,false)),
            mapOf("2025-01-01" to listOf(Appointment("","All day",""))))
        val after = cache.withGrant(GoogleSource.MAIL, null)
        assertNull(after.mail)
        assertEquals(grant, after.calendar)
        assertEquals(cache.agenda, after.agenda)
        assertTrue(after.inbox.isEmpty())
        assertNotEquals(grant, GoogleGrant(grant.account))
    }
}
