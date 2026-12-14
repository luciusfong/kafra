package com.zlhng.kafra

import kotlinx.serialization.Serializable
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

@Serializable
data class MailFile(
    val messageId: String,
    val attachmentId: String,
    val name: String,
    val sender: String,
    val date: String
)

@Serializable
internal data class InboxItem(
    val id: String,
    val sender: String,
    val subject: String,
    val snippet: String,
    val millis: Long,
    val unread: Boolean,
    val important: Boolean,
    val starred: Boolean
)

@Serializable
internal data class Appointment(val time: String, val title: String, val location: String)

internal fun JSONArray?.rows(): List<JSONObject> = if (this == null) emptyList()
    else (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONObject.header(key: String): String = optJSONArray("headers").rows()
    .firstOrNull { it.optString("name").equals(key, true) }?.optString("value").orEmpty()
    .replace(Regex("[\\r\\n]+"), " ").trim().take(350)

private val domainPattern = Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}""")
private val localPattern = Regex("""[a-z0-9._%+\-]{1,64}""")

private fun validAddress(address: String) =
    address.contains('@') && localPattern.matches(address.substringBefore('@')) &&
        domainPattern.matches(address.substringAfter('@'))

internal fun mailAddress(from: String): String? {
    val cleaned = from.trim().lowercase(Locale.ROOT)
    val address = if (cleaned.endsWith('>')) cleaned.substringAfterLast('<').dropLast(1) else cleaned
    return address.takeIf { validAddress(it) }
}

internal fun senderFilters(senders: List<String>): Set<String> {
    val normalized = senders.map { it.trim().lowercase(Locale.ROOT).removePrefix("@") }.toSet()
    require(normalized.size in 1..12 && normalized.all {
        it.length <= 254 && (validAddress(it) || domainPattern.matches(it))
    }) { "Enter 1–12 exact email addresses or domains." }
    return normalized
}

// A Gmail search can match a display name or a partial domain. Verify the mailbox locally too.
// The From header is a filter, not proof of origin. The user must still review each import.
internal fun statementFiles(mail: JSONObject, allow: Set<String>, zone: ZoneId): List<MailFile> {
    val payload = mail.optJSONObject("payload") ?: return emptyList()
    val sender = mailAddress(payload.header("From")) ?: return emptyList()
    if (sender !in allow && sender.substringAfter('@') !in allow) return emptyList()
    val day = Instant.ofEpochMilli(mail.getLong("internalDate")).atZone(zone).toLocalDate().toString()
    val files = mutableListOf<MailFile>()
    fun visit(part: JSONObject, depth: Int) {
        if (depth > 12) return
        val id = part.optJSONObject("body")?.optString("attachmentId").orEmpty()
        val name = part.optString("filename").substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' }
        if (name.length <= 250 && id.isNotBlank() &&
            (name.endsWith(".pdf", true) || name.endsWith(".csv", true))) {
            files += MailFile(mail.getString("id"), id, name, sender, day)
        }
        part.optJSONArray("parts").rows().forEach { visit(it, depth + 1) }
    }
    visit(payload, 0)
    return files
}

private fun String.cleanSnippet(): String = replace("&amp;", "&").replace("&#39;", "'")
    .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")

internal fun inboxItem(item: JSONObject): InboxItem {
    val header = item.optJSONObject("payload") ?: JSONObject()
    val labels = item.optJSONArray("labelIds") ?: JSONArray()
    val set = (0 until labels.length()).map { labels.optString(it) }.toSet()
    return InboxItem(
        id = item.getString("threadId"),
        sender = header.header("From"),
        subject = header.header("Subject").ifBlank { "(No subject)" },
        snippet = item.optString("snippet").cleanSnippet().take(400),
        millis = item.optLong("internalDate"),
        unread = "UNREAD" in set,
        important = "IMPORTANT" in set,
        starred = "STARRED" in set
    )
}

private val actionSignal = Regex(
    """\b(action required|please (?:respond|confirm|review|approve|sign|reply)|overdue|deadline|due (?:by|today|tomorrow|on)|follow[ -]?up)\b|\?""",
    RegexOption.IGNORE_CASE
)

internal fun InboxItem.needsAction() = starred || actionSignal.containsMatchIn("$subject $snippet")

internal fun rankInbox(messages: List<InboxItem>): List<InboxItem> =
    messages.sortedByDescending { it.millis }.distinctBy { it.id }
        .sortedByDescending { (if (it.needsAction()) 4 else 0) + (if (it.unread) 2 else 0) +
            (if (it.important) 1 else 0) }

private fun plainBody(payload: JSONObject, depth: Int = 0): String? {
    if (depth > 12 || payload.optString("filename").isNotEmpty()) return null
    if (payload.optString("mimeType") == "text/plain") {
        val data = payload.optJSONObject("body")?.optString("data") ?: return null
        return runCatching {
            Base64.getUrlDecoder().decode(data.take(32_768)).toString(Charsets.UTF_8)
                .lineSequence().takeWhile { !it.startsWith(">") }.joinToString("\n").trim().ifBlank { null }
        }.getOrNull()
    }
    return payload.optJSONArray("parts").rows().firstNotNullOfOrNull { plainBody(it, depth + 1) }
}

internal fun threadExcerpt(thread: JSONObject): String {
    val messages = thread.optJSONArray("messages").rows().sortedBy { it.optLong("internalDate") }.takeLast(6)
    return messages.joinToString("\n\n") {
        val payload = it.optJSONObject("payload")
        val text = payload?.let { part -> plainBody(part) } ?: it.optString("snippet").cleanSnippet()
        val sender = payload?.header("From").orEmpty().take(100)
        "$sender\n" + text.take(4400 / messages.size)
    }.trim()
}

internal fun appointment(event: JSONObject, day: LocalDate, zone: ZoneId): Appointment? {
    if (event.optString("status") == "cancelled") return null
    if (event.optJSONArray("attendees").rows().any {
            it.optBoolean("self") && it.optString("responseStatus") == "declined"
        }) return null
    val start = event.optJSONObject("start") ?: return null
    val time = if (start.has("date")) "" else {
        val local = runCatching { Instant.parse(start.getString("dateTime")).atZone(zone) }.getOrNull()
            ?: return null
        if (local.toLocalDate() < day) "00:00" else local.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
    }
    return Appointment(time, event.optString("summary").ifBlank { "Busy" }.take(200),
        event.optString("location").take(150))
}
