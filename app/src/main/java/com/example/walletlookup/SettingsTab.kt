package com.example.walletlookup

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// The Settings tab and the rows it is made of.

@Composable
private fun RadioRow(selected: Boolean, title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(title), fontWeight = if (selected) FontWeight.SemiBold else null)
            if (subtitle != null) {
                Text(tr(subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // The chosen one has a tick (a screen reader says "selected").
        if (selected) BatIcon(R.drawable.ic_check, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = Space.m))
    }
}

private val LOCK_TIMES = listOf(0 to "Every time", 60 to "1 min", 120 to "2 min", 180 to "3 min", 300 to "5 min")

@Composable
internal fun SettingsTab(
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    lockAvailable: Boolean,
    lockEnabled: Boolean,
    onLockChange: (Boolean) -> Unit,
    store: Store,
    lockTimeout: Int,
    onLockTimeoutChange: (Int) -> Unit,
    /** A section Home asked to open ("backup"), cleared with [onOpenHandled] once opened. */
    openRequest: String?,
    onOpenHandled: () -> Unit,
    lastBackup: Long,
    onBackedUp: (Long) -> Unit,
    /** Asks for the fingerprint (when the lock is on) before relaxing a lock setting. */
    confirm: (String, () -> Unit) -> Unit,
    /** The wallets read from a backup, and the backup's text (for its folder order). Returns how many were new. */
    onImport: (List<SavedAddress>, String) -> Int,
    saved: List<SavedAddress>,
    /** True while the lock screen covers the app: no sheet or dialog may open over it. */
    locked: Boolean = false,
) {
    val context = LocalContext.current
    var backupMessage by remember { mutableStateOf<String?>(null) }
    var keyText by remember { mutableStateOf(store.etherscanKey) }
    var savedKey by remember { mutableStateOf(store.etherscanKey) }
    var tronText by remember { mutableStateOf(store.tronKey) }
    var tronSaved by remember { mutableStateOf(store.tronKey) }
    // A key can't be read back anywhere in the app, so clearing it asks first.
    var clearKey by remember { mutableStateOf<(() -> Unit)?>(null) }
    val scope = rememberCoroutineScope()
    // Switching currency: its exchange rate loads first; the old currency stays until it has.
    // The currency whose rate is loading (shown on its row).
    var pendingCurrency by remember { mutableStateOf<Fiat?>(null) }
    fun pickCurrency(f: Fiat) {
        if (f == fiat || pendingCurrency != null) return
        // USD and USDT need no rate.
        if (f == Fiat.USD || f == Fiat.USDT) {
            fiat = f; fiatRate = 1.0; store.currency = f; store.currencyRate = 1.0
            return
        }
        pendingCurrency = f
        // In the screen's scope, not this page's: leaving Settings mustn't cancel the switch halfway.
        ((context as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope ?: scope).launch {
            try {
                val rate = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fetchFiatRate(f.code) }
                if (rate != null) {
                    // Currency and rate change together, so amounts are never shown (or saved) with another currency's rate.
                    fiat = f; fiatRate = rate; store.currency = f; store.currencyRate = rate
                } else {
                    android.widget.Toast.makeText(context, tr("Couldn't load the exchange rate. Try again when you're online."),
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingCurrency = null
            }
        }
    }
    // Backup with an optional password: the file content is prepared (and encrypted) first, then saved.
    var askExport by remember { mutableStateOf(false) }
    var exportContent by remember { mutableStateOf<String?>(null) }
    // Whether that content is password-protected (kept through a restart, unlike the content itself).
    var exportLocked by rememberSaveable { mutableStateOf(false) }
    var lockedImport by remember { mutableStateOf<String?>(null) } // a password-protected backup waiting for its password
    // Every logged payment of every wallet, as a spreadsheet file.
    val csvExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupMessage = try {
            val csv = paymentsCsv(store)
            (context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException(tr("Couldn't open the file")))
                .use { it.write(csv.toByteArray()) }
            tr("Payments exported")
        } catch (e: Exception) {
            tr("Couldn't save the file") + ": ${e.message}"
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val prepared = exportContent
        exportContent = null
        if (uri == null) return@rememberLauncherForActivityResult
        // Android closed the app while the save screen was open, so the prepared content is gone: a plain backup is
        // simply made again; a password-protected one can't be (the password is gone too).
        val content = prepared ?: if (exportLocked) null else store.exportJson()
        if (content == null) {
            // Never leave the new file empty without a word.
            backupMessage = tr("Export was interrupted. Please export again.")
            return@rememberLauncherForActivityResult
        }
        backupMessage = try {
            // "wt": replacing an older, bigger backup file must not leave its end behind (that file wouldn't open).
            (context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException(tr("Couldn't open the file")))
                .use { it.write(content.toByteArray()) }
            System.currentTimeMillis().let { store.lastBackup = it; onBackedUp(it) }
            tr("Backup saved") + " (${saved.size})."
        } catch (e: Exception) {
            tr("Couldn't save the file") + ": ${e.message}"
        }
    }
    var alertMin by remember { mutableIntStateOf(store.alertMin) }
    var bigPay by remember { mutableIntStateOf(store.bigPayment) }
    fun restore(text: String) {
        backupMessage = try {
            val list = parseBackup(text)
            val skipped = backupSkipped(text)
            val firstWallets = saved.isEmpty()
            val added = onImport(list, text)
            if (firstWallets) {
                // onImport restored the settings; show them.
                onThemeChange(store.theme)
                I18n.lang = store.language
                alertMin = store.alertMin
                bigPay = store.bigPayment
                parseBackupCurrency(text)?.let(::pickCurrency)
            }
            parseBackupKey(text).takeIf { it.isNotEmpty() && savedKey.isEmpty() }?.let { k ->
                store.etherscanKey = k; etherscanKey = k; keyText = k; savedKey = k
            }
            parseBackupTronKey(text).takeIf { it.isNotEmpty() && tronSaved.isEmpty() }?.let { k ->
                store.tronKey = k; tronGridKey = k; tronText = k; tronSaved = k
            }
            tr("Restored") + " $added · " + tr("already saved") + " ${list.size - added}." +
                if (skipped > 0) " " + tr("Not addresses, left out:") + " $skipped." else ""
        } catch (e: Exception) {
            tr(restoreError(text, e))
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull().orEmpty()
        if (BackupCrypto.isEncrypted(text)) lockedImport = text else restore(text)
    }
    var alerts by remember { mutableStateOf(store.alertsEnabled && Alerts.canNotify(context)) }
    var instant by remember { mutableStateOf(store.instantAlerts) }
    var screenOffLock by remember { mutableStateOf(store.lockOnScreenOff) }
    var daily by remember { mutableStateOf(store.dailySummary) }
    var crash by remember { mutableStateOf(BatApp.lastCrash(context)) }
    var batteryOk by remember { mutableStateOf(Alerts.ignoresBatteryLimits(context)) }
    // Notifications Android itself blocks, though they're on here.
    var blocked by remember { mutableStateOf(Alerts.blockedByAndroid(context, store)) }
    LaunchedEffect(alerts, daily) { blocked = Alerts.blockedByAndroid(context, store) }

    // Re-check the battery setting when coming back from the system screen.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryOk = Alerts.ignoresBatteryLimits(context)
                blocked = Alerts.blockedByAndroid(context, store)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun setAlerts(on: Boolean) {
        // Switched back on: start from today's balances, not the ones from before alerts were off.
        if (on && !store.alertsEnabled) store.clearSnapshots()
        alerts = on
        store.alertsEnabled = on
        Alerts.apply(context)
        if (on) Alerts.checkNow(context) // remember current balances as the starting point
    }
    fun setInstant(on: Boolean) {
        instant = on
        store.instantAlerts = on
        Alerts.apply(context)
        // Without it the phone pauses Batwallet in the background and alerts come late, or only when it's opened.
        if (on && !Alerts.ignoresBatteryLimits(context)) Alerts.askToIgnoreBatteryLimits(context)
    }
    // Refused for good, Android shows no question at all: say why nothing happened, and open the page to change it.
    fun explainRefusal() {
        android.widget.Toast.makeText(context, tr("Allow notifications for Batwallet here, then switch it on again."), android.widget.Toast.LENGTH_LONG).show()
        runCatching {
            context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        setAlerts(granted)
        if (!granted) explainRefusal()
    }

    fun setDaily(on: Boolean) { daily = on; store.dailySummary = on; runCatching { Alerts.apply(context) } }
    val askForSummary = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        setDaily(granted)
        if (!granted) explainRefusal()
    }

    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // A section's sheet is a window that would sit above the lock screen, so it goes while the app is locked and comes back
    // after: choosing a backup file locks the app, and its result has to be seen.
    val shown = if (locked) null else open
    fun toggle(id: String) { open = if (open == id) null else id }
    // Arrived from Home's "Update available": open Updates straight away.
    LaunchedEffect(SelfUpdate.openInSettings) {
        if (SelfUpdate.openInSettings) { open = "updates"; SelfUpdate.openInSettings = false }
    }
    LaunchedEffect(openRequest) { openRequest?.let { open = it; onOpenHandled() } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = pageSide(maxWidth))) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(top = Space.l, bottom = Space.m).semantics { heading() })
        // The theme first, as a segmented control: System / Dark / OLED / Light.
        Segmented(ThemeMode.entries.map { tr(it.label) }, ThemeMode.entries.indexOf(themeMode)) { onThemeChange(ThemeMode.entries[it]) }
        SettingsSection("General") {
        SettingGroup("Language", (LANGUAGES.firstOrNull { it.first == I18n.lang } ?: LANGUAGES.first()).second, shown == "lang", { toggle("lang") }) {
            LANGUAGES.forEach { (code, label) ->
                RadioRow(I18n.lang == code, label) { I18n.lang = code; store.language = code }
            }
        }
        SettingGroup("Currency", fiat.label, shown == "currency", { toggle("currency") }) {
            // USDT first; the usual currencies below it.
            RadioRow(fiat == Fiat.USDT, Fiat.USDT.label) { pickCurrency(Fiat.USDT) }
            Label("Other currencies")
            Fiat.entries.filter { it != Fiat.USDT }.forEach { f ->
                RadioRow(f == fiat, f.label + if (pendingCurrency == f) " · " + tr("Loading…") else "") { pickCurrency(f) }
            }
        }
        }
        SettingsSection("Alerts & security") {
        SettingGroup(
            "Notifications",
            if (blocked.isNotEmpty()) tr("Blocked by Android") else if (!alerts) tr("Off") else tr(if (instant) "Instant" else "Battery saver") + (if (daily) " · " + tr("Daily summary") else ""),
            shown == "alerts", { toggle("alerts") },
        ) {
            if (blocked.isNotEmpty()) {
                Text(tr("Android blocks these notifications, so they never show:") + " " + blocked.joinToString(", ") { tr(it) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, translate = false,
                    modifier = Modifier.padding(start = 4.dp, top = 6.dp))
                TextButton(onClick = { runCatching { context.startActivity(Alerts.notificationSettings(context)) } }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("Allow them in Android's settings")
                }
            }
            SwitchRow("Payment alerts", null, alerts) { on ->
                if (on && Build.VERSION.SDK_INT >= 33 && !Alerts.canNotify(context)) {
                    askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    setAlerts(on)
                }
            }
            if (alerts) {
                RadioRow(instant, "Instant", "30 s") { setInstant(true) }
                if (instant) {
                    // Android insists on a small notification while instant alerts run; it can be switched off there.
                    TextButton(onClick = { runCatching { context.startActivity(Alerts.watchChannelSettings(context)) } },
                        contentPadding = PaddingValues(0.dp)) {
                        Text("Hide the \"running\" notification", style = MaterialTheme.typography.bodySmall)
                    }
                }
                RadioRow(!instant, "Battery saver", "15 min · 30 s charging") { setInstant(false) }
                // Say plainly what each mode means for how fast a payment shows up.
                Text(
                    if (!instant) "Payments can show up 15 minutes late or more while the phone isn't charging. Choose Instant for alerts within 30 seconds."
                    else if (!batteryOk) "Your phone may still pause Batwallet in the background, delaying alerts. Allow background running below."
                    else "Alerts within about 30 seconds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (instant && !batteryOk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp),
                )
                // Whether background checks really run: if this is hours old while the app was closed, the phone is
                // holding Batwallet back.
                val last = remember(batteryOk, instant) { Alerts.lastCheck(context) }
                if (last > 0) Text(
                    tr("Last background check") + " " + ago(last),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                Label("Minimum")
                ChipRow(listOf(0 to "Any amount", 1 to "1 USDT", 10 to "10 USDT", 100 to "100 USDT"), alertMin) { alertMin = it; store.alertMin = it }
                Label("Big payment")
                ChipRow(listOf(0 to "Off", 100 to "100 USDT", 500 to "500 USDT", 1000 to "1,000 USDT", 5000 to "5,000 USDT"), bigPay) { bigPay = it; store.bigPayment = it }
                if (!batteryOk) {
                    TextButton(onClick = { Alerts.askToIgnoreBatteryLimits(context) }, contentPadding = PaddingValues(0.dp)) {
                        Text("Allow background running")
                    }
                }
                // Many phones (OnePlus, Xiaomi, Oppo, Realme, Vivo, Samsung…) have their own battery manager that stops
                // apps completely, which no app can get around: then alerts only come once Batwallet is opened again.
                // Its switch ("Unrestricted", "Allow background activity", "Auto-launch") is on the app's info page.
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${context.packageName}")))
                    }
                }, contentPadding = PaddingValues(0.dp)) {
                    Text("Phone battery settings for Batwallet")
                }
                Text(
                    "Alerts only when you open the app? Set Battery to \"Unrestricted\" (or allow background activity / auto-launch) there.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
            }
            // Quiet hours: alerts still come, without sound; a big payment still rings.
            var quiet by remember { mutableStateOf(store.quietHours) }
            var quietFrom by remember { mutableIntStateOf(store.quietFrom) }
            var quietTo by remember { mutableIntStateOf(store.quietTo) }
            if (alerts) {
                SwitchRow("Quiet hours", tr("Silent from %1 to %2 (big payments still ring)")
                    .replace("%1", "%02d:00".format(quietFrom)).replace("%2", "%02d:00".format(quietTo)), quiet) { on ->
                    quiet = on; store.quietHours = on
                }
                if (quiet) {
                    Label("Starts at")
                    ChipRow(listOf(21 to "21:00", 22 to "22:00", 23 to "23:00", 0 to "00:00"), quietFrom) { quietFrom = it; store.quietFrom = it }
                    Label("Ends at")
                    ChipRow(listOf(6 to "06:00", 7 to "07:00", 8 to "08:00", 9 to "09:00"), quietTo) { quietTo = it; store.quietTo = it }
                }
            }
            SwitchRow("Daily summary", "9 AM", daily) { on ->
                // It is a notification too: ask for the permission instead of switching on something that can't show.
                if (on && !Alerts.canNotify(context)) askForSummary.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else setDaily(on)
            }
        }
        SettingGroup(
            "Security",
            tr(if (lockEnabled && lockAvailable) "On" else "Off"),
            shown == "lock", { toggle("lock") },
        ) {
            SwitchRow(
                "Fingerprint lock",
                if (lockAvailable) null else "Set up a screen lock on your phone first",
                lockEnabled && lockAvailable, enabled = lockAvailable, onChange = onLockChange,
            )
            if (lockEnabled && lockAvailable) {
                Label("Lock again after")
                ChipRow(LOCK_TIMES, lockTimeout, onLockTimeoutChange)
                SwitchRow("Lock on screen off", null, screenOffLock) { on ->
                    // Turning it off relaxes the lock: fingerprint first.
                    if (on) { screenOffLock = true; store.lockOnScreenOff = true }
                    else confirm("Turn off lock on screen off") { screenOffLock = false; store.lockOnScreenOff = false }
                }
            }
        }
        }
        SettingsSection("Data") {
        val backupSummary = when {
            lastBackup > 0 -> tr("Last backup") + " " + ago(lastBackup)
            saved.isNotEmpty() -> tr("No backup yet")
            else -> tr("Export or import")
        }
        SettingGroup("Backup", backupSummary, shown == "backup", { toggle("backup") }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                SecondaryButton("Export", { askExport = true }, Modifier.weight(1f), enabled = saved.isNotEmpty())
                SecondaryButton("Import", { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }, Modifier.weight(1f))
            }
            TextButton(onClick = { csvExporter.launch("batwallet-payments.csv") }, enabled = saved.isNotEmpty(),
                contentPadding = PaddingValues(0.dp)) { Text("Export all payments (CSV)") }
            backupMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        SettingGroup("Etherscan API key", tr(if (savedKey.isEmpty()) "Not set" else "Set"), shown == "etherscan", { toggle("etherscan") }) {
            Text(
                "Optional. A free key from etherscan.io gives complete, instant history on Ethereum. Its free plan doesn't cover BSC, Polygon, Arbitrum or Base; those use free sources either way.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = keyText, onValueChange = { keyText = it.trim() }, singleLine = true, label = { Text("API key") }, keyboardOptions = CodeKeys,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                SecondaryButton("Save", { store.etherscanKey = keyText; etherscanKey = keyText; savedKey = keyText }, enabled = keyText != savedKey)
                if (savedKey.isNotEmpty()) TextButton(onClick = { clearKey = { keyText = ""; store.etherscanKey = ""; etherscanKey = ""; savedKey = "" } }) { Text("Clear") }
            }
        }
        SettingGroup("TronGrid API key", tr(if (tronSaved.isEmpty()) "Not set" else "Set"), shown == "trongrid", { toggle("trongrid") }) {
            Text(
                "Optional. Without a key TronGrid allows little and sometimes refuses, so Tron history and payment details can be late. A free key from trongrid.io lifts that.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = tronText, onValueChange = { tronText = it.trim() }, singleLine = true, label = { Text("API key") }, keyboardOptions = CodeKeys,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                SecondaryButton("Save", { store.tronKey = tronText; tronGridKey = tronText; tronSaved = tronText }, enabled = tronText != tronSaved)
                if (tronSaved.isNotEmpty()) TextButton(onClick = { clearKey = { tronText = ""; store.tronKey = ""; tronGridKey = ""; tronSaved = "" } }) { Text("Clear") }
            }
        }
        }
        clearKey?.takeIf { !locked }?.let { clear ->
            ConfirmDelete(tr("Clear the API key?"), "You'll have to paste it again to use it.", { clearKey = null }, "Clear") { clear(); clearKey = null }
        }
        if (askExport && !locked) {
            var pw by remember { mutableStateOf("") }
            var pw2 by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            // Show / Hide lets you check what you typed (the backup is unreadable without it).
            var showPw by remember { mutableStateOf(false) }
            val hideMask = if (showPw) androidx.compose.ui.text.input.VisualTransformation.None
                else androidx.compose.ui.text.input.PasswordVisualTransformation()
            val eye: @Composable () -> Unit = { TextButton(onClick = { showPw = !showPw }) { Text(if (showPw) "Hide" else "Show") } }
            BatSheet("Export backup", { if (!busy) askExport = false }, typed = pw.isNotEmpty(),
                primary = if (busy) "Preparing…" else "Export", enabled = !busy && (pw.isEmpty() || pw == pw2),
                onPrimary = {
                    busy = true
                    scope.launch {
                        val json = store.exportJson(withKeys = pw.isNotEmpty())
                        exportContent = if (pw.isEmpty()) json
                        else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { BackupCrypto.encrypt(json, pw) }
                        exportLocked = pw.isNotEmpty()
                        busy = false
                        askExport = false
                        exporter.launch(if (pw.isEmpty()) "batwallet-backup.json" else "batwallet-backup-locked.json")
                    }
                },
            ) {
                val wide = Modifier.fillMaxWidth()
                OutlinedTextField(value = pw, onValueChange = { pw = it }, singleLine = true, label = { Text("Password (optional)") }, modifier = wide,
                    visualTransformation = hideMask, trailingIcon = eye, keyboardOptions = PasswordKeys)
                if (pw.isNotEmpty()) OutlinedTextField(value = pw2, onValueChange = { pw2 = it }, singleLine = true, modifier = wide,
                    label = { Text("Repeat password") }, isError = pw2.isNotEmpty() && pw2 != pw, keyboardOptions = PasswordKeys,
                    supportingText = { if (pw2.isNotEmpty() && pw2 != pw) Text("The passwords are different") },
                    visualTransformation = hideMask)
                Text(if (pw.isNotEmpty()) "Without this password the backup can't be opened."
                    else "Without a password anyone with the file can read it, and your API keys are left out.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        lockedImport?.takeIf { !locked }?.let { text ->
            var pw by remember { mutableStateOf("") }
            // "Wrong password", or "damaged" for a file no password can open (cut off while copying, edited, …).
            var wrong by remember { mutableStateOf<String?>(null) }
            var busy by remember { mutableStateOf(false) }
            var showPw by remember { mutableStateOf(false) }
            fun openIt() {
                if (pw.isEmpty() || busy) return
                busy = true
                scope.launch {
                    val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        runCatching { BackupCrypto.decrypt(text, pw) }
                    }
                    busy = false
                    val plain = result.getOrNull()
                    if (plain != null) { lockedImport = null; restore(plain) }
                    else wrong = if (result.exceptionOrNull() is BackupCrypto.DamagedException) "This backup file is damaged" else "Wrong password"
                }
            }
            BatSheet("Backup password", { if (!busy) lockedImport = null }, primary = if (busy) "Opening…" else "Open", onPrimary = ::openIt,
                enabled = pw.isNotEmpty() && !busy, typed = pw.isNotEmpty()) {
                OutlinedTextField(value = pw, onValueChange = { pw = it; wrong = null }, singleLine = true, label = { Text("Password") },
                    isError = wrong != null, supportingText = { wrong?.let { Text(it) } }, modifier = Modifier.fillMaxWidth().autoFocus(),
                    keyboardOptions = PasswordKeys, keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { openIt() }),
                    visualTransformation = if (showPw) androidx.compose.ui.text.input.VisualTransformation.None
                        else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { showPw = !showPw }) { Text(if (showPw) "Hide" else "Show") } })
            }
        }
        SettingsSection("Support") {
        // Updates come from the GitHub Releases page; the APK is downloaded in the browser and installed from there.
        var knownNewer by remember { mutableStateOf(knownUpdate(context)) }
        SettingGroup(
            "Updates",
            knownNewer?.let { tr("Version") + " $it " + tr("is available") } ?: (tr("Version") + " " + BatApp.appVersion(context)),
            shown == "updates", { toggle("updates") },
        ) {
            // Opening the row is the check: no second tap needed.
            var checking by remember { mutableStateOf(true) }
            var result by remember { mutableStateOf<Release?>(null) }
            var checked by remember { mutableStateOf(false) }
            LaunchedEffect(checking) {
                if (checking) {
                    result = latestRelease()?.also { rememberRelease(context, it); knownNewer = knownUpdate(context) }
                    checked = true; checking = false
                }
            }
            val latest = result
            when {
                checking -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    BatSpinner(size = 16.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Checking…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                !checked -> {}
                latest == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Couldn't reach GitHub. Try again later.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = { checking = true }) { Text("Retry") }
                }
                isNewerVersion(latest.version, BatApp.appVersion(context)) -> {
                    Text(tr("Version") + " ${latest.version} " + tr("is available"), fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 8.dp))
                    // What changed, right here instead of on GitHub.
                    if (latest.notes.isNotBlank()) {
                        ReleaseNotes(latest.notes, Modifier.padding(vertical = 8.dp).heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()))
                    }
                    // Downloaded and installed by the app (progress in its own dialog); the APK is deleted afterwards.
                    val busy = SelfUpdate.state is SelfUpdate.State.Downloading
                    SecondaryButton("Update", enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                        val apk = latest.apkUrl
                        when {
                            !SelfUpdate.trusted(apk) -> openInBrowser(context, latest.pageUrl)
                            !SelfUpdate.canInstall(context) -> {
                                android.widget.Toast.makeText(context, tr("Allow Batwallet to install updates, then tap Update again"),
                                    android.widget.Toast.LENGTH_LONG).show()
                                SelfUpdate.openInstallPermission(context)
                            }
                            else -> SelfUpdate.start(context, apk!!, latest.version, latest.sha256)
                        }
                    })
                }
                else -> {
                    Text("You have the latest version.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    // This version's notes: the latest release is usually this one, otherwise ask GitHub for it.
                    var showNotes by remember { mutableStateOf(false) }
                    var notes by remember { mutableStateOf<String?>(null) }
                    val current = BatApp.appVersion(context)
                    if (!showNotes) {
                        TextButton(onClick = { showNotes = true }, contentPadding = PaddingValues(0.dp)) {
                            Text(tr("What's new in") + " " + current)
                        }
                    } else {
                        LaunchedEffect(Unit) {
                            notes = if (latest.version == current && latest.notes.isNotBlank()) latest.notes
                            else releaseNotes(current) ?: ""
                        }
                        when (val n = notes) {
                            null -> BatSpinner(Modifier.padding(top = 8.dp), size = 16.dp)
                            "" -> Text("Couldn't reach GitHub. Try again later.", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                            else -> ReleaseNotes(n, Modifier.padding(vertical = 8.dp).heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()))
                        }
                    }
                }
            }
        }
        SettingGroup(
            "Report a problem",
            tr(if (crash != null) "The app crashed last time" else "GitHub"),
            shown == "report", { toggle("report") },
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                SecondaryButton("Report on GitHub", { reportOnGitHub(context, crash) })
                if (crash != null) TextButton(onClick = { BatApp.clearCrash(context); crash = null }) { Text("Dismiss") }
            }
        }

        }
        Spacer(Modifier.height(Space.l))
        Text(
            tr("Made with ♥︎ by MalluWayne & Claude"),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = Space.m),
        )
        Text(
            "github.com/$GITHUB_REPO",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clip(Radius.s).clickable(role = Role.Button) { openInBrowser(context, GITHUB_URL) }
                .padding(horizontal = Space.m, vertical = Space.m),
        )
        Text(
            tr("Version") + " " + BatApp.appVersion(context) + " · " + tr("Read-only. It never asks for keys and can't move funds."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Space.m),
        )
        Spacer(Modifier.height(Space.l))
    }
    }
}

