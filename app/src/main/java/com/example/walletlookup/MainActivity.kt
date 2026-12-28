package com.example.walletlookup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

// Saved across a rotation or other configuration change (see MainActivity.onSaveInstanceState).

private const val STATE_LOCKED = "locked"

private const val STATE_CONFIG_CHANGE = "config_change"

private const val STATE_SHARED = "shared"

/** Back this soon from the app's own PIN screen and cancelling it there doesn't lock the app (it was just a cancel). */
private const val AUTH_GRACE_MS = 60_000L

private const val AUTH_GRACE_EVERY_TIME_MS = 15_000L

/** Behind the bat logo tile, in every theme. The app's colours are in Theme.kt. */
private val BatBlack = ComposeColor(0xFF000000)

/**
 * The lock as the last screen in this app process left it. Android can rebuild the screen while the app is in the
 * background (dark mode, font size or language changed meanwhile); the rebuilt one carries on from here and the
 * auto-lock time decides as usual. Once the process is closed this is gone, so a fresh start always locks.
 */
private object LockMemory {
    @Volatile var known = false
    @Volatile var locked = true
    @Volatile var backgroundAt = 0L
    @Volatile var screenWentOff = false
}

class MainActivity : FragmentActivity() {
    private lateinit var store: Store
    private var locked by mutableStateOf(false)
    private var themeMode by mutableStateOf(ThemeMode.DARK)
    private var lockEnabled by mutableStateOf(true)
    private var lockTimeout by mutableIntStateOf(0)
    private var shared by mutableStateOf<String?>(null)
    private var authInProgress = false
    private var backgroundAt = 0L
    /** The app left the screen while its own fingerprint/PIN prompt was open (e.g. for the phone's PIN screen). */
    private var stoppedInAuth = false
    /** Back from a long time on (or away from) that prompt: lock if it now ends without the fingerprint/PIN. */
    private var relockIfCancelled = false
    private var screenWentOff = false
    private var receiverRegistered = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (lockEnabled && store.lockOnScreenOff) {
                screenWentOff = true
                LockMemory.screenWentOff = true
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prompt // made now (not when first needed): a prompt left open over a screen rebuild reports here
        store = Store(this)
        // Recreated after a rotation (or other change): the shared text was already read from the intent and must not
        // be handled twice; one still waiting (e.g. behind the lock screen) comes back from the saved state.
        // Reopened from Recents after Back closed it: Android hands back the original share, already handled then.
        val fromRecents = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        shared = if (savedInstanceState == null) sharedText(intent).takeUnless { fromRecents }
            else savedInstanceState.getString(STATE_SHARED)
        I18n.load(this)
        historyPrefs = getSharedPreferences("history", MODE_PRIVATE)
        // Old saved histories of addresses that were only looked at once are cleared out, off the main thread.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { HistoryCache.prune(store.loadAddresses().map { it.address }) } }
        I18n.lang = store.language
        themeMode = store.theme
        lockEnabled = store.lockEnabled
        lockTimeout = store.lockTimeoutSec
        fiat = store.currency
        fiatRate = store.currencyRate
        // The lock always covers the whole app (locking only Wallets left the total visible on Home).
        // A rotation keeps the lock as it was; any other new start (first launch, or the system had closed the app)
        // locks, so nothing saved from an unlocked session can open it.
        locked = when {
            savedInstanceState != null && savedInstanceState.getBoolean(STATE_CONFIG_CHANGE) ->
                savedInstanceState.getBoolean(STATE_LOCKED)
            // Rebuilt in this same process while in the background: carry on as it was left; onStart then locks if
            // the auto-lock time has passed or the screen went off.
            savedInstanceState != null && LockMemory.known -> {
                backgroundAt = LockMemory.backgroundAt
                screenWentOff = LockMemory.screenWentOff
                LockMemory.locked
            }
            else -> lockEnabled && canAuthenticate()
        }
        UpdateState.load(applicationContext) // the daily check itself runs from onResume
        SelfUpdate.cleanUp(this)
        etherscanKey = store.etherscanKey
        tronGridKey = store.tronKey
        // Alerts can do nothing without the notification permission: if it was taken away, switch them off.
        if (store.alertsEnabled && !Alerts.canNotify(this)) store.alertsEnabled = false
        // Background alerts and the screen-off lock are extras: if either fails, the app still opens.
        runCatching { Alerts.apply(this) }
        receiverRegistered = runCatching {
            ContextCompat.registerReceiver(
                this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess

        setContent {
            val palette = paletteFor(themeMode)
            val dark = !palette.isLight
            DisposableEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose {}
            }
            // Behind the lock screen nothing is visible, so payments still notify until it's unlocked.
            LaunchedEffect(locked) { Alerts.appUnlocked = !locked }
            BatTheme(palette) {
                // The app stays alive under the lock screen, so unlocking returns to the exact page you were on
                // (a history, a transaction…) instead of starting again from Home.
                Box(Modifier.fillMaxSize()) {
                    App(
                        store = store,
                        themeMode = themeMode,
                        onThemeChange = { themeMode = it; store.theme = it },
                        lockAvailable = canAuthenticate(),
                        lockEnabled = lockEnabled,
                        // Turning the lock off (or relaxing it) asks for the fingerprint first, so whoever holds the
                        // unlocked phone can't simply switch it off.
                        onLockChange = { on ->
                            if (on) { lockEnabled = true; store.lockEnabled = true; updateRecentsPreview() }
                            else confirm("Turn off fingerprint lock") { lockEnabled = false; store.lockEnabled = false; updateRecentsPreview() }
                        },
                        lockTimeout = lockTimeout,
                        onLockTimeoutChange = { sec ->
                            if (sec <= lockTimeout) { lockTimeout = sec; store.lockTimeoutSec = sec }
                            else confirm("Change auto-lock time") { lockTimeout = sec; store.lockTimeoutSec = sec }
                        },
                        confirm = ::confirm,
                        shared = shared,
                        locked = locked,
                        onSharedHandled = {
                            shared = null
                            // Handled: take it off the intent too, so nothing can read and handle it a second time.
                            setIntent(Intent(intent).setAction(null))
                        },
                    )
                    if (locked) LockScreen(onUnlock = ::authenticate)
                }
            }
        }
    }

    /** "Share → Batwallet" from Telegram, a browser or any app delivers the shared text here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedText(intent)?.let { shared = it }
    }

    private fun sharedText(i: Intent?): String? = when {
        i?.action == Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        // A payment alert was tapped: its wallet opens (marked, so it isn't read as pasted text).
        i?.getStringExtra(Alerts.EXTRA_OPEN_WALLET) != null -> OPEN_WALLET + i.getStringExtra(Alerts.EXTRA_OPEN_WALLET)
        else -> null
    }

    override fun onDestroy() {
        if (receiverRegistered) runCatching { unregisterReceiver(screenOffReceiver) }
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        val away = SystemClock.elapsedRealtime() - backgroundAt
        // Lock again if the app was in the background longer than the chosen auto-lock time.
        val timedOut = backgroundAt > 0 && lockEnabled && canAuthenticate() && away >= lockTimeout * 1000L
        // Back from the app's own PIN screen (its fingerprint prompt, e.g. to reveal balances, still open): that isn't
        // leaving the app, so it doesn't lock now. How the prompt ends decides: the right PIN never locks; cancelling
        // it after a long time locks (see confirm).
        val ownPrompt = stoppedInAuth && authInProgress
        val relock = (screenWentOff && canAuthenticate()) || (timedOut && !ownPrompt)
        // With "Every time" the grace is short: cancelling a PIN screen you left open for a while locks.
        relockIfCancelled = timedOut && ownPrompt && away >= (if (lockTimeout == 0) AUTH_GRACE_EVERY_TIME_MS else AUTH_GRACE_MS)
        screenWentOff = false
        LockMemory.screenWentOff = false
        stoppedInAuth = false
        if (relock) locked = true
        backgroundAt = 0
        // Before anything is drawn: locked (or about to be decided by that prompt), the app's own content stays blank.
        if (locked || relockIfCancelled) hideContent() else showContent()
    }

    /** The app's windows while they're hidden (see [hideContent]). */
    private var hidden = emptyList<android.view.View>()

    /**
     * Blanks the app's content and any dialog or sheet above it. The lock screen is a window that takes a moment to
     * open; what is under it must not show until then. Done on leaving the app, so it's blank when it comes back.
     */
    private fun hideContent() {
        if (hidden.isEmpty()) {
            val content = findViewById<android.view.View>(android.R.id.content)
            val others = if (Build.VERSION.SDK_INT >= 29) android.view.inspector.WindowInspector.getGlobalWindowViews() else emptyList()
            hidden = listOfNotNull(content) + others.filter { it !== window.decorView }
        }
        hidden.forEach { it.alpha = 0f }
    }

    private fun showContent() {
        hidden.forEach { it.alpha = 1f }
        hidden = emptyList()
    }

    override fun onResume() {
        super.onResume()
        Alerts.appResumed = true
        // The app can stay open for days: the update check (at most once a day) also runs on coming back to it.
        lifecycleScope.launch { runCatching { dailyUpdateCheck(applicationContext) } }
        if (locked && !authInProgress) authenticate()
        updateRecentsPreview()
    }

    override fun onPause() {
        // Not in front any more (another app, the home screen, Recents, the screen off): payments notify again.
        Alerts.appResumed = false
        super.onPause()
    }

    /**
     * Recents opened over the app shows it live, before it is paused or stopped: its content goes as soon as it isn't
     * in front any more (in split screen it stays, both apps are in use), and comes back with it. From Android 10.
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) { if (!locked && !relockIfCancelled) showContent() }
        else if (!isChangingConfigurations && !isInMultiWindowMode && !locked && lockEnabled && canAuthenticate()) hideContent()
    }

    /** With the lock on, the Recents card shows no picture of the app (balances), like a banking app. */
    private fun updateRecentsPreview() {
        val show = !(lockEnabled && canAuthenticate())
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(show)
        // Before Android 13 only a "secure" window keeps its picture out of Recents (it also blocks screenshots).
        else if (show) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onStop() {
        super.onStop()
        // Remember when the app left the screen, also while a fingerprint prompt is open (leaving during it, e.g. while
        // revealing balances, must still lock). Not for a rotation.
        if (!isChangingConfigurations) {
            backgroundAt = SystemClock.elapsedRealtime()
            stoppedInAuth = authInProgress
            relockIfCancelled = false
            // For a screen Android rebuilds while the app is in the background (see LockMemory).
            LockMemory.known = true
            LockMemory.locked = locked
            LockMemory.backgroundAt = backgroundAt
            // The lock screen's own window stays (already locked: the rest is hidden).
            if (!locked && lockEnabled && canAuthenticate()) hideContent()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Only a configuration change (rotation, dark mode…) restores the lock state; see onCreate.
        outState.putBoolean(STATE_LOCKED, locked)
        outState.putBoolean(STATE_CONFIG_CHANGE, isChangingConfigurations)
        shared?.let { outState.putString(STATE_SHARED, it) }
    }

    /** Asks for the fingerprint (when the lock is on) before [onOk], e.g. to reveal hidden balances. */
    private fun confirm(title: String, onOk: () -> Unit) {
        if (!lockEnabled || !canAuthenticate()) { onOk(); return }
        authInProgress = true
        pendingOk = onOk
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder().setTitle(tr(title)).setAllowedAuthenticators(AUTHENTICATORS).build()
        )
    }

    /**
     * What a fingerprint prompt that is open is for: a confirmation's action, or null for unlocking the app. Not kept
     * when the screen is rebuilt (dark mode switched, a fold) while the prompt is open: the prompt then still reports
     * to the new screen ([prompt] is made in onCreate for that), and unlocks it.
     */
    private var pendingOk: (() -> Unit)? = null

    /** The one fingerprint prompt, made in onCreate so a prompt that outlives a screen rebuild reports to the new one. */
    private val prompt: BiometricPrompt by lazy {
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authInProgress = false
                relockIfCancelled = false
                val ok = pendingOk
                pendingOk = null
                if (ok != null) ok() else locked = false
                if (!locked) showContent()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                authInProgress = false
                // A confirmation cancelled after the app was left long enough to lock while it was open: lock now.
                if (pendingOk != null && relockIfCancelled) locked = true
                if (pendingOk != null) relockIfCancelled = false
                pendingOk = null
                if (!locked) showContent()
            }
        })
    }

    private fun canAuthenticate() =
        BiometricManager.from(this).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    private fun authenticate() {
        if (!canAuthenticate()) { locked = false; showContent(); return }
        authInProgress = true
        pendingOk = null
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(tr("Unlock"))
                .setSubtitle(tr("Use your fingerprint (or phone PIN)"))
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
        )
    }
}

