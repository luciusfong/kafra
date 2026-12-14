package com.zlhng.kafra

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun Double.aiMoney(code:String):String = if (this in 0.0000001..0.00999999) "$code <0.01" else money(this,code)
private fun Number.grouped() = String.format(Locale.US,"%,d",this)

@Composable
fun AiPanel(vault: Vault) {
    val history = vault.observe("ai",AiHistory())
    val ledger = vault.observe("ledger",Ledger())
    val hidden = LocalHidden.current
    var open by remember { mutableStateOf(false) }
    val now = YearMonth.from(today()).toString()
    val payments = remember(ledger,now) { aiProviders.associateWith { ledger.aiPayments(it,now) } }
    Panel(Modifier.clickable(enabled=!hidden) { open=true }) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("AI usage & billing",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
            Icon(Icons.Rounded.ChevronRight,"View AI usage",tint=Gold)
        }
        aiProviders.forEach { name ->
            val record = history.at(name,now)
            val amount = listOfNotNull(record.subscription, record.api)
            val charges = payments[name].orEmpty()
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(name,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                Text(if (hidden) "••••" else listOfNotNull(
                    record.prompts?.let { "${it.grouped()} prompts" },
                    if(amount.isNotEmpty()) amount.sum().aiMoney(record.currency) else if(charges.isNotEmpty())
                        "${charges.size} bank match(es)" else null
                ).joinToString("  ·  ").ifEmpty { "Add usage" },color=Muted,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (open && !hidden) AiDetail(vault,history,ledger) { open=false }
}

@Composable
private fun AiDetail(vault: Vault, history: AiHistory, ledger: Ledger, close: () -> Unit) {
    var provider by remember { mutableStateOf(aiProviders.first()) }
    var month by remember { mutableStateOf(YearMonth.from(today())) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var promptImport by remember { mutableStateOf(true) }
    var preview by remember { mutableStateOf(emptyList<AiMonth>()) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            working=true
            status=""
            try {
                val items = withContext(Dispatchers.IO) {
                    if (promptImport) {
                        val counts = requireNotNull(context.contentResolver.openInputStream(uri)).use {
                            parseChatUsage(provider,it)
                        }
                        counts.map { (period,count) -> history.at(provider,period).copy(prompts=count) }
                    } else {
                        val bytes = statementBytes(context,uri)
                        parseAiCsv(bytes.decodeToString(),provider,history)
                    }
                }
                preview=items.sortedByDescending { it.month }
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) {
                status=if(promptImport) "No dated prompts recognized. Use the extracted JSON for $provider."
                    else "Check the CSV columns, date format and currency. Use one billing currency per month."
            } finally { working=false }
        }
    }
    Sheet("AI usage & billing",close) {
        if (preview.isNotEmpty()) {
            Label("Import · $provider")
            Text("Replace ${if (promptImport) "prompt counts" else "included API totals"} for ${preview.size} month(s)? Other figures stay unchanged.")
            preview.forEach { record ->
                Text(record.month + "   " + if (promptImport) "${record.prompts} prompts"
                    else listOfNotNull(record.input?.let { "${it.grouped()} in" },record.output?.let { "${it.grouped()} out" },
                        record.api?.aiMoney(record.currency)).joinToString(" · "),style=MaterialTheme.typography.bodyMedium)
            }
            Button(onClick={
                vault.update("ai", AiHistory()) { records -> preview.fold(records) { all,row -> all.saved(row) } }
                month=YearMonth.parse(preview.first().month)
                status="Import saved."
                preview=emptyList()
            }) { Text("Confirm import") }
            TextButton(onClick={preview=emptyList()}) { Text("Cancel") }
            return@Sheet
        }
        if (working) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Reading the file on your device…")
            return@Sheet
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            aiProviders.forEach { name -> Tag(name,name==provider) { provider=name; status="" } }
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={month=month.minusMonths(1);status=""}) { Text("Prev") }
            Spacer(Modifier.weight(1f))
            Text(month.format(DateTimeFormatter.ofPattern("MMM yyyy",Locale.ENGLISH)),fontWeight=FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            TextButton(onClick={month=month.plusMonths(1);status=""}) { Text("Next") }
        }
        val current = history.at(provider,month.toString())
        val paid = remember(ledger,provider,month) { ledger.aiPayments(provider,month.toString()) }
        if (status.isNotBlank()) Text(status,color=Gold)
        Label("Billing · ${current.plan.ifBlank { provider }}")
        Text("Subscription   " + (current.subscription?.aiMoney(current.currency) ?: "—") +
            "     API   " + (current.api?.aiMoney(current.currency) ?: "—"), color=Ink)
        if (current.nextBill.isNotEmpty()) Text("Next charge · ${current.nextBill}",color=Gold)
        val billed = listOfNotNull(current.subscription,current.api)
        if (billed.isNotEmpty() && current.currency!="MYR")
            Text(ledger.myr(billed.sum(),current.currency)?.let { "Approx. ${money(it)} at the saved rate" }
                ?: "No saved conversion rate",color=Muted,style=MaterialTheme.typography.bodySmall)
        Text("Chat prompts   ${current.prompts?.grouped() ?: "—"}\nAPI tokens   ${current.input?.grouped() ?: "—"} in  ·  ${current.output?.grouped() ?: "—"} out")
        Text("These figures never add expenses to your ledger. Bank matches are shown separately.",
            style=MaterialTheme.typography.bodySmall,color=Muted)
        if (paid.isNotEmpty()) {
            Label("Possible bank matches")
            paid.forEach { Text("${it.date}   ${it.description.take(32)}   ${money(-it.amount,it.currency)}",style=MaterialTheme.typography.bodySmall) }
        }
        HorizontalDivider(color=LineTone)
        Label("Usage imports")
        Text(if (provider=="Gemini") "Choose Gemini Takeout MyActivity.json with English “Prompted” entries."
            else "Choose conversations.json from your extracted $provider export. Only prompt counts are saved.",
            style=MaterialTheme.typography.bodySmall,color=Muted)
        Text("API CSV columns — date, input_tokens, output_tokens, cost, currency. Dates use YYYY-MM or YYYY-MM-DD.",
            style=MaterialTheme.typography.bodySmall,color=Muted)
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick={promptImport=true; choose.launch(arrayOf("*/*"))}) { Text("Chat JSON") }
            OutlinedButton(onClick={promptImport=false; choose.launch(arrayOf("*/*"))}) { Text("API CSV") }
        }
        HorizontalDivider(color=LineTone)
        key(current) {
            AiEditor(current,paid,{ updated ->
                vault.update("ai",AiHistory()) { it.saved(updated) }
                status="Saved for $month."
            }, {
                vault.update("ai",AiHistory()) { it.copy(records=it.records-current) }
                status="Cleared for $month."
            })
        }
    }
}