internal val LANGUAGES = listOf("en" to "English", "ru" to "Русский", "hi" to "हिन्दी")

/** A titled panel holding a few Settings rows. */
@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    GroupLabel(title)
    Panel(content = { content() })
}

/** One Settings row: icon, title, current value and a chevron. Tapping opens its options in a sheet from the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingGroup(title: String, summary: String, expanded: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    NavRow(
        when (title) {
            "Language" -> R.drawable.ic_languages
            "Currency" -> R.drawable.ic_coins
            "Notifications" -> R.drawable.ic_bell
            "Security" -> R.drawable.ic_lock
            "Backup" -> R.drawable.ic_archive
            "Updates" -> R.drawable.ic_refresh_cw
            "Report a problem" -> R.drawable.ic_bug
            else -> R.drawable.ic_key_round // the two API keys
        },
        title, onToggle, value = summary,
    )
    if (expanded) {
        // Opens to its full height at once: no second pull to reach the lower options.
        ModalBottomSheet(onDismissRequest = onToggle, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = Space.l, end = Space.l, bottom = Space.xl)) {
                Text(tr(title), style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 12.dp))
                content()
            }
        }
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    // The whole row is the switch: easier to hit, and a screen reader says its name, state and "switch" together.
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(title), color = MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) {
                Text(tr(subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = OnGold))
    }
}

@Composable
private fun Label(text: String) {
    Text(tr(text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun ChipRow(options: List<Pair<Int, String>>, selected: Int, onPick: (Int) -> Unit) {
    FlowRow(Modifier.padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        options.forEach { (v, label) -> FilterChip(selected = selected == v, onClick = { onPick(v) }, label = { Text(tr(label)) }) }
    }
}
