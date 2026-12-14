package com.zlhng.kafra

import kotlinx.serialization.Serializable
import java.time.YearMonth
import java.util.Locale

internal val aiProviders = listOf("Claude", "Gemini", "ChatGPT")

/** Monthly readings, not additional ledger transactions. Subscription and API amounts are independent. */
@Serializable
internal data class AiMonth(
    val provider: String, val month: String, val prompts: Int? = null,
    val input: Long? = null, val output: Long? = null,
    val subscription: Double? = null, val api: Double? = null,
    val currency: String = "USD", val plan: String = "", val nextBill: String = ""
)

@Serializable internal data class AiHistory(val records: List<AiMonth> = emptyList()) {
    fun renewals(day:java.time.LocalDate): List<AiMonth> = records
        .filter { it.nextBill.isNotEmpty() && it.month <= YearMonth.from(day).toString() }
        .groupBy { it.provider }.values.map { group -> group.maxBy { it.month } }
        .filter { it.nextBill in day.toString()..day.plusDays(7).toString() }
        .sortedBy { it.nextBill }
    fun at(provider:String, month:String) = records.firstOrNull { it.provider==provider && it.month==month }
        ?: AiMonth(provider,month)
    fun saved(item: AiMonth) = copy(records=records.filterNot { it.provider==item.provider && it.month==item.month } + item)
    fun withPrompts(provider: String, counts: Map<String, Int>) =
        counts.entries.fold(this) { history,(month,count) -> history.saved(history.at(provider, month).copy(prompts=count)) }
}

internal fun aiMerchant(description: String): String? {
    val s = description.uppercase(Locale.ROOT)
    return when {
        "ANTHROPIC" in s || "CLAUDE.AI" in s || "CLAUDE AI" in s -> "Claude"
        "GOOGLE GEMINI" in s || "GOOGLE *GEMINI" in s || "GOOGLE AI PRO" in s || "GOOGLE AI ULTRA" in s -> "Gemini"
        "OPENAI" in s || "CHATGPT" in s -> "ChatGPT"
        else -> null
    }
}

internal fun Ledger.aiPayments(provider: String, month: String) = classified()
    .filter { !it.transfer && it.amount < 0 && it.date.startsWith(month) && aiMerchant(it.description)==provider }

/** Provider exports can have many rows per month. Replacing monthly totals keeps re-import idempotent. */
internal fun parseAiCsv(source:String,provider:String,history:AiHistory):List<AiMonth> {
    require(source.length <= 2_000_000)
    val rows = csvRecords(source)
    val columns = rows.first().map { it.lowercase(Locale.ROOT).replace(Regex("[^a-z]"),"") }
    fun index(vararg labels:String) = columns.indexOfFirst { it in labels }
    val period = index("month","date","starttime","startdate","usagedate")
    val input = index("inputtokens","tokensinput","prompttokens")
    val output = index("outputtokens","tokensoutput","completiontokens")
    val cost = index("apicost","cost","amount","costusd","amountvalue")
    val code = index("currency","amountcurrency")
    require(period>=0 && (input>=0 || output>=0 || cost>=0) && rows.size>1)
    return rows.drop(1).groupBy { YearMonth.parse(it[period].take(7)).toString() }.map { (month,values) ->
        val old = history.at(provider,month)
        val currencies = values.map { it.getOrNull(code)?.uppercase(Locale.ROOT)?.ifBlank { "USD" } ?: "USD" }.distinct()
        val currency = if (cost<0) old.currency else currencies.single()
        require(currency.matches(Regex("[A-Z]{3}")) && (old.subscription == null || old.currency==currency))
        fun tokens(col:Int) = values.fold(0L) { total,row ->
            Math.addExact(total,row[col].replace(",","").toLong().also { require(it>=0) })
        }
        val apiCost = if (cost<0) old.api else values.sumOf {
            it[cost].removePrefix("$").toBigDecimal().also { amount -> require(amount.signum()>=0) }
        }.toDouble().also { require(it.isFinite()) }
        old.copy(input=if(input<0) old.input else tokens(input),
            output=if(output<0) old.output else tokens(output),api=apiCost,currency=currency)
    }
}