/** The app icon (logo on its night-blue tile). */
@Composable
private fun BatLogo(size: Dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(BatBlack),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.ic_bat), contentDescription = null, modifier = Modifier.fillMaxSize().scale(1.45f))
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    // Its own full-screen window, created after any dialog or sheet that was open, so it covers those too: a QR
    // dialog or a transactions sheet is a separate window above the app's content, not something an overlay in
    // the content could hide. Back does nothing here (it must not reach the pages underneath).
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler {}
        Surface(Modifier.fillMaxSize()) {
            // Logo sits in the upper part of the screen so the system fingerprint sheet never covers it.
            Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.weight(0.5f))
                BatLogo(88.dp)
                Spacer(Modifier.weight(1f))
                PrimaryButton("Unlock", onUnlock, Modifier.widthIn(min = 200.dp))
            }
        }
    }
}

/** True while balances are hidden (Settings or the eye on the total card). */
val LocalHidden = staticCompositionLocalOf { false }

private val NUMBER = Regex("[0-9](?:[0-9.,\\u00a0\\u202f ]*[0-9])?")

/** Each number as the same four dots, so not even its length shows. */
internal fun hideNumbers(text: String): String = text.replace(NUMBER, "••••")

@Composable
fun hideable(text: String): String = if (LocalHidden.current) hideNumbers(text) else text

/** Marks a wallet to open (from a payment alert) among shared texts. */
private const val OPEN_WALLET = "\u0000open:"

private const val TAB_HOME = 0

private const val TAB_WALLETS = 1

private const val TAB_SETTINGS = 2

/** "just now", "5 min ago", "3 h ago" or a date. */
internal fun ago(time: Long): String {
    val min = (System.currentTimeMillis() - time) / 60_000
    return when {
        min < 1 -> tr("just now")
        min < 60 -> "$min " + tr("min ago")
        min < 24 * 60 -> "${min / 60} " + tr("h ago")
        else -> date(time / 1000)
    }
}

