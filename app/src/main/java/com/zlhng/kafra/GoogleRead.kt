package com.zlhng.kafra

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

internal const val GOOGLE_KEY = "google.mail"
private const val GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me/"
private const val EVENTS = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
private const val PROFILE = "https://www.googleapis.com/oauth2/v2/userinfo?fields=email"

internal enum class GoogleSource(val scope: String, val label: String) {
    MAIL("https://www.googleapis.com/auth/gmail.readonly", "Gmail"),
    CALENDAR("https://www.googleapis.com/auth/calendar.events.readonly", "Calendar")
}

@Serializable
internal data class GoogleGrant(val account: String, val generation: String = UUID.randomUUID().toString())

@Serializable
internal data class GoogleCache(
    val mail: GoogleGrant? = null,
    val calendar: GoogleGrant? = null,
    val inbox: List<InboxItem> = emptyList(),
    val agenda: Map<String, List<Appointment>> = emptyMap(),
    val mailError: String = "",
    val calendarError: String = "",
    val inboxUpdated: Long = 0L
) {
    fun grant(source: GoogleSource) = if (source == GoogleSource.MAIL) mail else calendar
    fun withGrant(source: GoogleSource, grant: GoogleGrant?) =
        if (source == GoogleSource.MAIL) copy(mail = grant, inbox = emptyList(), mailError = "", inboxUpdated = 0)
        else copy(calendar = grant, agenda = emptyMap(), calendarError = "")
}

fun clearGoogleCache(vault: Vault) = vault.put(GOOGLE_KEY, GoogleCache())

internal fun googlePermission(source: GoogleSource, grant: GoogleGrant? = null): AuthorizationRequest =
    AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(source.scope), Scope("https://www.googleapis.com/auth/userinfo.email")))
        .setOptOutIncludingGrantedScopes(true)
        .apply { if (grant != null) setAccount(Account(grant.account, "com.google")) }
        .build()

private fun AuthorizationResult.bearer(source: GoogleSource): String {
    check(!hasResolution() && source.scope in grantedScopes) {
        "Reconnect ${source.label} from Today and allow read access."
    }
    return accessToken ?: error("Reconnect ${source.label} from Today.")
}

// Short-lived bearer tokens stay in memory and are used only with fixed Google origins.
private class GoogleReader(val context: Context, val token: String) {
    suspend fun get(url: HttpUrl, max: Long = 6L * 1024 * 1024): JSONObject = withContext(Dispatchers.IO) {
        require(url.isHttps && url.host in setOf("gmail.googleapis.com", "www.googleapis.com"))
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        http.newCall(request).execute().use { response ->
            if (response.code == 401) {
                Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build())
                error("Google access expired. Refresh or reconnect from Today.")
            }
            check(response.isSuccessful) {
                when (response.code) {
                    403 -> "Check Google permissions and enabled APIs, then reconnect from Today."
                    429 -> "Google is busy. Try again later."
                    else -> "Google did not return a result. Try again later."
                }
            }
            val body = response.body ?: error("No Google response. Try again.")
            check(body.contentLength() <= max && !body.source().request(max + 1)) {
                "Google returned too much data. Use a smaller file or a shorter thread."
            }
            JSONObject(body.string())
        }
    }
    suspend fun account() = get(PROFILE.toHttpUrl()).getString("email")
}

internal suspend fun connectGoogle(
    context: Context, vault: Vault, source: GoogleSource, result: AuthorizationResult
) {
    val account = GoogleReader(context, result.bearer(source)).account()
    val grant = GoogleGrant(account)
    vault.update(GOOGLE_KEY, GoogleCache()) { it.withGrant(source, grant) }
    if (source == GoogleSource.MAIL) refreshInbox(context, vault) else refreshAgenda(context, vault, today())
}

private suspend fun reader(
    context: Context, vault: Vault, source: GoogleSource,
    grant: GoogleGrant? = vault.read(GOOGLE_KEY, GoogleCache()).grant(source)
): GoogleReader {
    checkNotNull(grant) { "Connect ${source.label} in Today first." }
    val result = try {
        Identity.getAuthorizationClient(context).authorize(googlePermission(source, grant)).await()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        error("Reconnect ${source.label} in Today to continue.")
    }
    val client = GoogleReader(context, result.bearer(source))
    check(client.account().equals(grant.account, true) && vault.read(GOOGLE_KEY, GoogleCache()).grant(source) == grant) {
        "Account changed. Reconnect ${source.label} from Today."
    }
    return client
}

private fun mailUrl(folder: String, id: String? = null): HttpUrl.Builder =
    GMAIL.toHttpUrl().newBuilder().addPathSegment(folder).apply {
        if (id != null) addPathSegment(id)
    }

private suspend fun GoogleReader.messageIds(query: String, limit: Int): List<String> {
    val url = mailUrl("messages").addQueryParameter("q", query).addQueryParameter("maxResults", "$limit")
        .addQueryParameter("fields", "messages/id").build()
    return get(url).optJSONArray("messages").rows().map { it.getString("id") }
}

private suspend fun <T> List<String>.fetch(block: suspend (String) -> T): List<T> = coroutineScope {
    chunked(4).flatMap { ids -> ids.map { async { block(it) } }.awaitAll() }
}

