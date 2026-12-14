package com.zlhng.kafra

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.Locale

val Gold = Color(0xFFEBC58B)
val Ink = Color(0xFFF6F2E9)
val Muted = Color(0xFFA5AFA9)
val SurfaceTone = Color(0xFF1B201F)
val Mint = Color(0xFF90D1B3)
val Coral = Color(0xFFF09582)
val CanvasTone = Color(0xFF101312)
val LineTone = Color(0xFF303634)
val LocalHidden = compositionLocalOf { false }

private val news = FontFamily(Font(R.font.newsreader))
@OptIn(ExperimentalTextApi::class)
private fun sansFace(weight: FontWeight) = Font(R.font.dm_sans, weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
private val sans = FontFamily(sansFace(FontWeight.Normal),sansFace(FontWeight.Medium),
    sansFace(FontWeight.SemiBold),sansFace(FontWeight.Bold))
private val type = Typography().run {
    fun TextStyle.sansStyle() = copy(fontFamily = sans)
    copy(displaySmall = displaySmall.copy(fontFamily = news),
        headlineLarge = headlineLarge.copy(fontFamily = news),
        headlineMedium = headlineMedium.copy(fontFamily = news),
        headlineSmall = headlineSmall.copy(fontFamily = news),
        titleLarge = titleLarge.sansStyle(), titleMedium = titleMedium.sansStyle(), titleSmall = titleSmall.sansStyle(),
        bodyLarge = bodyLarge.sansStyle(), bodyMedium = bodyMedium.sansStyle(), bodySmall = bodySmall.sansStyle(),
        labelLarge = labelLarge.sansStyle(), labelMedium = labelMedium.sansStyle(), labelSmall = labelSmall.sansStyle())
}

@Composable
fun KafraTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Gold, onPrimary = CanvasTone, primaryContainer = Color(0xFF493A25), onPrimaryContainer = Gold,
        secondary = Mint, onSecondary = CanvasTone, secondaryContainer = Color(0xFF333326), onSecondaryContainer = Gold,
        tertiary = Gold, background = CanvasTone, onBackground = Ink, surface = SurfaceTone,
        onSurface = Ink, surfaceVariant = Color(0xFF262D2B), onSurfaceVariant = Muted,
        surfaceContainer = SurfaceTone, surfaceContainerHigh = Color(0xFF272D2A),
        surfaceContainerHighest = Color(0xFF303733), surfaceContainerLow = Color(0xFF151917),
        outline = Color(0xFF646D68), outlineVariant = LineTone, error = Coral
    ), typography = type, shapes = Shapes(medium = RoundedCornerShape(16.dp),large = RoundedCornerShape(22.dp)),
        content = content)
}

@Composable
fun PageTitle(title:String, subtitle:String? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top=4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontFamily = news, fontSize = 38.sp, letterSpacing = (-1).sp, lineHeight = 42.sp)
            subtitle?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodyMedium) }
        }
        action?.invoke()
    }
}

@Composable
fun Panel(modifier:Modifier = Modifier, content:@Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = SurfaceTone, border = BorderStroke(1.dp, LineTone)) {
        Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(10.dp),content = content)
    }
}
@Composable fun Label(text:String) = Text(text.uppercase(Locale.ROOT),fontSize=11.sp,
    lineHeight=16.sp, letterSpacing=1.5.sp, fontWeight=FontWeight.SemiBold,color=Muted)

@Composable fun SectionTitle(title:String, action:String? = null, onAction:() -> Unit = {}) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        action?.let { TextButton(onClick = onAction) { Text(it) } }
    }
}

@Composable fun Tag(text:String,selected:Boolean,onClick:()->Unit) {
    FilterChip(selected,onClick,label={ Text(text,maxLines=1) },shape=RoundedCornerShape(24.dp),
        colors=FilterChipDefaults.filterChipColors(selectedContainerColor=Gold,selectedLabelColor=CanvasTone,
            labelColor=Muted), border=FilterChipDefaults.filterChipBorder(true,selected,borderColor=LineTone))
}

@Composable
fun Field(value:String,onChange:(String)->Unit,label:String,modifier:Modifier=Modifier,secret:Boolean=false) {
    OutlinedTextField(value,onChange,modifier.fillMaxWidth(),label={Text(label)},singleLine=true,
        shape=RoundedCornerShape(14.dp),visualTransformation=if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
fun Sheet(title:String,onClose:()->Unit,content:@Composable ColumnScope.()->Unit) {
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false,
        securePolicy=SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.padding(12.dp).widthIn(max=540.dp).fillMaxWidth().imePadding(),
            color=SurfaceTone,shape=RoundedCornerShape(26.dp), border=BorderStroke(1.dp,LineTone)) {
            Column(Modifier.padding(horizontal=20.dp,vertical=16.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(title,style=MaterialTheme.typography.headlineSmall,modifier=Modifier.weight(1f))
                    IconButton(onClick=onClose) { Icon(Icons.Rounded.Close,"Close") }
                }
                Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(vertical=6.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
            }
        }
    }
}

fun money(amount:Double,currency:String="MYR",hidden:Boolean=false):String {
    val code = if (currency == "MYR") "RM" else currency
    return if (hidden) "••••••" else "$code " + String.format(Locale.US,"%,.2f",amount)
}