@Composable
private fun App(
    store: Store,
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    lockAvailable: Boolean,
    lockEnabled: Boolean,
    onLockChange: (Boolean) -> Unit,
    lockTimeout: Int,
    onLockTimeoutChange: (Int) -> Unit,
    confirm: (String, () -> Unit) -> Unit,
    /** Text shared to Batwallet from another app (Telegram, a browser…), waiting to be checked. */
    shared: String?,
    /** True while the lock screen covers the app: no dialogs may pop up over it. */
    locked: Boolean,
    onSharedHandled: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Opens where you left it: Home, Wallets or Contacts.
    var tab by rememberSaveable { mutableIntStateOf(if (store.lastPage == 0) TAB_HOME else TAB_WALLETS) }
    // Which of Wallets (0) / Contacts (1) the Wallets tab shows.
    var walletsPage by rememberSaveable { mutableIntStateOf(if (store.lastPage == 2) 1 else 0) }
    var address by rememberSaveable { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<ChainResult>>(emptyList()) }
    // The address [results] belong to: another address's balances are never shown, checked or saved for this one.
    var resultsFor by remember { mutableStateOf<String?>(null) }
    // The address and refresh round whose lookup last finished: the checks wait for it, not for older balances.
    var lookedUp by remember { mutableStateOf<Pair<String, Int>?>(null) }
    // Counts lookups, so a cancelled one that ends late can't switch off the newer one's loading state.
    val lookupRuns = remember { java.util.concurrent.atomic.AtomicInteger() }
    // The same for the safety check: a cancelled earlier run (its blocking requests still finishing) mustn't switch off
    // the spinner of the run that replaced it.
    val safetyRuns = remember { java.util.concurrent.atomic.AtomicInteger() }
    var message by remember { mutableStateOf<String?>(null) }
    var saved by remember {
        // One address saved twice (an older version could do it) crashes the Wallets list: keep the first, and save
        // the cleaned list so the phone recovers.
        val loaded = store.loadAddresses()
        val unique = loaded.distinctBy { it.address }
        if (unique.size != loaded.size) store.saveAddresses(unique)
        mutableStateOf(unique)
    }
    // Last synced balances of saved wallets, kept on the phone so they show instantly.
    var cache by remember {
        mutableStateOf(saved.mapNotNull { w -> store.loadCache(w.address)?.let { w.address to it } }.toMap())
    }
    var syncing by remember { mutableStateOf(setOf<String>()) }
    var failed by remember { mutableStateOf(setOf<String>()) }
    var syncJob by remember { mutableStateOf<Job?>(null) }
    var syncAgain by remember { mutableStateOf(false) }
    var safetyResult by remember { mutableStateOf<Safety?>(null) }
    var safetyLoading by remember { mutableStateOf(false) }
    // Why the safety check couldn't run at all (shown with a Retry button), and the Retry counter that re-runs it.
    var safetyError by remember { mutableStateOf<String?>(null) }
    var safetyRetry by remember { mutableIntStateOf(0) }
    // Set by Retry: run the checks again even when the saved ones are recent.
    var safetyForce by remember { mutableStateOf(false) }
    var homeHistory by remember { mutableStateOf<List<History>?>(null) }
    // The open address's transfers, newest first, for Home's recent list (worked out once per history).
    val homeRecent = remember(homeHistory) { homeHistory.orEmpty().flatMap { h -> h.items.map { h.network to it } }.sortedByDescending { it.second.time } }
    var historyFor by remember { mutableStateOf<String?>(null) }
    var hidden by remember { mutableStateOf(store.hideBalances) }
    var scanning by remember { mutableStateOf(false) }
    var receiveFor by remember { mutableStateOf<SavedAddress?>(null) }
    var fromWallets by rememberSaveable { mutableStateOf(false) }
    var recent by remember { mutableStateOf(store.loadRecentTimed()) }
    // Several addresses found in pasted/shared/scanned text (pick one), a transaction to look up, and the tools.
    var choices by remember { mutableStateOf<List<String>?>(null) }
    var choicesTx by remember { mutableStateOf<String?>(null) }
    var txCheckFor by remember { mutableStateOf<String?>(null) }
    var txInfo by remember { mutableStateOf<TxInfo?>(null) }
    var comparing by remember { mutableStateOf(false) }
    var sendChecking by remember { mutableStateOf(false) }
    var walletSort by remember { mutableStateOf(store.walletSort) }
    // Addresses you came from while following money through transactions (Back walks back along it).
    var trail by remember { mutableStateOf(listOf<String>()) }
    // A 0x address waiting for you to pick its network.
    var pendingEvm by remember { mutableStateOf<String?>(null) }
    var groupOrder by remember { mutableStateOf(store.groupOrder) }
    // Latest transfers across your wallets (shown on Home), and the one opened from there.
    // Up to 30 latest payments across your wallets (Home shows 5; "See all" the rest).
    var recentTx by remember { mutableStateOf(store.loadRecentTx()) }
    // Today's incoming payments (from the payment log), worked out again whenever Home's payments change.
    var todayDate by remember { mutableStateOf(java.time.LocalDate.now()) }
    LaunchedEffect(Unit) {
        // A new day starts at midnight, also while the app stays open.
        while (true) { delay(60_000); todayDate = java.time.LocalDate.now() }
    }
    var receivedToday by remember { mutableStateOf<PaymentTotals?>(null) }
    LaunchedEffect(recentTx, saved, todayDate) {
        val midnight = todayDate.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        // Not on the main thread: it goes through every wallet's payment log.
        receivedToday = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { paymentTotals(store, midnight, Long.MAX_VALUE) }.getOrNull()
        }
    }
    // Read again when you come back from Settings, where it is switched.
    val alertsOn = remember(tab, todayDate, recentTx) { store.alertsEnabled }
    var showMonths by remember { mutableStateOf(false) }
    // Forms that Android reopens after closing the app wait for the first unlock (dialogs are windows above the lock screen).
    var mayOpen by remember { mutableStateOf(!locked) }
    LaunchedEffect(locked) { if (!locked) mayOpen = true }
    // Pull-to-refresh on Home (and a payment arriving) bumps this to collect recent transactions again.
    var recentForce by remember { mutableIntStateOf(0) }
    var hideSmall by remember { mutableStateOf(store.hideSmall) }
    var homeTx by remember { mutableStateOf<Pair<String, Transfer>?>(null) }
    // Saved names by address, for history and transaction rows (built once per change, not every frame).
    val addressNames = remember(saved) { nameLabels(saved) }
    androidx.compose.runtime.SideEffect { lookalikeSource = saved }

    // Keep the exchange rate for the chosen currency fresh.
    LaunchedEffect(fiat) {
        // The rate moves slowly: asked for at most every 6 hours (picking another currency fetches its own).
        if (fiat == Fiat.USDT || System.currentTimeMillis() - store.currencyRateAt < 6 * 3_600_000L) return@LaunchedEffect
        val rate = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fetchFiatRate(fiat.code) }
        if (rate != null) { fiatRate = rate; store.currencyRate = rate }
    }

    /** 0x addresses are case-insensitive: use the saved spelling, so a wallet opened from anywhere is "yours". */
    fun canonical(a: String): String =
        sameKey(a).let { key -> saved.firstOrNull { sameKey(it.address) == key }?.address ?: a }

    /** Open an address on Home. A bare 0x address first asks which network it is on. */
    fun openAddress(a: String) {
        if (a.isEmpty() || detect(a) != AddrType.EVM || netOf(a) != null) { address = canonical(a); return }
        // Already saved: its network is known, so there's nothing to ask.
        val known = saved.filter { rawAddress(it.address).equals(a, ignoreCase = true) }
        if (known.size == 1) address = known.first().address else pendingEvm = a
    }
    /**
     * Pasted, shared or scanned text: one address opens straight away, several let you pick, and a transaction ID
     * is looked up. Returns false when nothing usable was found.
     */
    fun handleText(text: String): Boolean {
        val found = extractAddresses(text)
        // 0x + 64 characters is both an Aptos address and an EVM transaction ID: let you choose.
        val maybeTx = found.singleOrNull()?.let(::rawAddress)?.takeIf { HEX64_0X.matches(it) }
        choicesTx = maybeTx
        when {
            found.size == 1 && maybeTx == null -> openAddress(found[0])
            found.isNotEmpty() -> choices = found
            else -> {
                val hash = txHashIn(text) ?: return false
                txCheckFor = hash
            }
        }
        return true
    }
    LaunchedEffect(shared, locked) {
        // Shared text waits until the app is unlocked, so its dialog can't open on top of the lock screen.
        val text = shared?.takeIf { !locked } ?: return@LaunchedEffect
        onSharedHandled()
        // Full-screen pages would cover the result, so shared text always lands on Home (a fresh start: no Back
        // trail to the wallet you were on).
        scanning = false; txInfo = null; homeTx = null; historyFor = null
        trail = emptyList(); fromWallets = false
        tab = TAB_HOME
        if (text.startsWith(OPEN_WALLET)) {
            // From a payment alert: that wallet, as saved (with its network).
            address = canonical(text.removePrefix(OPEN_WALLET))
            return@LaunchedEffect
        }
        if (!handleText(text)) {
            android.widget.Toast.makeText(context, tr("No wallet address found"), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    var todayChange by remember { mutableStateOf<DayChange?>(null) }
    // Backup reminder: wallets or contacts changed after the last export (or there never was one) and that export
    // is over 30 days old. Days since it, 0 for "never".
    var lastBackup by remember { mutableStateOf(store.lastBackup) }
    val backupDue: Int? = remember(saved, lastBackup) {
        val changed = store.addressesChangedAt
        when {
            saved.isEmpty() || changed <= lastBackup -> null
            lastBackup == 0L -> 0
            else -> ((System.currentTimeMillis() - lastBackup) / 86_400_000L).toInt().takeIf { it >= 30 }
        }
    }
    // A Settings section Home asks to open (e.g. Backup from the reminder).
    var settingsRequest by remember { mutableStateOf<String?>(null) }
    var tokens by remember { mutableStateOf<List<TokenBalance>?>(null) }
    var tokensFor by remember { mutableStateOf<String?>(null) }

    fun remember(addr: String, fresh: List<ChainResult>): List<ChainResult> {
        // Networks that failed this time keep their last good result.
        val merged = keepLastGood(fresh, cache[addr]?.results.orEmpty())
        // A network that never answered is kept as "not known", never as zero; the others' balances still show.
        if (merged.any { it.error == null } && saved.any { it.address == addr }) {
            val c = Cached(merged, System.currentTimeMillis())
            cache = cache + (addr to c)
            store.saveCache(addr, c)
        }
        return merged
    }

    // When every wallet was last refreshed without a failure (kept across redraws; nothing on screen shows it).
    val lastFullSync = remember { java.util.concurrent.atomic.AtomicLong(0L) }

    suspend fun sync(addr: String) {
        val type = detect(addr) ?: return
        syncing = syncing + addr
        try {
            val merged = remember(addr, lookup(addr, type))
            failed = if (merged.any { it.error != null }) failed + addr else failed - addr
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = failed + addr
        } finally {
            syncing = syncing - addr
        }
    }

    /** Refresh every saved wallet, one at a time (gentle on the free APIs). */
    fun syncAll() {
        // Asked while one is running (a backup imported, say): run once more after it, so wallets added meanwhile
        // don't wait for the next refresh.
        if (syncJob?.isActive == true) { syncAgain = true; return }
        // Your wallets first, then contacts (their balances are shown but never counted in your total).
        // Three at a time: much faster than one by one, still gentle on the free services.
        syncJob = scope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(3)
            suspend fun all(list: List<SavedAddress>) = kotlinx.coroutines.coroutineScope {
                list.forEach { w -> launch { gate.acquire(); try { sync(w.address) } finally { gate.release() } } }
            }
            val done = HashSet<String>()
            do {
                syncAgain = false
                // A second round only fetches the wallets the first one didn't have.
                val now = saved.filter { !it.archived && it.address !in done }
                askTogether(now)
                all(now.filter { !it.contact })
                all(now.filter { it.contact })
                done += now.map { it.address }
            } while (syncAgain)
            // Only a refresh that worked counts as "just refreshed" (offline, it's tried again on coming back).
            if (failed.isEmpty()) lastFullSync.set(System.currentTimeMillis())
        }
    }

    fun updateSaved(list: List<SavedAddress>) {
        // Never the same address twice (two rows with one key crash the Wallets list).
        val unique = list.distinctBy { sameKey(it.address) }
        saved = unique
        store.saveAddresses(unique)
    }

    /** Edit a saved wallet in place. If its network changed, its saved balance starts fresh. */
    fun replaceWallet(old: SavedAddress, new: SavedAddress) {
        // Picking a network changes the saved address (0x… → 0x…@BSC). Its logged payments on that network (all of
        // them for "All networks") move to the new address instead of being wiped with the old one.
        val keptLog = if (new.address != old.address && rawAddress(new.address).equals(rawAddress(old.address), true)) {
            val net = netOf(new.address)
            store.loadActivity(old.address).filter { net == null || it.network == net }
        } else emptyList()
        updateSaved(saved.map { if (it.address == old.address) new.copy(pinned = old.pinned) else it })
        if (new.address != old.address) {
            store.forget(old.address, keptLog)
            if (keptLog.isNotEmpty()) store.saveActivity(new.address, keptLog)
            cache = cache - old.address
            if (!new.contact) scope.launch { sync(new.address) }
        }
    }
    /** Saves a wallet with everything from the dialog (name, folder, note, …). Editing keeps its place and pin. */
    fun save(w: SavedAddress) {
        val addr = w.address
        val isNew = saved.none { it.address == addr }
        updateSaved(
            if (isNew) saved + w
            else saved.map { if (it.address == addr) w.copy(pinned = it.pinned) else it }
        )
        if (isNew && !w.contact) {
            // Keep what's on screen as its first saved balance, or fetch it.
            if (addr == address && resultsFor == addr && results.isNotEmpty() && results.none { it.error != null }) remember(addr, results)
            else scope.launch { sync(addr) }
            // Record starting balances right away so the first payment after saving is noticed.
            if (store.alertsEnabled) Alerts.checkNow(context)
        }
    }

    // Runs every time the app opens or is unlocked (App only exists while unlocked).
    LaunchedEffect(Unit) { syncAll() }

    // Recent transactions for Home: every wallet asked at the same time (4 at once, 20 s each at most), and each
    // wallet's newest payments slot in as soon as they arrive. It runs on its own schedule (app opened, pull down,
    // a payment, every 3 minutes while open, wallets added or removed), and a new request never cancels one that's
    // running: it just runs once more afterwards. (Before, every balance refresh restarted it, so with frequent
    // alerts it rarely finished and Home kept showing old payments.)
    val recentRequests = remember { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    // Set by pull-down, a payment and wallet changes: the next round asks every wallet, not just the changed ones.
    val recentForced = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    // Per wallet: when its history was last fetched, and the balances it had then (its cached results, as text).
    val recentFetched = remember { HashMap<String, Pair<Long, String>>() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Every 3 minutes, only while Batwallet is on screen (not while it sits in Recents). The first round comes from
    // opening the app (below) and from coming back to it (the ON_START observer).
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { delay(3 * 60_000L); recentRequests.trySend(Unit) }
        }
    }
    // Back to the app from the background: refresh every balance and all of Home's recent transactions once.
    DisposableEffect(lifecycle) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stopped = true
            } else if (event == Lifecycle.Event.ON_START && stopped) {
                stopped = false
                // Away for a moment (copying an address from another app, say): what's on screen is seconds old,
                // so every wallet isn't fetched again. Pull down still refreshes at once.
                if (System.currentTimeMillis() - lastFullSync.get() >= 45_000L) {
                    syncAll()
                    recentForced.set(true)
                    recentRequests.trySend(Unit)
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(saved.count { !it.contact && !it.archived }, recentForce) { recentForced.set(true); recentRequests.trySend(Unit) }
    LaunchedEffect(Unit) {
        for (request in recentRequests) {
            // An exchange's own wallet (a known public one) moves other people's money all day: keep it off Home.
            // Your deposit addresses in an exchange folder still show.
            val mine = store.loadAddresses().filter { !it.contact && !it.archived && knownPlatform(it.address) == null }
            val keep = mine.map { it.address }.toSet()
            recentTx = recentTx.filter { it.first in keep }
            if (mine.isEmpty()) { store.saveRecentTx(recentTx); continue }
            // The 3-minute round only asks wallets whose balances changed since their last fetch, or that haven't
            // been asked for 15 minutes; pull-down, a payment and wallet changes ask all of them.
            val forced = recentForced.getAndSet(false)
            val now = System.currentTimeMillis()
            fun balancesOf(w: SavedAddress) = cache[w.address]?.results.orEmpty()
                .joinToString { "${it.chain}:${it.usdt.toPlainString()}:${it.usdc.toPlainString()}:${it.native.toPlainString()}" }
            val due = mine.filter { w ->
                val last = recentFetched[w.address]
                forced || last == null || last.second != balancesOf(w) || now - last.first > 15 * 60_000L
            }
            /** This wallet's payments for Home: its history plus what the alerts saw (exchange sends and dust left out). */
            suspend fun entries(w: SavedAddress, hist: List<History>) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val out = mutableListOf<Triple<String, String, Transfer>>()
                hist.forEach { h -> h.items.filter { it.incoming || !w.onExchange }.forEach { out += Triple(w.address, h.network, it) } }
                store.loadActivity(w.address).filter { (it.amount.signum() > 0 || !w.onExchange) && !isCoinDust(it.amount, it.symbol) }
                    .forEach { s ->
                        val incoming = s.amount.signum() > 0
                        out += Triple(w.address, s.network, Transfer(
                            incoming, s.amount.abs(), if (incoming) s.from else s.to, s.time, null, s.hash, s.from, s.to, s.symbol,
                        ))
                    }
                out
            }
            /**
             * This wallet's fresh rows, merged with the rest (duplicates once, newest first, 30 kept for "See all").
             * [failed]: the networks that didn't answer (null: none did); their old rows stay ([replaceRecent]).
             */
            fun merge(address: String, fresh: List<Triple<String, String, Transfer>>, failed: Set<String>?) {
                recentTx = replaceRecent(recentTx, address, fresh, failed)
                store.saveRecentTx(recentTx)
            }
            val gate = kotlinx.coroutines.sync.Semaphore(4)
            kotlinx.coroutines.coroutineScope {
                due.forEach { w ->
                    launch {
                        gate.acquire()
                        try {
                            val hist = withTimeoutOrNull(20_000) {
                                runCatching { history(w.address, activeNetworks(cache[w.address]?.results.orEmpty()), limit = 10) }.getOrNull()
                            }
                            val failed = hist?.filter { it.error != null }?.map { it.network }?.toSet()
                            // Asked again on the next round when nothing answered (no connection, say).
                            if (hist != null && (hist.isEmpty() || hist.any { it.error == null })) recentFetched[w.address] = now to balancesOf(w)
                            merge(w.address, entries(w, hist.orEmpty()), failed)
                            // Payments the alerts saw without details: look for them now, then show what was found.
                            runCatching { Alerts.resolveMissing(context, w) }
                            merge(w.address, entries(w, hist.orEmpty()), failed)
                        } finally {
                            gate.release()
                        }
                    }
                }
            }
        }
    }

    // Today's change of the saved-wallets total, recalculated whenever balances update.
    LaunchedEffect(cache, saved, syncing.isEmpty()) {
        // Not while wallets are syncing (each one finishing would restart it): it runs once they're all done.
        if (syncing.isNotEmpty()) return@LaunchedEffect
        todayChange = try {
            dayChange(distinctResults(saved.filter { !it.contact && !it.archived && !it.onExchange }) { cache[it] })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // A payment alert updates the saved balances in the background; show them right away.
    DisposableEffect(Unit) {
        val listener = store.onCacheChanged { addr ->
            store.loadCache(addr)?.let { c ->
                cache = cache + (addr to c)
                if (addr == address && !loading) {
                    results = c.results
                    resultsFor = addr
                }
            }
        }
        onDispose { store.stopListening(listener) }
    }
    // While Batwallet is open, check for payments every 20 seconds whatever the alert mode, so they show up (and
    // notify) within seconds instead of after a pull-down. Only while it's on screen; background checks are the
    // alert mode's job. With alerts off it refreshes balances every minute instead.
    LaunchedEffect(lifecycle) {
        var rounds = 0
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) {
            delay(20_000)
            if (store.alertsEnabled) {
                // In instant mode the service already checks every 30 seconds: no second loop on top of it.
                if (!WatchService.running) runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Alerts.checkWallets(context) } }
            } else if (++rounds % 3 == 0 && syncing.isEmpty()) {
                syncAll()
            }
        } }
    }
    // A payment came in (alerts recorded it): refresh every wallet's balance and Home's recent transactions,
    // not just that one wallet's balance. At most every 20 seconds, so a burst of payments is one refresh.
    DisposableEffect(Unit) {
        var last = 0L
        val listener = store.onActivityChanged { addr ->
            // Straight onto Home from what the alert saved (the full refresh below can take a while).
            store.loadAddresses().firstOrNull { it.address == addr && !it.contact && !it.archived && knownPlatform(it.address) == null }?.let { w ->
                val fresh = store.loadActivity(addr).filter { (it.amount.signum() > 0 || !w.onExchange) && !isCoinDust(it.amount, it.symbol) }.take(5).map { s ->
                    val incoming = s.amount.signum() > 0
                    Triple(addr, s.network, Transfer(incoming, s.amount.abs(), if (incoming) s.from else s.to, s.time, null,
                        s.hash, s.from, s.to, s.symbol))
                }
                recentTx = mergeRecent(fresh + recentTx)
                store.saveRecentTx(recentTx)
            }
            val now = System.currentTimeMillis()
            // Only while Batwallet is on screen: in the background the alerts keep watch, and coming back to the app
            // refreshes everything anyway.
            if (now - last > 20_000 && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                last = now
                recentForce++
                syncAll()
            }
        }
        onDispose { store.stopListening(listener) }
    }

    // Home: show the last saved result for this address at once, then fetch a fresh one.
    LaunchedEffect(address, refresh) {
        val a = address
        val round = refresh
        message = null
        lookedUp = null
        val t = lookupType(a) ?: run {
            results = emptyList()
            resultsFor = a
            // No lookup for this one: the previous address's (cancelled, still finishing) is no longer the latest.
            lookupRuns.incrementAndGet()
            loading = false
            // A mistyped one says so on its own card.
            if (a.isNotBlank() && !mistyped(a)) message = "Not a supported address. Check that it was copied completely."
            return@LaunchedEffect
        }
        val cached = cache[a]
        // Its saved balances show at once. Without them, a refresh of the same address keeps what's on screen, and a
        // new address starts empty (never with the previous address's balances).
        if (cached != null) {
            results = cached.results
            resultsFor = a
        } else if (resultsFor != a) {
            results = emptyList()
            resultsFor = a
        }
        val thisRun = lookupRuns.incrementAndGet()
        loading = true
        try {
            if (cached == null) delay(400) // debounce typing
            val merged = remember(a, lookup(a, t))
            results = merged
            resultsFor = a
            // Remember addresses you checked that aren't saved, for "Recently checked" on Home.
            if (saved.none { it.address == a } && merged.any { it.error == null }) {
                store.addRecent(a)
                recent = store.loadRecentTimed()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = if (results.isEmpty()) tr("Lookup failed") + ": " + tr(failureReason(e)) else "Couldn't refresh. Showing last saved balances."
        } finally {
            if (lookupRuns.get() == thisRun) loading = false
        }
        lookedUp = a to round
    }

    // Home: other tokens for the searched address, once its own balances have loaded.
    LaunchedEffect(address, loading) {
        val a = address
        if (tokensFor != a) { tokens = null; tokensFor = null }
        // Fetched again after every balance load (pull-down, Retry), not only the first time.
        if (loading || lookedUp?.first != a || resultsFor != a || results.isEmpty() || lookupType(a) == null) {
            return@LaunchedEffect
        }
        tokens = try {
            otherTokens(a, results)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        tokensFor = a
    }

    // Home: safety check + recent history for the searched address. Runs once per address and waits for this
    // address's own fresh balances so history only asks the networks where the wallet is used. It is keyed on the
    // address (and Retry) alone so a balance refresh finishing can't interrupt it halfway.
    LaunchedEffect(address, safetyRetry) {
        val a = address
        safetyError = null
        // Retry asked for it: run the checks again even when the saved ones are recent.
        val force = safetyForce
        safetyForce = false
        val thisSafety = safetyRuns.incrementAndGet()
        if (lookupType(a) == null) {
            safetyResult = null
            homeHistory = null
            safetyLoading = false
            return@LaunchedEffect
        }
        // The saved check and history show at once. The check runs again when it's over 6 hours old or a part of it
        // couldn't run last time; the history (for the last-5 list) refreshes quietly in the background.
        val saved = store.loadSafety(a)
        val fresh = !force && saved != null && saved.second.failed.isEmpty() &&
            System.currentTimeMillis() - saved.first < 6 * 3_600_000L
        safetyResult = saved?.second
        val savedHistory = HistoryCache.load(a)
        homeHistory = savedHistory
        safetyLoading = !fresh
        // The lookup running now (or the one Retry just started) must finish first, so the checks use this
        // address's fresh balances, not the previous address's or the old partial ones.
        val round = refresh
        try {
            val ready = withTimeoutOrNull(60_000) {
                snapshotFlow { !loading && lookedUp.let { it != null && it.first == a && it.second >= round } }.first { it }
            }
            val balances = if (resultsFor == a) results else emptyList()
            if (balances.isNotEmpty()) {
                val active = activeNetworks(balances)
                val h = history(a, active)
                // A network whose history didn't answer this time keeps its last saved transactions.
                val before = savedHistory.orEmpty().associateBy { it.network }
                val shown = h.map { n -> if (n.error != null) before[n.network] ?: n else n }
                homeHistory = shown
                HistoryCache.save(a, shown)
                if (!fresh) safety(a, h, active.orEmpty()).let { safetyResult = it; store.saveSafety(a, it) }
            } else if (!fresh) {
                safetyError = if (ready == null) "The balances took too long to load, so the checks couldn't start."
                    else "The balances didn't load, so the checks couldn't start."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!fresh) safetyError = failureReason(e)
        } finally {
            if (safetyRuns.get() == thisSafety) safetyLoading = false
        }
    }

    // A wallet opened from the Wallets tab is shown as a page on top of it; Back returns there.
    fun closeDetail() {
        if (trail.isNotEmpty()) {
            address = trail.last()
            trail = trail.dropLast(1)
            return
        }
        if (fromWallets) tab = TAB_WALLETS
        fromWallets = false
        address = ""
    }
    LaunchedEffect(tab, walletsPage, fromWallets) {
        if (tab != TAB_SETTINGS) store.lastPage = if (tab == TAB_WALLETS || fromWallets) 1 + walletsPage else 0
    }
    // Home's "Add wallet" opens the form on the Wallets tab.
    var addRequest by remember { mutableStateOf(false) }
    val snack = remember { androidx.compose.material3.SnackbarHostState() }
    // One message for all BSC wallets. It waits while History is open: that page says it itself.
    val bscLimit by bscLimitHit.collectAsState()
    LaunchedEffect(bscLimit, historyFor == null) {
        if (bscLimit && historyFor == null) {
            snack.showSnackbar(tr(BSC_LIMIT), duration = androidx.compose.material3.SnackbarDuration.Long)
            bscLimitHit.value = false
        }
    }
    /** Says what just happened, with Undo for a few seconds. */
    fun undoable(what: String, undo: () -> Unit) {
        snack.currentSnackbarData?.dismiss()
        scope.launch {
            if (snack.showSnackbar(what, tr("Undo"), duration = androidx.compose.material3.SnackbarDuration.Long) ==
                androidx.compose.material3.SnackbarResult.ActionPerformed) undo()
        }
    }
    fun pin(w: SavedAddress) = updateSaved(saved.map { if (it.address == w.address) it.copy(pinned = !it.pinned) else it })
    fun archive(list: List<String>, archive: Boolean) {
        val before = saved.filter { it.address in list }.associate { it.address to it.archived }
        // Un-archived: what arrived while archived isn't a new payment.
        if (!archive) store.clearSnapshots(list)
        updateSaved(saved.map { if (it.address in list) it.copy(archived = archive) else it })
        // Only what this changed goes back; anything else done since stays.
        undoable(tr(if (archive) "Archived" else "Unarchived") + if (list.size > 1) " (${list.size})" else "") {
            updateSaved(saved.map { w -> before[w.address]?.let { w.copy(archived = it) } ?: w })
        }
    }
    fun delete(w: SavedAddress) {
        updateSaved(saved.filter { it.address != w.address })
        store.forget(w.address)
        cache = cache - w.address
    }
    BackHandler(enabled = tab != TAB_HOME) { tab = TAB_HOME }
    // On Home, Back first clears a checked address instead of closing the app.
    BackHandler(enabled = tab == TAB_HOME && address.isNotEmpty()) { closeDetail() }

    val groups = saved.map { it.group }.filter { it.isNotBlank() }.distinct().sorted()
    // Tap a total (Home or Wallets) to hide amounts; showing them again asks for the fingerprint.
    val toggleHidden: () -> Unit = {
        if (hidden) confirm("Show balances") { hidden = false; store.hideBalances = false }
        else { hidden = true; store.hideBalances = true }
    }

    CompositionLocalProvider(LocalHidden provides hidden) {
    // Dialogs and full-screen pages opened from a tab take that tab's colour (a page in the pager sets its own).
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        snackbarHost = {
            androidx.compose.material3.SnackbarHost(snack) {
                androidx.compose.material3.Snackbar(it, shape = Radius.m, containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface, actionColor = MaterialTheme.colorScheme.inversePrimary)
            }
        },
        bottomBar = {
            // Plain bar, no tinted pill: only the chosen tab is gold.
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = ComposeColor.Transparent, unselectedIconColor = Muted, unselectedTextColor = Muted,
                )
                @Composable fun RowScope.item(selected: Boolean, icon: Int, label: String, onClick: () -> Unit) =
                    NavigationBarItem(selected = selected, onClick = onClick, colors = colors,
                        icon = { BatIcon(icon, size = 24.dp) }, label = { Text(label) })
                fun open(t: Int) {
                    if (fromWallets) { fromWallets = false; address = ""; trail = emptyList() }
                    tab = t
                }
                item(tab == TAB_HOME && !fromWallets, R.drawable.ic_house, "Home") { open(TAB_HOME) }
                item(tab == TAB_WALLETS || fromWallets, R.drawable.ic_wallet, "Wallets") { open(TAB_WALLETS) }
                item(tab == TAB_SETTINGS, R.drawable.ic_settings, "Settings") { tab = TAB_SETTINGS }
            }
        },
    ) { pad ->
        // Swipe left/right between Home, Wallets and Settings (the bottom bar and the pages stay in step).
        // Four pages in one row: Home, Wallets, Contacts, Settings. Every swipe moves exactly one page (Wallets and
        // Contacts used to be a pager inside this one, and handing a swipe from one to the other made it stutter).
        fun pageOf(t: Int) = when (t) { TAB_HOME -> 0; TAB_WALLETS -> 1 + walletsPage; else -> 3 }
        val pager = rememberPagerState(initialPage = pageOf(tab)) { 4 }
        LaunchedEffect(tab, walletsPage) {
            val target = pageOf(tab)
            if (pager.currentPage != target) pager.animateScrollToPage(target)
        }
        LaunchedEffect(pager) {
            snapshotFlow { pager.settledPage }.collect { p ->
                if (p == 1 || p == 2) walletsPage = p - 1
                val t = when (p) { 0 -> TAB_HOME; 1, 2 -> TAB_WALLETS; else -> TAB_SETTINGS }
                if (t != tab) {
                    if (fromWallets) { fromWallets = false; address = ""; trail = emptyList() }
                    tab = t
                }
            }
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().padding(pad),
            // While a wallet page is open, swiping is off so it can't be left half-way.
            userScrollEnabled = address.isEmpty(),
            beyondViewportPageCount = 1,
        ) { page ->
        // Only the page on screen takes the typing focus. The pager follows the focus, so with a sheet open it could slide
        // to another tab behind it, and an export then had nobody left to write the file.
        val onScreen = page == pager.targetPage
        Column(Modifier.fillMaxSize().focusProperties { onEnter = { if (!onScreen) cancelFocusChange() } }.focusGroup()) {
            when (page) {
                0 -> HomeTab(
                    receivedToday = receivedToday,
                    alertsOn = alertsOn,
                    onOpenMonths = {
                        // Nothing was ever logged because alerts are off: straight to the switch.
                        val logged = paymentTotals(store, 0, Long.MAX_VALUE)
                        if (!store.alertsEnabled && logged.inCount + logged.outCount == 0) { settingsRequest = "alerts"; tab = TAB_SETTINGS }
                        else showMonths = true
                    },
                    onOpenUpdate = { SelfUpdate.openInSettings = true; tab = TAB_SETTINGS },
                    backupDue = backupDue,
                    onOpenBackup = { settingsRequest = "backup"; tab = TAB_SETTINGS },
                    saved = saved,
                    cache = cache,
                    syncing = syncing,
                    address = address,
                    loading = loading,
                    message = message,
                    // Only this address's own balances (never the previous address's while the new ones load).
                    results = if (resultsFor == address) results else emptyList(),
                    groups = groups,
                    onRefresh = { if (detect(address) != null) refresh++; recentForce++; syncAll() },
                    onSave = { w ->
                        val existing = saved.firstOrNull { it.address == address }
                        if (existing != null && w.address != existing.address) { replaceWallet(existing, w); address = w.address }
                        else if (existing != null) replaceWallet(existing, w)
                        else { save(w); address = w.address }
                    },
                    safety = safetyResult,
                    safetyLoading = safetyLoading,
                    safetyError = safetyError,
                    // Balances missing or a network didn't answer: fetch them again too, then re-run the checks.
                    onRetrySafety = {
                        val own = if (resultsFor == address) results else emptyList()
                        if (own.isEmpty() || own.any { it.error != null }) refresh++
                        safetyForce = true
                        safetyRetry++
                    },
                    onHistory = { historyFor = address },
                    recentOf = { a ->
                        if (a != address) emptyList()
                        else homeRecent
                    },
                    onToggleHidden = toggleHidden,
                    onScan = { scanning = true },
                    onReceive = { receiveFor = it },
                    dayChange = todayChange,
                    tokens = tokens,
                    detail = address.isNotEmpty(),
                    backLabel = if (trail.isNotEmpty()) "Back" else if (fromWallets) "Wallets" else "Home",
                    onBack = { closeDetail() },
                    recent = recent.filter { r -> saved.none { it.address == r.first } },
                    onPaste = { handleText(it) },
                    onCheckTx = { txCheckFor = "" },
                    onCompare = { comparing = true },
                    onSendCheck = { sendChecking = true },
                    onOpen = { address = it },
                    platform = remember(address, homeHistory) { platformOf(address, homeHistory) },
                    // Also applied to the saved list, so sends from exchange wallets disappear straight away.
                    recentTx = recentTx.filter { (w, _, t) ->
                        (t.incoming || saved.firstOrNull { it.address == w }?.onExchange != true) && !isCoinDust(t.amount, t.symbol)
                    },
                    onOpenTx = { net, t -> homeTx = net to t },
                    mayOpen = mayOpen,
                    onAddWallet = { walletsPage = 0; tab = TAB_WALLETS; addRequest = true },
                    onPin = ::pin,
                    onArchive = { archive(listOf(it.address), !it.archived) },
                    onDelete = { delete(it); closeDetail() },
                    onClearRecent = {
                        val before = recent
                        store.clearRecent(); recent = emptyList()
                        undoable(tr("Recent checks cleared")) { store.saveRecent(before); recent = before }
                    },
                )
                1, 2 -> WalletsTab(
                    subPage = page - 1,
                    // Only the page on screen may take Back (a selection on a page next to it mustn't swallow it).
                    isCurrent = pager.settledPage == page,
                    onSubPage = { walletsPage = it },
                    // Between Wallets and Contacts only the list slides; the header stays put (see WalletsTab).
                    headerShift = {
                        val o = (pager.currentPage - page) + pager.currentPageOffsetFraction
                        if (page == 1) o.coerceIn(0f, 1f) else o.coerceIn(-1f, 0f)
                    },
                    saved = saved,
                    cache = cache,
                    syncing = syncing,
                    failed = failed,
                    mayOpen = mayOpen,
                    openAdd = addRequest && page == 1,
                    onOpenAddHandled = { addRequest = false },
                    onRefreshAll = { syncAll() },
                    onPick = { address = it.address; trail = emptyList(); fromWallets = true; tab = TAB_HOME },
                    onHistory = { historyFor = it.address },
                    onReceive = { receiveFor = it },
                    onSave = { w ->
                        save(w)
                    },
                    sort = walletSort,
                    onSort = { walletSort = it; store.walletSort = it },
                    onPin = ::pin,
                    onSwap = { a, b ->
                        // Dragging a wallet past another swaps their places.
                        val m = saved.toMutableList()
                        val i = m.indexOfFirst { it.address == a }
                        val j = m.indexOfFirst { it.address == b }
                        if (i >= 0 && j >= 0) { val x = m[i]; m[i] = m[j]; m[j] = x; updateSaved(m) }
                    },
                    groupOrder = groupOrder,
                    onEdit = { old, new -> replaceWallet(old, new) },
                    collapsedInit = store.collapsedGroups,
                    onCollapsedChange = { store.collapsedGroups = it },
                    onSwapGroups = { a, b, current ->
                        // Dragging a folder switches to your own order, starting from what is on screen. Folders not
                        // on screen (only archived wallets, hidden as small) keep their place in a custom order.
                        val list = (if (walletSort == WalletSort.CUSTOM) (groupOrder + current) else (current + groupOrder))
                            .distinct().toMutableList()
                        val i = list.indexOf(a)
                        val j = list.indexOf(b)
                        if (i >= 0 && j >= 0) {
                            list[i] = b; list[j] = a
                            groupOrder = list; store.groupOrder = list
                            walletSort = WalletSort.CUSTOM; store.walletSort = WalletSort.CUSTOM
                        }
                    },
                    hideSmall = hideSmall,
                    onHideSmall = { hideSmall = it; store.hideSmall = it },
                    onAdoptOrder = { order, folders ->
                        // Keep exactly what was on screen as the new custom order.
                        val pos = order.withIndex().associate { (i, a) -> a to i }
                        updateSaved(saved.sortedBy { pos[it.address] ?: Int.MAX_VALUE })
                        // Folders not on screen (archived, hidden as small) keep their place after the shown ones.
                        val all = (folders + groupOrder).distinct()
                        groupOrder = all; store.groupOrder = all
                        walletSort = WalletSort.CUSTOM; store.walletSort = WalletSort.CUSTOM
                    },
                    onToggleHidden = toggleHidden,
                    onArchive = ::archive,
                    onBulkFolder = { list, folder ->
                        val before = saved.filter { it.address in list }.associate { it.address to it.group }
                        undoable(if (folder.isEmpty()) tr("Moved out of folder") else tr("Moved to %s").replace("%s", folder)) {
                            updateSaved(saved.map { w -> before[w.address]?.let { w.copy(group = it) } ?: w })
                        }
                        updateSaved(saved.map { if (it.address in list && !it.contact) it.copy(group = folder) else it })
                    },
                    onBulkDelete = { list ->
                        updateSaved(saved.filter { it.address !in list })
                        list.forEach(store::forget)
                        cache = cache - list.toSet()
                    },
                    onRenameGroup = { old, new ->
                        updateSaved(saved.map {
                            if (it.group == old) it.copy(group = new, platform = if (it.platform == old) new else it.platform) else it
                        })
                        groupOrder = groupOrder.map { if (it == old) new else it }.distinct(); store.groupOrder = groupOrder
                        store.collapsedGroups = store.collapsedGroups.map { if (it == old) new else it }.toSet()
                    },
                    onDelete = ::delete,
                )
                else -> SettingsTab(
                    themeMode, onThemeChange, lockAvailable, lockEnabled, onLockChange, store,
                    lockTimeout = lockTimeout,
                    onLockTimeoutChange = onLockTimeoutChange,
                    openRequest = settingsRequest,
                    onOpenHandled = { settingsRequest = null },
                    lastBackup = lastBackup,
                    onBackedUp = { lastBackup = it },
                    confirm = confirm,
                    onImport = { imported, json ->
                        val known = saved.map { sameKey(it.address) }.toSet()
                        // A file that lists an address twice must not save it twice (two rows with one key crash the list).
                        // 0x addresses ignore letter case: 0xAbC… from this phone and 0xabc… from the backup are one.
                        val added = imported.filter { sameKey(it.address) !in known }.distinctBy { sameKey(it.address) }
                        // A new phone (nothing saved yet) also gets the backup's settings; otherwise yours stay.
                        if (saved.isEmpty()) {
                            store.importSettings(json)
                            hideSmall = store.hideSmall
                            walletSort = store.walletSort
                        }
                        updateSaved(saved + added)
                        // The backup's folder order: yours stays, folders only the backup knew are added after it.
                        groupOrder = store.importGroupOrder(json)
                        store.importTxNotes(json)
                        store.importPayments(json)
                        syncAll()
                        added.size
                    },
                    saved = saved,
                    locked = locked,
                )
            }
        }
        }
    }
    // Full-screen pages (the scanner, a transaction, a history) are drawn over the tabs instead of replacing them, so
    // the Wallets tab, Home's scroll and everything else are as you left them when you come back. The Surface is
    // opaque and takes every touch; their Back handlers are added after the ones above, so Back closes them first.
    val info = txInfo
    val opened = homeTx
    val historyAddress = historyFor
    if (scanning || info != null || opened != null || historyAddress != null) Surface(Modifier.fillMaxSize()) {
        when {
            scanning -> ScannerScreen(
                onResult = { scanning = false; if (!handleText(it)) openAddress(cleanAddress(it)) },
                onClose = { scanning = false },
            )
            info != null -> SlideIn {
                TransactionScreen(
                    info.network, info.transfer, addressNames,
                    onBack = { txInfo = null },
                    onOpenAddress = { a ->
                        if (address.isNotEmpty()) trail = trail + address
                        address = canonical(if (detect(a) == AddrType.EVM) withNet(a, info.network) else a)
                        txInfo = null
                        tab = TAB_HOME
                    },
                    onSaveContact = { a, n -> save(SavedAddress(n, if (detect(a) == AddrType.EVM) withNet(a, info.network) else a, contact = true)) },
                    neutral = true,
                    status = info.status,
                )
            }
            opened != null -> {
                val (net, t) = opened
                SlideIn {
                    TransactionScreen(
                        net, t, addressNames,
                        onBack = { homeTx = null },
                        onOpenAddress = { a ->
                            if (address.isNotEmpty()) trail = trail + address
                            address = canonical(if (detect(a) == AddrType.EVM) withNet(a, net) else a)
                            homeTx = null
                            tab = TAB_HOME
                        },
                        onSaveContact = { a, n -> save(SavedAddress(n, if (detect(a) == AddrType.EVM) withNet(a, net) else a, contact = true)) },
                    )
                }
            }
            historyAddress != null -> {
                val addr = historyAddress
                // Home's balances only when they are this address's own.
                val own = if (addr == address && resultsFor == address) results else emptyList()
                SlideIn {
                    HistoryScreen(
                        address = addr,
                        name = (saved.firstOrNull { it.address == addr }?.let(::walletLabel) ?: addressNames.labelFor(addr, netOf(addr))),
                        preloaded = if (addr == address) homeHistory else null,
                        networks = activeNetworks(cache[addr]?.results ?: own),
                        names = addressNames,
                        balances = cache[addr]?.results ?: own,
                        seen = remember(addr, cache) { store.loadActivity(addr) },
                        onClose = { historyFor = null },
                        onSaveContact = { a, net, n -> save(SavedAddress(n, if (detect(a) == AddrType.EVM) withNet(a, net) else a, contact = true)) },
                        onOpenAddress = { a, net ->
                            // Follow the money: open the other side of the transfer, remembering where we came from.
                            if (address.isNotEmpty()) trail = trail + address
                            address = canonical(if (detect(a) == AddrType.EVM) withNet(a, net) else a)
                            historyFor = null
                            tab = TAB_HOME
                        },
                    )
                }
            }
        }
    }
    }
    receiveFor?.let { ReceiveDialog(it) { receiveFor = null } }
    // Dialogs are windows above the lock screen's: these three can be opened by a result that arrives while locked
    // (a QR code read from a photo), so they wait, kept as they are, until the app is unlocked.
    if (!locked) choices?.let { list ->
        AddressChooser(
            list, onPick = { choices = null; tab = TAB_HOME; openAddress(it) }, onDismiss = { choices = null },
            txAlternative = choicesTx, onCheckTx = { choices = null; txCheckFor = it },
        )
    }
    // An update in progress (started in Settings) and, once after updating, what changed.
    // Dialogs are windows above the lock screen's, so none may open while locked; they show once it's unlocked.
    if (!locked) UpdateProgressDialog()
    if (showMonths && !locked) MonthsDialog(store, onAlerts = { showMonths = false; settingsRequest = "alerts"; tab = TAB_SETTINGS }) { showMonths = false }
    var whatsNew by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        if (justUpdated(context, saved.isNotEmpty())) releaseNotes(BatApp.appVersion(context))?.let {
            whatsNew = it
            markUpdateSeen(context)
        }
    }
    if (!locked) whatsNew?.let { WhatsNewDialog(BatApp.appVersion(context), it) { whatsNew = null } }
    // Open before the app locked: it stays (under the lock screen, which is a window above it), so its ID and search
    // survive locking. One asked for while locked (e.g. after picking a photo) waits for unlock instead of opening
    // above the lock screen.
    var txOpenBeforeLock by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(locked, txCheckFor) { if (!locked) txOpenBeforeLock = txCheckFor }
    if (!locked || txCheckFor == txOpenBeforeLock) txCheckFor?.let { initial ->
        // A new ID (e.g. shared while the dialog is open) starts the dialog afresh, with that ID and its search.
        key(initial) {
            TxCheckDialog(initial, onFound = { txCheckFor = null; txInfo = it }, onDismiss = { txCheckFor = null })
        }
    }
    if (comparing) CompareDialog { comparing = false }
    if (sendChecking) SendCheckDialog(onOpen = { sendChecking = false; tab = TAB_HOME; openAddress(it) }, onDismiss = { sendChecking = false })
    // After a crash, offer once to send the report to the developer.
    var crashAsk by remember {
        mutableStateOf(BatApp.lastCrash(context)?.takeIf { it.hashCode() != store.crashPrompted })
    }
    crashAsk?.takeIf { !locked }?.let { report ->
        fun done() { store.crashPrompted = report.hashCode(); crashAsk = null }
        AlertDialog(
            onDismissRequest = { done() },
            title = { Text("Batwallet closed unexpectedly") },
            text = { Text("Report the crash on GitHub so it can be fixed? The report has only app and phone details, no wallets.") },
            confirmButton = { TextButton(onClick = { done(); reportOnGitHub(context, report) }) { Text("Report on GitHub") } },
            dismissButton = { TextButton(onClick = { done() }) { Text("Not now") } },
        )
    }
    // First time on each tab: a few skippable tips.
    var tipsSeen by remember { mutableStateOf(store.tipsSeen) }
    val tipsFor = when { address.isNotEmpty() -> null; tab == TAB_WALLETS -> "wallets"; tab == TAB_SETTINGS -> "settings"; else -> "home" }
    if (!locked && crashAsk == null && tipsFor != null && tipsFor !in tipsSeen) {
        TipsDialog(
            TIPS.getValue(tipsFor),
            onDone = { tipsSeen = tipsSeen + tipsFor; store.tipsSeen = tipsSeen },
            onSkipAll = { tipsSeen = TIPS.keys; store.tipsSeen = tipsSeen },
        )
    }
    if (!locked) pendingEvm?.let { raw ->
        NetworkPicker(onDismiss = { pendingEvm = null }) { net ->
            pendingEvm = null
            address = canonical(withNet(raw, net))
        }
    }
    }
}

/** Pages opened on top (history, a transaction) slide in gently instead of popping up. */
@Composable
private fun SlideIn(content: @Composable () -> Unit) {
    val shown = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    androidx.compose.animation.AnimatedVisibility(
        visibleState = shown,
        enter = androidx.compose.animation.fadeIn(tween(220)) +
            androidx.compose.animation.slideInHorizontally(tween(280)) { it / 8 },
    ) { content() }
}