private suspend fun GoogleReader.getInbox(): List<InboxItem> {
    val ids = messageIds("in:inbox newer_than:30d -category:promotions", 20)
    return rankInbox(ids.fetch { id ->
        val url = mailUrl("messages", id).addQueryParameter("format", "metadata")
            .addQueryParameter("metadataHeaders", "From").addQueryParameter("metadataHeaders", "Subject")
            .addQueryParameter("fields", "threadId,internalDate,snippet,labelIds,payload/headers").build()
        inboxItem(get(url))
    })
}

internal suspend fun readConversation(context: Context, vault: Vault, item: InboxItem): String =
    withContext(Dispatchers.IO) {
        val client = reader(context, vault, GoogleSource.MAIL)
        val url = mailUrl("threads", item.id).addQueryParameter("format", "full")
            .addQueryParameter("fields", "messages(internalDate,snippet,payload)").build()
        threadExcerpt(client.get(url)).ifBlank { item.snippet }
    }

suspend fun findMailFiles(context: Context, senders: List<String>): List<MailFile> =
    withContext(Dispatchers.IO) {
        val allow = senderFilters(senders)
        val client = reader(context, Vault.get(context), GoogleSource.MAIL)
        val query = "has:attachment {filename:pdf filename:csv} {" + allow.joinToString(" ") { "from:$it" } + "}"
        // Only fetch sender and attachment descriptors. Never request attachment bytes here.
        var parts = "filename,body/attachmentId"
        repeat(6) { parts = "filename,body/attachmentId,parts($parts)" }
        client.messageIds(query, 30).fetch { id ->
            val url = mailUrl("messages", id).addQueryParameter("format", "full")
                .addQueryParameter("fields", "id,internalDate,payload(headers,$parts)").build()
            statementFiles(client.get(url), allow, Malaysia)
        }.flatten().take(30)
    }

suspend fun loadMailFile(context: Context, file: MailFile): ByteArray = withContext(Dispatchers.IO) {
    val client = reader(context, Vault.get(context), GoogleSource.MAIL)
    val url = mailUrl("messages", file.messageId).addPathSegment("attachments")
        .addPathSegment(file.attachmentId).build()
    val data = client.get(url, 15L * 1024 * 1024)
    check(data.getLong("size") in 1L..10_485_760L) { "Select a statement up to 10 MB." }
    val contents = Base64.getUrlDecoder().decode(data.getString("data"))
    check(contents.size == data.getInt("size")) { "The attachment is incomplete." }
    contents
}

private suspend fun GoogleReader.events(day: LocalDate): List<Appointment> {
    val items = mutableListOf<Appointment>()
    var next = ""
    do {
        val url = EVENTS.toHttpUrl().newBuilder()
            .addQueryParameter("timeMin", day.atStartOfDay(Malaysia).toInstant().toString())
            .addQueryParameter("timeMax", day.plusDays(1).atStartOfDay(Malaysia).toInstant().toString())
            .addQueryParameter("timeZone", Malaysia.id).addQueryParameter("singleEvents", "true")
            .addQueryParameter("orderBy", "startTime").addQueryParameter("maxResults", "250")
            .addQueryParameter("fields", "nextPageToken,items(summary,location,status,start,attendees(self,responseStatus))")
            .apply { if (next.isNotBlank()) addQueryParameter("pageToken", next) }.build()
        val page = get(url)
        items += page.optJSONArray("items").rows().mapNotNull { appointment(it, day, Malaysia) }
        next = page.optString("nextPageToken")
    } while (next.isNotBlank())
    return items
}

private val inboxLock = Mutex()
private val agendaLock = Mutex()

private suspend fun refreshInbox(context: Context, vault: Vault) = inboxLock.withLock {
    val grant = vault.read(GOOGLE_KEY, GoogleCache()).mail ?: return@withLock
    try {
        val messages = reader(context, vault, GoogleSource.MAIL, grant).getInbox()
        vault.update(GOOGLE_KEY, GoogleCache()) {
            if (it.mail != grant) it else it.copy(inbox = messages, inboxUpdated = System.currentTimeMillis(), mailError = "")
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        vault.update(GOOGLE_KEY, GoogleCache()) {
            if (it.mail != grant) it else it.copy(mailError = "Inbox refresh failed. Check your connection or reconnect Gmail.")
        }
    }
}

internal suspend fun refreshAgenda(context: Context, vault: Vault, date: LocalDate) = agendaLock.withLock {
    val grant = vault.read(GOOGLE_KEY, GoogleCache()).calendar ?: return@withLock
    try {
        val events = reader(context, vault, GoogleSource.CALENDAR, grant).events(date)
        vault.update(GOOGLE_KEY, GoogleCache()) {
            val recent = it.agenda.entries.filter { entry -> entry.key != date.toString() }.takeLast(6)
                .associate { entry -> entry.key to entry.value }
            if (it.calendar != grant) it else it.copy(agenda = recent + (date.toString() to events), calendarError = "")
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        vault.update(GOOGLE_KEY, GoogleCache()) {
            if (it.calendar != grant) it else it.copy(calendarError = "Calendar refresh failed. Check your connection or reconnect Calendar.")
        }
    }
}

suspend fun refreshGoogle(context: Context, vault: Vault) = coroutineScope {
    val app = context.applicationContext
    val calendar = async { refreshAgenda(app, vault, today()) }
    refreshInbox(app, vault)
    calendar.await()
}
