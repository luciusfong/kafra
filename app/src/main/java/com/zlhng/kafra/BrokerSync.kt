package com.zlhng.kafra

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

@Serializable
data class BrokerStatus(val lastSync: String = "", val error: String = "")

@Serializable
internal data class FlexAuth(val query: String, val token: String)

private const val FLEX_URL = "https://ndcdyn.interactivebrokers.com/AccountManagement/FlexWebService/"
private const val BNM_URL = "https://api.bnm.gov.my/public/exchange-rate"

private val brokerClient by lazy {
    http.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(24, TimeUnit.SECONDS).cache(null).build()
}

internal fun brokerHttp(request: Request): String {
    val secureRequest = request.newBuilder().header("Cache-Control", "no-store").build()
    return brokerClient.newCall(secureRequest).execute().use { response ->
        if (!response.isSuccessful) {
            val reason = when {
                response.code == 429 -> "Too many requests. Try again later."
                request.url.host == "webapi.moomoo.com" && response.code in listOf(400, 401, 403) ->
                    "moomoo rejected the request. Reconnect with read access."
                else -> "Service returned HTTP " + response.code + ". Try again later."
            }
            throw BrokerFailure(reason)
        }
        val body = response.body ?: throw BrokerFailure("No report was returned.")
        if (body.source().request(8L * 1024 * 1024 + 1)) throw BrokerFailure("This report exceeds 8 MB.")
        body.string()
    }
}

private suspend fun fetchFlex(auth: FlexAuth): List<Balance> {
    fun call(action: String, id: String): FlexReply {
        val url = (FLEX_URL + action).toHttpUrl().newBuilder()
            .addQueryParameter("v", "3").addQueryParameter("t", auth.token).addQueryParameter("q", id)
            .build()
        val request = Request.Builder().url(url).header("User-Agent", "Kafra/1.0").build()
        return parseFlex(brokerHttp(request))
    }
    val start = call("SendRequest", auth.query)
    if (start !is FlexReply.Request) throw BrokerFailure("IBKR is busy. Please retry shortly.")
    // Stay on IBKR's fixed HTTPS host. Never follow an arbitrary URL from the report.
    for (wait in listOf(1L, 2L, 4L, 8L, 12L, 16L)) {
        delay(wait * 1000)
        when (val reply = call("GetStatement", start.reference)) {
            is FlexReply.Ready -> return reply.balances
            is FlexReply.Pending -> continue
            else -> break
        }
    }
    throw BrokerFailure("IBKR is still generating the report. Try again in a few minutes.")
}

private suspend fun fetchMoomoo(auth: MoomooAuth): List<Balance> {
    suspend fun get(path: String): kotlinx.serialization.json.JsonElement {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(MOOMOO_API + "/api/v1.0/accounts/" + path)
            .header("Authorization", "Bearer " + auth.access).build()
        return moomooResult(brokerHttp(request))
    }
    val date = today().toString()
    return moomooAccounts(get("authorized_trd_accs")).map { id ->
        moomooBalance(id, get(id + "/funds?currency=MYR"), get(id + "/positions"), date)
    }
}

private fun fetchRates(): BnmRates {
    fun get(url: String): BnmRates {
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.BNM.API.v1+json").build()
        return parseBnm(brokerHttp(request))
    }
    return try {
        get(BNM_URL)
    } catch (_: BrokerFailure) {
        // The 11:30 indicative session may not publish midrates. Use the latest 17:00 close.
        get(BNM_URL + "?session=1700&quote=rm")
    }
}

private val brokerLocks = listOf("BNM", "IBKR", "moomoo").associateWith { Mutex() }

internal fun Vault.brokerConnected(provider: String): Boolean =
    provider == "BNM" || secret("broker." + provider).isNotBlank()

internal suspend fun disconnectBroker(vault: Vault, provider: String) = withContext(Dispatchers.IO) {
    brokerLocks.getValue(provider).withLock {
        vault.setSecret("broker." + provider, "")
        vault.put("brokerStatus." + provider, BrokerStatus())
    }
}

/** A failed sign-in or partial report never replaces a working connection or any balances. */
internal suspend fun syncBroker(
    vault: Vault,
    provider: String,
    flex: FlexAuth? = null,
    openBrowser: ((String) -> Unit)? = null
) = withContext(Dispatchers.IO) {
    brokerLocks.getValue(provider).withLock {
        val key = "broker." + provider
        val statusKey = "brokerStatus." + provider
        val existing = vault.secret(key)
        if (provider != "BNM" && existing.isBlank() && flex == null && openBrowser == null) return@withLock
        try {
            when (provider) {
                "BNM" -> {
                    val rates = fetchRates()
                    currentCoroutineContext().ensureActive()
                    vault.update("ledger", Ledger()) {
                        if (rates.date >= it.rateDate) it.copy(rates = rates.rates, rateDate = rates.date) else it
                    }
                }
                "IBKR" -> {
                    val auth = flex ?: json.decodeFromString<FlexAuth>(existing)
                    val report = fetchFlex(auth)
                    currentCoroutineContext().ensureActive()
                    vault.recordBalances(report)
                    if (flex != null) vault.setSecret(key, json.encodeToString(auth))
                }
                "moomoo" -> {
                    val auth = if (openBrowser == null) json.decodeFromString<MoomooAuth>(existing).renewIfNeeded()
                        else authorizeMoomoo(openBrowser)
                    val report = fetchMoomoo(auth)
                    currentCoroutineContext().ensureActive()
                    vault.recordBalances(report)
                    vault.setSecret(key, json.encodeToString(auth))
                }
            }
            val timestamp = LocalDateTime.now(Malaysia).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            vault.put(statusKey, BrokerStatus(lastSync = timestamp))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val message = when (e) {
                is BrokerFailure -> e.reason
                is IOException -> "Could not connect. Check your network and try again."
                else -> when (provider) {
                    "IBKR" -> "Check the report fields, XML format and date format in the Flex query."
                    "moomoo" -> "Could not read account data. Check your browser and account permissions."
                    else -> "No usable midrates were returned. Try again after the next BNM update."
                }
            }
            vault.update(statusKey, BrokerStatus()) { it.copy(error = message) }
        }
    }
}

suspend fun refreshFx(vault: Vault) = syncBroker(vault, "BNM")

suspend fun refreshBrokers(vault: Vault) = coroutineScope {
    for (provider in brokerLocks.keys) launch { syncBroker(vault, provider) }
}
