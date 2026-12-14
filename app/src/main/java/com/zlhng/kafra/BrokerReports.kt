package com.zlhng.kafra

import kotlinx.serialization.json.*
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

/** Only locally authored messages may reach status cards. Never expose an API body or URL. */
internal class BrokerFailure(val reason: String) : Exception(reason)

internal fun brokerDigest(text: String): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

private fun String.currencyCode() = uppercase().also { require(it.matches(Regex("[A-Z]{3}"))) }
private fun String.amount() = toDouble().also { require(it.isFinite()) }
private fun String.optionalAmount() = takeIf { isNotBlank() }?.amount()
private fun JsonObject.field(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()

internal data class BnmRates(val date: String, val rates: Map<String, Double>)

internal fun parseBnm(body: String): BnmRates {
    val reply = Json.parseToJsonElement(body).jsonObject
    require(reply.getValue("meta").jsonObject.field("quote") == "rm")
    val rates = mutableMapOf("MYR" to 1.0)
    val dates = mutableSetOf<String>()
    for (record in reply.getValue("data").jsonArray) {
        val row = record.jsonObject
        val currency = row.field("currency_code").currencyCode()
        val unit = row.field("unit").amount()
        val rate = row.getValue("rate").jsonObject
        val mid = rate.field("middle_rate").optionalAmount() ?: continue
        require(unit > 0 && mid > 0 && (mid / unit).isFinite() && currency != "MYR")
        dates.add(LocalDate.parse(rate.field("date")).toString())
        rates[currency] = mid / unit
    }
    // BNM's 11:30 session can contain null midrates. Do not lose the previous snapshot.
    if ("USD" !in rates) throw BrokerFailure("BNM has not published a USD midrate for this session.")
    return BnmRates(dates.single(), rates)
}

internal fun moomooResult(body: String): JsonElement {
    val result = Json.parseToJsonElement(body).jsonObject
    if (result.field("s") != "ok") throw BrokerFailure("moomoo declined the request. Check account permissions.")
    return result.getValue("d")
}

internal fun moomooAccounts(result: JsonElement): List<String> {
    val ids = result.jsonObject.getValue("accounts").jsonArray.map {
        // IDs can exceed Long.MAX_VALUE. Never round-trip through a floating point number.
        it.jsonObject.field("account_id").also { id -> require(id.matches(Regex("[0-9]{1,20}"))) }
    }.distinct()
    if (ids.isEmpty()) throw BrokerFailure("No authorized trading account. Reconnect and select an account.")
    return ids
}

internal fun moomooBalance(id: String, funds: JsonElement, positions: JsonElement, date: String): Balance {
    val account = funds.jsonObject
    val holdings = positions.jsonArray.map { row ->
        val item = row.jsonObject
        Holding(
            symbol = item.field("code").also { require(it.isNotBlank()) },
            units = item.field("qty").amount(),
            value = item.field("market_val").amount(),
            currency = item.field("currency").currencyCode(),
            gain = item.field("unrealized_pl").optionalAmount()
                ?: item.field("pl_val").takeIf { item.field("pl_val_valid") == "true" }?.optionalAmount()
        )
    }
    return Balance(
        provider = "moomoo", name = "Account •" + id.takeLast(4),
        currency = account.field("currency").currencyCode(), total = account.field("total_assets").amount(),
        date = date, holdings = holdings, cash = account.field("cash").optionalAmount(),
        id = "moomoo|" + brokerDigest(id)
    )
}

internal sealed interface FlexReply {
    data class Ready(val balances: List<Balance>) : FlexReply
    data class Request(val reference: String) : FlexReply
    data object Pending : FlexReply
}

private fun Element.elements(tag: String): List<Element> {
    val nodes = getElementsByTagName(tag)
    return List(nodes.length) { nodes.item(it) as Element }
}

private fun String.flexDate(): LocalDate = if ('-' in this) LocalDate.parse(this)
    else LocalDate.parse(this, DateTimeFormatter.BASIC_ISO_DATE)

private fun flexBalance(statement: Element): Balance {
    val id = statement.getAttribute("accountId").also { require(it.isNotBlank()) }
    val endDate = statement.getAttribute("toDate").flexDate()
    val nav = statement.elements("EquitySummaryByReportDateInBase").maxByOrNull {
        it.getAttribute("reportDate").ifBlank { endDate.toString() }.flexDate()
    }
    val date = nav?.getAttribute("reportDate")?.takeIf(String::isNotBlank)?.flexDate() ?: endDate
    val currency = sequenceOf(
        nav?.getAttribute("currency"),
        statement.elements("AccountInformation").firstOrNull()?.getAttribute("currency")
    ).filterNotNull().firstOrNull { it.length == 3 }
        ?: throw BrokerFailure("Include the base currency in the IBKR Flex query.")
    val total = nav?.getAttribute("total")?.optionalAmount()
        ?: statement.elements("ChangeInNAV").firstOrNull()?.getAttribute("endingValue")?.optionalAmount()
        ?: throw BrokerFailure("Include Total under Net Asset Value in the IBKR Flex query.")
    val cash = nav?.getAttribute("cash")?.optionalAmount()
        ?: statement.elements("CashReportCurrency").firstOrNull {
            it.getAttribute("currency") == "BASE_SUMMARY"
        }?.getAttribute("endingCash")?.optionalAmount()
    val holdings = statement.elements("OpenPosition").filter {
        it.getAttribute("levelOfDetail").uppercase() in setOf("", "SUMMARY") &&
            it.getAttribute("reportDate").ifBlank { date.toString() }.flexDate() == date
    }.map {
        Holding(
            symbol = it.getAttribute("symbol").also { symbol -> require(symbol.isNotBlank()) },
            units = it.getAttribute("position").amount(),
            value = it.getAttribute("positionValue").amount(),
            currency = it.getAttribute("currency").currencyCode(),
            gain = it.getAttribute("fifoPnlUnrealized").optionalAmount()
        )
    }
    return Balance(
        provider = "IBKR", name = "Account •" + id.takeLast(4), currency = currency.currencyCode(),
        total = total, date = date.toString(), holdings = holdings, cash = cash,
        id = "IBKR|" + brokerDigest(id)
    )
}

internal fun parseFlex(body: String): FlexReply {
    // Parse characters, never bytes with attacker-supplied encoding. No DTDs or external entities.
    require("<!DOCTYPE" !in body && "<!ENTITY" !in body)
    val builder = DocumentBuilderFactory.newInstance().apply {
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw BrokerFailure("Unsupported IBKR XML.") }
    val root = builder.parse(InputSource(StringReader(body.removePrefix("\uFEFF")))).documentElement
    if (root.tagName == "FlexStatementResponse") {
        fun text(tag: String) = root.elements(tag).firstOrNull()?.textContent?.trim()
        if (text("Status") == "Success") {
            val reference = requireNotNull(text("ReferenceCode")).also { require(it.isNotEmpty()) }
            return FlexReply.Request(reference)
        }
        return when (text("ErrorCode")) {
            "1019", "1009", "1004", "1005", "1006", "1007", "1008" -> FlexReply.Pending
            "1012", "1015" -> throw BrokerFailure("Renew your Flex token and reconnect.")
            "1013" -> throw BrokerFailure("Your IP address is outside this Flex token’s permitted range.")
            "1018" -> throw BrokerFailure("IBKR has limited requests. Try again later.")
            else -> throw BrokerFailure("IBKR declined the report. Check your Flex query ID and token.")
        }
    }
    require(root.tagName == "FlexQueryResponse")
    val balances = root.elements("FlexStatement").map(::flexBalance)
    require(balances.isNotEmpty() && balances.distinctBy { it.id }.size == balances.size)
    return FlexReply.Ready(balances)
}
