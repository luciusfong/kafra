package com.zlhng.kafra

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

private const val LOCK = "lock"
private const val AUTH = BiometricManager.Authenticators.BIOMETRIC_WEAK
private val pages = listOf("Wealth", "Discover", "Today")
private val symbols = listOf(Icons.Rounded.AccountBalanceWallet, Icons.Rounded.Explore, Icons.Rounded.WbSunny)

class MainActivity : FragmentActivity() {
    private var vault by mutableStateOf<Vault?>(null)
    private var failed by mutableStateOf(false)
    private var locked by mutableStateOf(false)
    private var page by mutableIntStateOf(0)
    private var quick by mutableStateOf<String?>(null)
    private var authenticating = false
    private var pending: (() -> Unit)? = null
    private lateinit var prompt: BiometricPrompt

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        page = savedInstanceState?.getInt("page") ?: if (intent.getBooleanExtra("today",false)) 2 else 0
        quick = if (savedInstanceState == null) intent.getStringExtra(QUICK) else savedInstanceState.getString(QUICK)
        prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    locked = false
                    pending?.invoke()
                    pending = null
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authenticating = false
                    pending = null
                }
            })
        setContent {
            KafraTheme {
                val db = vault
                Surface(color=CanvasTone, modifier=Modifier.fillMaxSize()) {
                    if (db == null) Box(contentAlignment = Alignment.Center) {
                        if (failed) Text("Could not open encrypted storage. Restart Kafra to try again.",
                            Modifier.padding(24.dp)) else CircularProgressIndicator()
                    } else {
                        Shell(db,page,{ page = it },{ authenticate(it) })
                        // A form opened after the lock screen would cover it, so wait until Kafra is unlocked.
                        val adding = quick
                        if (locked) LockScreen { authenticate() }
                        else if (adding != null) key(adding) { QuickAdd(db, adding) { quick = null } }
                    }
                }
            }
        }
        lifecycleScope.launch {
            val db = try { withContext(Dispatchers.IO) { Vault.get(applicationContext) } }
            catch (_: Exception) { failed = true; return@launch }
            locked = db.read(LOCK,false)
            vault = db
            scheduleToday(applicationContext)
            scheduleRefresh(applicationContext)
            scheduleCommute(applicationContext, db.read(COMMUTE, Commute()).downloads)
        }
    }

    private fun authenticate(onSuccess: (() -> Unit)? = null) {
        if (authenticating) return
        pending = onSuccess
        authenticating = true
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle("Verify your identity").setSubtitle("Kafra · Private access")
            .setAllowedAuthenticators(AUTH).setNegativeButtonText("Cancel").build())
    }

    override fun onStop() {
        if (vault?.read(LOCK,false) == true) locked = true
        super.onStop()
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putInt("page", page)
        state.putString(QUICK, quick)
        super.onSaveInstanceState(state)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("today",false)) page = 2
        intent.getStringExtra(QUICK)?.let { quick = it }
    }
}

@Composable private fun LockScreen(unlock: () -> Unit) {
    Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,
        dismissOnClickOutside=false,usePlatformDefaultWidth=false,decorFitsSystemWindows=false,
        securePolicy=SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize(),color=CanvasTone) {
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                Icon(Icons.Rounded.Fingerprint,null,tint=Gold,modifier=Modifier.size(48.dp))
                Spacer(Modifier.height(18.dp))
                Text("Kafra is locked",style=MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(22.dp))
                Button(onClick=unlock) { Text("Unlock with biometrics") }
            }
        }
    }
}

@Composable
private fun Shell(vault:Vault, page:Int, select:(Int)->Unit, verify:(()->Unit)->Unit) {
    val hidden = vault.observe("masked",false)
    var settings by rememberSaveable { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder()
    val diskError by vault.writeFailed.collectAsState()
    CompositionLocalProvider(LocalHidden provides hidden) {
        Scaffold(containerColor=CanvasTone, contentColor=Ink, topBar={
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().height(58.dp).padding(start=14.dp,end=10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_kafra),null,Modifier.size(36.dp),tint=androidx.compose.ui.graphics.Color.Unspecified)
                    Spacer(Modifier.width(7.dp))
                    Text("KAFRA",fontSize=13.sp,letterSpacing=3.sp,fontWeight=FontWeight.Bold,color=Gold)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick={vault.put("masked",!hidden)}) {
                        Icon(if(hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            if(hidden) "Show balances" else "Hide balances",tint=Muted)
                    }
                    IconButton(onClick={settings=true}) { Icon(Icons.Rounded.Settings,"Settings",tint=Muted) }
                }
                if (diskError) Text("A change could not be saved. Export a backup before closing Kafra.",
                    color=Coral, modifier=Modifier.padding(16.dp))
            }
        }, bottomBar={
            Column {
                HorizontalDivider(color=LineTone)
                NavigationBar(containerColor=CanvasTone,tonalElevation=0.dp) {
                    pages.forEachIndexed { index,name ->
                        NavigationBarItem(page==index, onClick={select(index)},
                            icon={Icon(symbols[index],null)},label={Text(name)},
                            colors=NavigationBarItemDefaults.colors(selectedIconColor=Gold,selectedTextColor=Gold,
                                indicatorColor=ColorChip, unselectedIconColor=Muted,unselectedTextColor=Muted))
                    }
                }
            }
        }) { insets ->
            Box(Modifier.padding(insets).consumeWindowInsets(insets).fillMaxSize()) {
                holder.SaveableStateProvider(page) {
                    when(page) {
                        0 -> WealthScreen(vault)
                        1 -> DiscoverScreen(vault)
                        2 -> TodayScreen(vault)
                    }
                }
            }
        }
        if (settings) SettingsSheet(vault,verify) { settings=false }
    }
}
private val ColorChip = androidx.compose.ui.graphics.Color(0xFF353022)

private fun scheduleRefresh(context: Context) {
    val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val daily = PeriodicWorkRequestBuilder<DailyRefresh>(24,TimeUnit.HOURS)
        .setConstraints(constraints).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork("daily-data",ExistingPeriodicWorkPolicy.KEEP,daily)
}

class DailyRefresh(context:Context, params:WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val vault = Vault.get(applicationContext)
        val refreshes = listOf<suspend () -> Unit>({refreshBrokers(vault)}, {refreshFeeds(vault)},
            {refreshGoogle(applicationContext,vault)})
        val results = refreshes.map { refresh ->
            async {
                try { refresh(); true }
                catch (e:CancellationException) { throw e }
                catch (_:Exception) { false }
            }
        }.awaitAll()
        vault.flush()
        if (results.none { it } && runAttemptCount < 2) Result.retry() else Result.success()
    }
}