@Composable private fun AiEditor(item:AiMonth,paid:List<Entry>,save:(AiMonth)->Unit,clear:()->Unit) {
    var plan by remember { mutableStateOf(item.plan) }
    var prompts by remember { mutableStateOf(item.prompts?.toString().orEmpty()) }
    var input by remember { mutableStateOf(item.input?.toString().orEmpty()) }
    var output by remember { mutableStateOf(item.output?.toString().orEmpty()) }
    var currency by remember { mutableStateOf(item.currency) }
    var subscription by remember { mutableStateOf(item.subscription?.toString().orEmpty()) }
    var api by remember { mutableStateOf(item.api?.toString().orEmpty()) }
    var date by remember { mutableStateOf(item.nextBill) }
    var message by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    Label("Edit monthly figures")
    Field(plan,{plan=it},"Plan name")
    Field(currency,{currency=it.uppercase(Locale.ROOT)},"Billing currency")
    Field(subscription,{subscription=it},"Subscription amount")
    paid.forEach { charge ->
        TextButton(onClick={subscription=(-charge.amount).toString();currency=charge.currency},
            enabled=api.isBlank() || currency==charge.currency) {
            Text("Use ${money(-charge.amount,charge.currency)} from ${charge.date}")
        }
    }
    Field(date,{date=it},"Next bill · YYYY-MM-DD")
    Field(api,{api=it},"API cost")
    Field(prompts,{prompts=it},"Chat prompts")
    Field(input,{input=it},"API input tokens")
    Field(output,{output=it},"API output tokens")
    if (message.isNotEmpty()) Text(message,color=Gold)
    Button(onClick={
        fun String.amount() = takeIf { isNotBlank() }?.trim()?.toDouble()?.also { require(it.isFinite() && it>=0) }
        fun String.count() = takeIf { isNotBlank() }?.trim()?.toLong()?.also { require(it>=0) }
        try {
            require(currency.matches(Regex("[A-Z]{3}")))
            if (date.isNotBlank()) LocalDate.parse(date)
            val count=prompts.count()?.let { Math.toIntExact(it) }
            save(item.copy(plan=plan.trim(),prompts=count,subscription=subscription.amount(),currency=currency,
                api=api.amount(),input=input.count(),output=output.count(),nextBill=date.trim()))
            message="Saved."
        } catch (_:Exception) { message="Check the currency, date and non-negative numbers." }
    },modifier=Modifier.fillMaxWidth()) { Text("Save month") }
    TextButton(onClick={if(deleting) clear() else deleting=true}) {
        Text(if (deleting) "Confirm clearing this month" else "Clear this month",color=Coral)
    }
}
