package com.zlhng.kafra

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val MOOMOO_API = "https://webapi.moomoo.com"

@Serializable
internal data class MoomooAuth(
    val client: String,
    val refresh: String,
    val access: String,
    val expiresAt: Long
)

private fun nonce() = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

internal fun parseMoomooToken(body: String, client: String, previousRefresh: String = ""): MoomooAuth {
    val data = JSONObject(body)
    val scopes = data.getString("scope").split(' ').filter { it.isNotBlank() }
    if ("trade:read" !in scopes || scopes.any {
            it !in setOf("trade:read", "quote:read") && !it.matches(Regex("accid:([0-9]+|[*])"))
        }) {
        throw BrokerFailure("Select read access for account data only. Disable all write permissions and try again.")
    }
    val refresh = data.optString("refresh_token").ifBlank { previousRefresh }
    val access = data.getString("access_token")
    val lifetime = data.getLong("expires_in")
    require(lifetime > 0 && refresh.isNotBlank() && access.isNotBlank())
    return MoomooAuth(client, refresh, access, System.currentTimeMillis() + lifetime * 1_000L)
}

private fun exchange(form: FormBody.Builder, client: String, previousRefresh: String = ""): MoomooAuth {
    val request = Request.Builder().url(MOOMOO_API + "/oauth2/token")
        .post(form.add("client_id", client).build()).build()
    return parseMoomooToken(brokerHttp(request), client, previousRefresh)
}

internal fun MoomooAuth.renewIfNeeded(): MoomooAuth {
    if (expiresAt > System.currentTimeMillis() + 60_000) return this
    val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh)
    return exchange(form, client, refresh)
}

private fun registerClient(callback: String): String {
    val payload = JSONObject().put("redirect_uris", JSONArray().put(callback))
        .put("token_endpoint_auth_method", "none")
        .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
        .put("response_types", JSONArray().put("code"))
        .put("client_name", "Kafra").put("scope", "trade:read")
    val request = Request.Builder().url(MOOMOO_API + "/oauth2/register")
        .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
    return JSONObject(brokerHttp(request)).getString("client_id").also { require(it.isNotBlank()) }
}

internal fun moomooCallback(target: String, state: String): String? {
    if (!target.startsWith("/callback?")) return null
    val url = ("http://127.0.0.1" + target).toHttpUrl()
    val returned = url.queryParameterValues("state").singleOrNull() ?: return null
    if (!MessageDigest.isEqual(state.toByteArray(), returned.toByteArray())) return null
    return url.queryParameterValues("code").singleOrNull().orEmpty()
}

// Only the browser's request line is needed. Cap the size and time spent on any local connection.
private fun Socket.receiveCallback(state: String): String? {
    soTimeout = 1_000
    val stream = getInputStream().buffered()
    val line = StringBuilder()
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
    while (line.length < 8192 && System.nanoTime() < deadline) {
        val next = stream.read()
        if (next == -1 || next == 10) break
        line.append(next.toChar())
    }
    val code = if (line.startsWith("GET ")) {
        moomooCallback(line.substring(4).substringBefore(' '), state)
    } else null
    val status = if (code == null) "400 Bad Request" else "200 OK"
    val message = if (code == null) "Invalid callback." else "Return to Kafra to check the connection."
    val response = "HTTP/1.1 " + status + "\r\nCache-Control: no-store\r\nConnection: close\r\n" +
        "Content-Type: text/plain; charset=utf-8\r\nContent-Length: " + message.length + "\r\n\r\n" + message
    try {
        getOutputStream().write(response.toByteArray())
    } catch (_: IOException) { /* The user may already be back in the app. */ }
    return code
}

private suspend fun ServerSocket.awaitCode(state: String): String {
    soTimeout = 500
    val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
    while (System.nanoTime() < deadline) {
        currentCoroutineContext().ensureActive()
        val code = try {
            accept().use { it.receiveCallback(state) }
        } catch (_: SocketTimeoutException) {
            null
        } catch (_: IOException) {
            null
        }
        if (code != null) {
            if (code.isEmpty()) throw BrokerFailure("Authorization was declined. Reconnect to try again.")
            return code
        }
    }
    throw BrokerFailure("Authorization timed out. Return to Kafra and reconnect.")
}

/** RFC 8252 loopback flow. No exported activity or custom scheme for other apps to claim. */
internal suspend fun authorizeMoomoo(openBrowser: (String) -> Unit): MoomooAuth {
    val state = nonce()
    val verifier = nonce()
    val (client, callback, code) = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
        val callback = "http://127.0.0.1:" + server.localPort + "/callback"
        val client = registerClient(callback)
        val uri = (MOOMOO_API + "/oauth2/authorize/confirm").toHttpUrl().newBuilder()
            .addQueryParameter("client_id", client).addQueryParameter("response_type", "code")
            .addQueryParameter("code_challenge", brokerDigest(verifier)).addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("redirect_uri", callback).addQueryParameter("state", state)
            .addQueryParameter("scope", "trade:read").build()
        withContext(Dispatchers.Main) { openBrowser(uri.toString()) }
        Triple(client, callback, server.awaitCode(state))
    }
    val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code)
        .add("redirect_uri", callback).add("code_verifier", verifier)
    return exchange(form, client)
}
