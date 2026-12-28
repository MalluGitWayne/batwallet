package com.example.walletlookup

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

/**
 * Payment alerts. Two modes:
 *  - battery saver: a WorkManager job every ~15 minutes, plus [ChargingWorker] checking every 30 seconds while charging
 *  - instant: [WatchService], a foreground service that checks every 30 seconds
 */
object Alerts {
    /**
     * Batwallet is in front and unlocked, so you're looking at it: a payment found then shows up on Home straight
     * away and needs no notification. Set by the screen ([MainActivity]); false whenever it isn't in front, also
     * after the app was closed, so background checks always notify.
     */
    @Volatile var appResumed = false
    @Volatile var appUnlocked = false
    val appOnScreen: Boolean get() = appResumed && appUnlocked

    private const val CHANNEL = "payments"
    /** Payments that arrive without sound: silent wallets, and quiet hours. */
    const val QUIET_CHANNEL = "payments_quiet"
    const val BIG_CHANNEL = "big_payments"
    const val SUMMARY_CHANNEL = "daily_summary"
    private const val DAILY = "daily-summary"
    private const val DAILY_NEXT = "daily-summary-next"
    const val WATCH_CHANNEL = "watching"
    private const val PERIODIC = "balance-check"
    private const val NOW = "balance-check-now"
    const val INSTANT_INTERVAL_MS = 30_000L
    private const val CHARGING = "balance-check-charging"

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private val checking = Mutex()
    private var checkRuns = 0
    /** When the last check of every network ran (0: not yet in this process). */
    private var lastFullCheck = 0L
    private const val FULL_CHECK_MS = 10 * 60_000L
    /** Time for the search for missing details per check run (all wallets together), and from Home. */
    private const val FILL_BUDGET_MS = 15_000L
    /** Time for each lookup on an alert's own path (balances, the transfers behind it): it alerts without them. */
    private const val STEP_BUDGET_MS = 12_000L
    /** Time for one wallet's balances in a check. A slow node then counts as not answering, and the next wallet gets its turn. */
    private const val WALLET_BUDGET_MS = 12_000L
    /** Time to trace one coin transfer through recent blocks (about 20 requests in a row). */
    private const val COIN_TRACE_BUDGET_MS = 10_000L
    /** Less time than this left: a wallet's search for missing details doesn't start (it'd only use up its turn). */
    private const val MIN_FILL_MS = 3_000L
    /** Less time than this left: an entry's block search doesn't start, and isn't marked as searched. */
    private const val MIN_SEARCH_MS = 2_000L

    /**
     * Start whatever the current settings ask for, and stop the rest. Safe to call any time.
     * [force]: set the daily summary's 9 AM time again even if it's already queued (switching the summary on is
     * noticed by itself, so this is rarely needed).
     */
    fun apply(context: Context, force: Boolean = false) {
        val store = Store(context)
        createChannels(context)
        applyDaily(context, store, force)
        if (!store.alertsEnabled) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(CHARGING)
            context.stopService(Intent(context, WatchService::class.java))
            return
        }
        // The 15-minute job stays on in both modes as a safety net if the phone kills the instant service.
        val req = PeriodicWorkRequestBuilder<BalanceWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        if (store.instantAlerts) {
            WorkManager.getInstance(context).cancelUniqueWork(CHARGING)
            // Android 12+ can refuse this from the background; the 15-minute job above covers the gap.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WatchService::class.java)) }
        } else {
            context.stopService(Intent(context, WatchService::class.java))
            if (pluggedIn(context)) scheduleCharging(context, ExistingWorkPolicy.KEEP)
        }
    }

    /**
     * Battery saver: the 30-second loop while plugged in. Started when the app opens or the 15-minute job finds the
     * phone plugged in. Android's own "charging" condition isn't used: it can stay unmet on a full battery.
     */
    fun scheduleCharging(context: Context, policy: ExistingWorkPolicy) {
        val req = OneTimeWorkRequestBuilder<ChargingWorker>().setConstraints(online).build()
        WorkManager.getInstance(context).enqueueUniqueWork(CHARGING, policy, req)
    }

    /** Plugged into a charger (also true when the battery is full and no longer "charging"). */
    fun pluggedIn(context: Context): Boolean = runCatching {
        context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
    }.getOrDefault(false)

    /**
     * After the app's data was restored onto another phone (Google backup, phone-to-phone transfer): the saved
     * starting balances are from whenever the backup was made, so the first check would alert everything that moved
     * since as one big "payment". They're dropped instead, and the first check takes today's balances. Recognised by
     * the phone's app ID (ANDROID_ID), which differs on another phone and stays the same across updates.
     */
    fun resetIfRestored(context: Context) {
        val id = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: return
        val store = Store(context)
        val before = store.deviceId
        if (before == id) return
        if (before != null) {
            store.clearSnapshots()
            val alerts = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
            alerts.edit().apply { alerts.all.keys.filter { k -> PER_WALLET.any { k.startsWith(it) } }.forEach { remove(it) } }.apply()
        }
        store.deviceId = id
    }

    /** A wallet to check and a way to check it: otherwise instant mode needn't keep the phone awake. */
    fun somethingToWatch(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        online && Store(context).loadAddresses().any(::watches)
    }.getOrDefault(true)

    /** When a background check (15-minute job, charging loop or instant mode) last ran; 0 if never. */
    fun lastCheck(context: Context): Long =
        context.getSharedPreferences("alerts", Context.MODE_PRIVATE).getLong("last_check", 0L)

    /**
     * When the payment check last got an answer from every network [address] has money or activity on; 0 if never.
     * A round that couldn't reach one of them doesn't count: a payment there would have gone unseen.
     */
    fun lastAnswered(context: Context, address: String): Long =
        context.getSharedPreferences("alerts", Context.MODE_PRIVATE).getLong("answered:$address", 0L)

    /** Whether payment alerts look at this wallet at all: not contacts, archived ones or an exchange's own wallets. */
    fun watches(w: SavedAddress): Boolean = !w.contact && !w.archived && knownPlatform(w.address) == null

    /** Not checked for clearly longer than the alert mode allows: its payments may be going unseen. */
    fun overdue(last: Long, now: Long, instant: Boolean): Boolean = now - last > (if (instant) 15 else 60) * 60_000L

    /** A background check: what Settings shows as "Last checked" (the app's own checks while open don't count). */
    suspend fun checkInBackground(context: Context) {
        context.getSharedPreferences("alerts", Context.MODE_PRIVATE).edit().putLong("last_check", System.currentTimeMillis()).apply()
        checkWallets(context)
    }

    /** Run a check right away, e.g. to record starting balances for a newly added wallet. */
    fun checkNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<BalanceWorker>().setConstraints(online).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
    }

    /**
     * Daily summary at about 9 AM (separate from payment alerts). Opening the app and restarting the phone keep the
     * run that's already queued: replacing it every time moved it to "24 hours from now" and the time drifted. It's
     * timed again only when the summary is switched on (or [force]).
     */
    private fun applyDaily(context: Context, store: Store, force: Boolean) {
        val wm = WorkManager.getInstance(context)
        val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        // The old every-24-hours job drifted (DST, travel, late runs adding up); each run now books the next 9 AM.
        wm.cancelUniqueWork(DAILY)
        if (!store.dailySummary) {
            wm.cancelUniqueWork(DAILY_NEXT)
            prefs.edit().putBoolean("daily_on", false).apply()
            return
        }
        val retime = force || !prefs.getBoolean("daily_on", false) || !prefs.getBoolean("daily_v2", false)
        wm.enqueueUniqueWork(DAILY_NEXT, if (retime) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, nextDaily())
        prefs.edit().putBoolean("daily_on", true).putBoolean("daily_v2", true).apply()
    }

    /** The summary at the next 9 AM in the phone's current time zone. */
    private fun nextDaily(): OneTimeWorkRequest {
        val now = java.time.ZonedDateTime.now()
        var next = now.withHour(9).withMinute(0).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val delay = java.time.Duration.between(now, next).toMillis()
        return OneTimeWorkRequestBuilder<DailySummaryWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS).setConstraints(online).build()
    }

    /** Called by the summary when it ran: books tomorrow's (after this one finishes, so it doesn't cancel itself). */
    internal fun scheduleNextDaily(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(DAILY_NEXT, ExistingWorkPolicy.APPEND_OR_REPLACE, nextDaily())
    }

    /** Android's own page for the "Instant alerts running" notification, where it can be switched off. */
    fun watchChannelSettings(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, WATCH_CHANNEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun hideWatchIntent(context: Context): android.app.PendingIntent =
        android.app.PendingIntent.getActivity(context, 77, watchChannelSettings(context),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)

    /** Notification texts in the app's language, also when the app isn't open (boot, background jobs). */
    internal fun useAppLanguage(context: Context, store: Store = Store(context)) {
        I18n.load(context)
        I18n.lang = store.language
    }

    /**
     * Without the notification permission, alerts can't show anything: switch them off and stop the background
     * checks, as the app does when it opens. True when that happened (the caller then stops too).
     */
    fun offWithoutPermission(context: Context): Boolean {
        val store = Store(context)
        if (!store.alertsEnabled || canNotify(context)) return false
        store.alertsEnabled = false
        runCatching { apply(context) }
        return true
    }

    fun createChannels(context: Context) {
        // Channel names show in Android's settings: in the app's language (set again each time this runs).
        useAppLanguage(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(BIG_CHANNEL, tr("Big payments"), NotificationManager.IMPORTANCE_HIGH).apply {
                description = tr("Payments above the amount you chose, with a longer vibration")
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 250, 600, 250, 900)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(SUMMARY_CHANNEL, tr("Daily summary"), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = tr("Your total and today's change, once a day") }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, tr("Payments"), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = tr("Money received or sent from your saved wallets") }
        )
        nm.createNotificationChannel(
            NotificationChannel(QUIET_CHANNEL, tr("Silent payments"), NotificationManager.IMPORTANCE_LOW)
                .apply { description = tr("Payments from silent wallets, and during quiet hours") }
        )
        nm.createNotificationChannel(
            NotificationChannel(WATCH_CHANNEL, tr("Instant alerts running"), NotificationManager.IMPORTANCE_MIN)
                .apply { description = tr("Small permanent notification while instant alerts are on") }
        )
    }

    fun canNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * The notifications in use that Android blocks (their names in its settings): switched off for the whole app, or
     * only that kind. Alerts then look switched on here and never show.
     */
    fun blockedByAndroid(context: Context, store: Store = Store(context)): List<String> {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return emptyList()
        val used = buildList {
            if (store.alertsEnabled) {
                add(CHANNEL to "Payments")
                if (store.bigPayment > 0) add(BIG_CHANNEL to "Big payments")
                if (store.quietHours || store.loadAddresses().any { it.silent }) add(QUIET_CHANNEL to "Silent payments")
            }
            if (store.dailySummary) add(SUMMARY_CHANNEL to "Daily summary")
        }
        val all = !nm.areNotificationsEnabled()
        return used.filter { (id, _) -> all || nm.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE }.map { it.second }
    }

    /** Android's own notification settings for Batwallet. */
    fun notificationSettings(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun ignoresBatteryLimits(context: Context) =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** Opens the system prompt that lets Batwallet run in the background without battery limits. */
    @SuppressLint("BatteryLife")
    fun askToIgnoreBatteryLimits(context: Context) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(intent) }
            .onFailure { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    /** Opens the app; with [wallet], straight on that wallet (a payment alert's wallet). */
    fun openAppIntent(context: Context, wallet: String? = null): PendingIntent = PendingIntent.getActivity(
        context, wallet?.hashCode() ?: 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply { if (wallet != null) putExtra(EXTRA_OPEN_WALLET, wallet) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Within the quiet hours you chose (they may run past midnight, e.g. 23 to 7). */
    fun inQuietHours(store: Store, hour: Int = java.time.LocalTime.now().hour): Boolean {
        if (!store.quietHours) return false
        val from = store.quietFrom; val to = store.quietTo
        return if (from == to) false else if (from < to) hour in from until to else hour >= from || hour < to
    }

    /**
     * The app lock really locks: switched on, and the phone has a fingerprint or screen lock to unlock it with (without
     * one the app opens unlocked, so there's nothing to hide behind it).
     */
    fun appLockOn(context: Context, store: Store = Store(context)): Boolean =
        store.lockEnabled && androidx.biometric.BiometricManager.from(context).canAuthenticate(
            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL,
        ) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS

    /** Extra on the app's intent: the saved wallet to open (from a payment alert). */
    const val EXTRA_OPEN_WALLET = "open_wallet"

    internal fun notify(context: Context, id: Int, title: String, text: String, channel: String = CHANNEL, wallet: String? = null) {
        if (!canNotify(context)) return
        val markRead = PendingIntent.getBroadcast(
            context, id,
            Intent(context, MarkReadReceiver::class.java).putExtra(MarkReadReceiver.EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_bat)
            .setColor(0xFF9E9E9E.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openAppIntent(context, wallet))
            .addAction(0, tr("Mark as read"), markRead)
            .setAutoCancel(true)
        // With balances hidden or the app lock on, the lock screen shows only that something came in, not the amount
        // or which wallet; unlocking the phone shows the whole notification.
        val store = Store(context)
        if (store.hideBalances || appLockOn(context, store)) {
            n.setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(
                NotificationCompat.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_stat_bat)
                    .setColor(0xFF9E9E9E.toInt())
                    .setContentTitle("Batwallet")
                    .setContentText(tr(if (channel == SUMMARY_CHANNEL) "Your daily summary" else "New payment"))
                    .build()
            )
        }
        try {
            NotificationManagerCompat.from(context).notify(id, n.build())
        } catch (_: SecurityException) {
            // Permission was revoked between the check and the call.
        }
    }

    /** An alert entry for one actual transfer (signed amount, its own time and details). */
    private fun seenOf(sym: String, net: String, t: Transfer, fallbackTime: Long) =
        Seen(sym, net, if (t.incoming) t.amount else t.amount.negate(), t.time.takeIf { it > 0 } ?: fallbackTime, t.hash, t.from, t.to)

    /** Still in your saved list: a wallet deleted while a check was running gets nothing written back. */
    private fun stillSaved(store: Store, address: String) = store.loadAddresses().any { it.address == address }

    /** What the "alerts" file keeps per wallet, by the start of its key. */
    private val PER_WALLET = listOf("checked:", "missing:", "deposits:", "answered:")

    /**
     * An exchange empties your deposit address itself, often before the next check: the balance is then the same as
     * before and nothing seems to have happened. So these wallets' incoming transfers are read too, with every full
     * check (10 minutes). The ones not logged yet, by "SYMBOL|Network"; null when they couldn't be read.
     */
    private suspend fun missedDeposits(store: Store, w: SavedAddress, since: Long): Map<String, List<Transfer>>? {
        val nets = store.loadCache(w.address)?.results?.let(::activeNetworks) ?: return null
        val found = try {
            withRequestBudget(STEP_BUDGET_MS) { history(w.address, nets, limit = 10) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        if (found.isEmpty() || found.any { it.error != null }) return null
        val logged = store.loadActivity(w.address)
        val taken = logged.mapNotNull(::legOf).toSet()
        // Logged without details yet: each stands for one transfer of its amount.
        val waiting = logged.filter { it.hash == null }.toMutableList()
        return found.flatMap { h -> h.items.map { h.network to it } }.filter { (net, t) ->
            // Another issuer's USDT on Stellar has no value: never logged as a payment, like in the balance check.
            t.incoming && t.symbol != FOREIGN_USDT && t.hash != null && t.time >= since && legOf(t) !in taken && !isCoinDust(t.amount, t.symbol) &&
                waiting.indexOfFirst { it.symbol.equals(t.symbol, true) && it.network == net && it.amount.compareTo(t.amount) == 0 }
                    .let { i -> if (i >= 0) waiting.removeAt(i); i < 0 }
        }.groupBy({ (net, t) -> t.symbol.uppercase() + "|" + net }, { it.second })
    }
    /** Services list a payment up to a few minutes late: that far back from the last look, new ones still count. */
    private const val DEPOSIT_OVERLAP_MS = 10 * 60_000L
    private val lastFill = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /**
     * One fill at a time. Home's resolve and a background check can fill the same wallet at once; each would save
     * the list it loaded at its start, and the second save threw away what the first had found.
     */
    private val filling = Mutex()
    /** Per wallet: when its current payment notification started, its lines, and how many payments it covers. */
    /** Payments to one wallet within 2 minutes: when the first came, the last 5 lines, how many, and whether one was big. */
    private class Burst(val start: Long, val lines: List<Pair<String, String>>, val count: Int, val big: Boolean)
    private val burst = java.util.concurrent.ConcurrentHashMap<String, Burst>()
    /** Networks that haven't answered since a wallet's first check, and when that check was: still without starting balances. Kept on the phone, so a restart doesn't forget them. */
    private fun missingOf(alerts: android.content.SharedPreferences, address: String): Pair<Long, Set<String>>? {
        val parts = alerts.getString("missing:$address", null)?.split("|") ?: return null
        return (parts[0].toLongOrNull() ?: return null) to parts.drop(1).toSet()
    }
    private fun setMissing(alerts: android.content.SharedPreferences, address: String, since: Long, networks: Set<String>) {
        val key = "missing:$address"
        if (networks.isNotEmpty()) alerts.edit().putString(key, (listOf(since.toString()) + networks).joinToString("|")).apply()
        else if (alerts.contains(key)) alerts.edit().remove(key).apply()
    }
    /** Balance changes just notified about, by account: the wallet and when (see [alreadyNotified]). */
    private val notified = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * Another of your wallets for the same address (one for all networks, one for BSC, say) just notified about every
     * one of these [changes]: the same payment needs no second notification. Notes them down when not.
     */
    private fun alreadyNotified(w: SavedAddress, changes: List<Pair<String, BigDecimal>>, now: Long): Boolean {
        notified.entries.removeIf { now - it.value.second > 20 * 60_000L }
        val keys = changes.map { (key, diff) -> accountKey(w.address) + "|" + key + "|" + diff.stripTrailingZeros().toPlainString() }
        if (keys.all { k -> notified[k]?.let { it.first != w.address } == true }) return true
        keys.forEach { notified[it] = w.address to now }
        return false
    }
    private val searchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The transfer behind a balance change: same network, coin, direction and exact amount, made up to 2 hours before
     * it was noticed (or just after), and not already used for another entry ([taken], see [legOf]).
     */
    private fun matchTransfer(recent: List<Pair<String, Transfer>>, sym: String, net: String, diff: BigDecimal,
                              noticed: Long, taken: Set<String>): Transfer? =
        recent.firstOrNull { (n, t) ->
            n == net && t.symbol.equals(sym, true) && t.incoming == (diff.signum() > 0) &&
                t.amount.compareTo(diff.abs()) == 0 && (t.hash == null || legOf(t) !in taken) &&
                (t.time <= 0 || t.time in noticed - 2 * 3_600_000L..noticed + 10 * 60_000L)
        }?.second

    /**
     * Payments noticed before their transaction could be found (the free node hadn't caught up, or the lookup failed)
     * get their sender, receiver and transaction ID filled in later: first from recent history, then by searching
     * the blocks around the time it was noticed (a few per run). For as long as a match is still possible (an hour
     * for coins, a day for stablecoins and TRX); per wallet every 2 minutes for the first half hour, then hourly.
     * Also run by the app itself when Home loads.
     */
    suspend fun resolveMissing(context: Context, w: SavedAddress) {
        fillMissingDetails(Store(context), w, FILL_BUDGET_MS)
    }

    /**
     * Searches [w]'s missing details within [budgetMs], counted from when it actually starts: waiting for another
     * search doesn't use it up. While one is running (Home's or the background one), this one is skipped instead of
     * waiting; the wallet gets its turn next time.
     */
    private suspend fun fillMissingDetails(store: Store, w: SavedAddress, budgetMs: Long) {
        if (budgetMs < MIN_FILL_MS || !filling.tryLock()) return
        try {
            withRequestBudget(budgetMs) { fillMissingDetailsLocked(store, w) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Something unexpected in one wallet's search: the others still get theirs, and it's tried again later.
        } finally {
            filling.unlock()
        }
    }

    /**
     * Once: older versions logged a stablecoin send's fee as a "sent" entry of its own; those are removed. Only
     * fee-sized ones (see [withoutOldFees]): this used to run on every search and also deleted real coin sends made
     * near a stablecoin send.
     */
    private fun cleanOldFees(store: Store) {
        if (store.oldFeesCleaned) return
        for (w in store.loadAddresses()) synchronized(ACTIVITY_LOCK) {
            val saved = store.loadActivity(w.address)
            val kept = withoutOldFees(saved, ::transferUsd)
            if (kept.size != saved.size) store.saveActivity(w.address, kept)
        }
        store.oldFeesCleaned = true
    }

    private suspend fun fillMissingDetailsLocked(store: Store, w: SavedAddress) {
        cleanOldFees(store)
        // An exchange's own wallet moves thousands of payments an hour: nothing useful to match there.
        if (knownPlatform(w.address) != null) return
        val now = System.currentTimeMillis()
        val acts = store.loadActivity(w.address)
        // Entries without details that can still be matched.
        val pending = acts.filter { it.hash == null && now - it.time < detailsWindowMs(it.symbol) }
        if (pending.isEmpty()) return
        val previousFill = lastFill[w.address]
        if (now - (previousFill ?: 0L) < fillGapMs(pending.minOf { now - it.time })) return
        lastFill[w.address] = now
        // A failed history request isn't the end: the block search below still runs. Only the networks of the
        // entries still missing details are asked (without them, history looks up every network's balance first).
        val recent = try {
            history(w.address, pending.map { it.network }.toSet(), limit = 25).flatMap { h -> h.items.map { h.network to it } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val taken = acts.mapNotNull(::legOf).toMutableSet()
        var changed = false
        var searches = 0
        // There wasn't time left to search an entry that needed it: this run wasn't a real turn for the wallet.
        var noTime = false
        // Each entry's replacement (itself, or the transfers found for it), filled in as it goes, so what was found
        // is saved even when the time runs out part-way.
        val out = acts.map { listOf(it) }.toMutableList()
        try {
            for ((i, s) in acts.withIndex()) {
                if (s.hash != null || now - s.time >= detailsWindowMs(s.symbol)) continue
                val near = recent.filter { (n, t) -> n == s.network && t.symbol.equals(s.symbol, true) && (t.hash == null || legOf(t) !in taken) }
                // Recent history first; then a search of the blocks around that time (a few per run).
                // Each entry gets a block search at most every 10 minutes, so ones that can't be found yet don't use up
                // the turns of the others (it used to always retry the newest three, and older ones never got a turn).
                val key = "${w.address}|${s.network}|${s.symbol}|${s.amount.toPlainString()}|${s.time}"
                var found = pickTransfers(near.map { it.second }, s.amount, s.time)
                if (found.isEmpty() && now - (searchedAt[key] ?: 0L) >= 10 * 60_000L && searches < 3) {
                    if (requestTimeLeft() < MIN_SEARCH_MS) {
                        // Not enough time for a block search: it isn't marked as searched, so it isn't made to wait.
                        noTime = true
                    } else {
                        searches++
                        searchedAt[key] = now
                        val hits = try {
                            findTransfers(w.address, s.network, s.symbol, s.amount, s.time)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        found = hits.filter { it.hash == null || legOf(it) !in taken }
                    }
                }
                if (found.isEmpty()) continue
                found.forEach { t -> legOf(t)?.let { taken += it } }
                changed = true
                out[i] = found.map { t -> seenOf(s.symbol, s.network, t, s.time) }
            }
        } finally {
            // A wallet that got no real turn (no time for any search) isn't made to wait for its next one.
            if (noTime && searches == 0) {
                if (previousFill == null) lastFill.remove(w.address) else lastFill[w.address] = previousFill
            }
            if (changed) withContext(NonCancellable) {
                if (!stillSaved(store, w.address)) return@withContext
                // Payments a check recorded while this was searching are kept, not overwritten by the older list.
                synchronized(ACTIVITY_LOCK) {
                    val newer = store.loadActivity(w.address).filter { it !in acts }
                    store.saveActivity(w.address, (newer + out.flatten()).sortedByDescending { it.time })
                }
            }
        }
    }

    /** Compare every saved wallet with its last known balances and notify about any change. */
    suspend fun checkWallets(context: Context) = checking.withLock {
        val store = Store(context)
        if (!store.alertsEnabled) return@withLock
        // Notifications in the app's language and currency, even when the app isn't open.
        useAppLanguage(context, store)
        fiat = store.currency
        fiatRate = store.currencyRate
        etherscanKey = store.etherscanKey // also when only the background runs (after a reboot)
        tronGridKey = store.tronKey
        if (historyPrefs == null) historyPrefs = context.getSharedPreferences("history", Context.MODE_PRIVATE) // saved prices

        // Lighter checks: only the networks a wallet actually uses, with a full sweep every 10 minutes (also in
        // battery saver, where runs are 15 minutes apart) to catch money arriving on a new network.
        val runAt = System.currentTimeMillis()
        val full = runAt - lastFullCheck >= FULL_CHECK_MS
        if (full) lastFullCheck = runAt
        checkRuns++
        // Known exchange wallets (Binance's own, say) move other people's money every few seconds: nothing to alert.
        val wallets = store.loadAddresses().filter(::watches)
        askTogether(wallets)
        // Check times live in the small "alerts" file (written once per round), not in the big wallets file.
        val checkedPrefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val checkedNow = mutableListOf<String>()
        val answeredNow = mutableListOf<String>()
        var renew = store.toRenew(wallets)
        for (w in wallets) {
            val used = if (full) null else store.loadCache(w.address)?.results
                ?.filter { it.active && it.error == null }?.map { it.network }?.toSet()?.ifEmpty { null }
            val saved0 = store.loadSnapshot(w.address)
            val waiting = missingOf(checkedPrefs, w.address)
            // When those balances were last looked at: a change is everything since then (see pickTransfers). That is
            // the last check that found them unchanged, or the last change; a quiet wallet's last change can be days
            // back, and transfers from then are not new.
            val since = maxOf(store.snapshotTime(w.address), checkedPrefs.getLong("checked:" + w.address, 0L))
            val read = try {
                // The starting balances cover every network: one missing there would later be taken in silently as
                // "seen for the first time", and a payment on it never alerted.
                // Ones that didn't answer then are asked every time until they do.
                withRequestBudget(WALLET_BUDGET_MS) {
                    snapshot(w.address, if (saved0 == null) null else used?.plus(waiting?.second.orEmpty()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            var fresh = read?.balances.orEmpty()
            if (read == null || fresh.isEmpty()) continue
            // Every network this wallet is used on answered (see [lastAnswered]).
            val needed = store.loadCache(w.address)?.results.orEmpty().filter { it.active && it.error == null }.map { it.network } +
                saved0.orEmpty().filterValues { it.signum() != 0 }.keys.map { it.substringAfter("|") }
            if (if (needed.isEmpty()) read.failed.isEmpty() else fresh.keys.map { it.substringAfter("|") }.containsAll(needed)) answeredNow += w.address
            if (saved0 == null) {
                // First check: just remember the starting balances, and which networks still owe theirs.
                if (stillSaved(store, w.address)) store.saveSnapshot(w.address, fresh)
                setMissing(checkedPrefs, w.address, runAt, read.failed)
                checkedPrefs.edit().putLong("deposits:" + w.address, runAt + DEPOSIT_OVERLAP_MS).apply()
                continue
            }
            // Balances an older version read wrongly: today's is the starting point, once (see [Store.toRenew]).
            val renewing = saved0.keys.filter { "${w.address}|$it" in renew && it in fresh }
            val saved = saved0 + renewing.associateWith { fresh.getValue(it) }
            if (renewing.isNotEmpty() && stillSaved(store, w.address)) {
                renew = renew - renewing.map { "${w.address}|$it" }.toSet()
                store.renewed(w.address, saved, renew)
            }
            // A network that answers for the first time only now: what the app itself read there since the first check
            // is its starting balance, so a payment that came in between is noticed.
            val old = if (waiting == null) saved else startingBalances(saved, fresh, waiting.second,
                store.loadCache(w.address)?.takeIf { it.time >= waiting.first - 60_000L }?.results.orEmpty())
            if (waiting != null) {
                val left = waiting.second.filter { n -> fresh.keys.none { it.substringAfter("|") == n } }.toSet()
                if (left != waiting.second) setMissing(checkedPrefs, w.address, waiting.first, left)
            }
            // A lower balance (or any change right after another) can be one node running behind: ask again at once.
            val moved = balanceChanges(old, fresh)
            if (moved.any { it.second.signum() < 0 } ||
                (moved.isNotEmpty() && System.currentTimeMillis() - store.snapshotTime(w.address) < SECOND_LOOK_AFTER_MS)
            ) fresh = secondLook(w.address, fresh, moved.map { it.first })

            // Keep old values for networks that failed this time, so they don't look like changes later.
            val next = old + fresh

            // Money that came and went between two checks (see [missedDeposits]); after a change, at the next full check.
            val moves = balanceChanges(old, fresh)
            val depositsKey = "deposits:" + w.address
            val since0 = checkedPrefs.getLong(depositsKey, 0L)
            val missed = if (!full || moves.isNotEmpty() || !w.onExchange) null
                else if (since0 == 0L) emptyMap() // the first look: from here on
                else missedDeposits(store, w, since0 - DEPOSIT_OVERLAP_MS)
            fun lookedAtDeposits() {
                if (missed != null) checkedPrefs.edit().putLong(depositsKey, if (since0 == 0L) runAt + DEPOSIT_OVERLAP_MS else maxOf(since0, runAt)).apply()
            }
            val changes = moves.ifEmpty { missed.orEmpty().map { (key, list) -> key to list.fold(BigDecimal.ZERO) { sum, t -> sum + t.amount } } }
            if (changes.isEmpty()) {
                // Nothing moved; a network seen for the first time joins the starting balances.
                if (next != saved && stillSaved(store, w.address)) store.saveSnapshot(w.address, next)
                // Every network it uses answered and matched: nothing moved up to now.
                if (fresh.keys.containsAll(old.keys)) checkedNow += w.address
                lookedAtDeposits()
                continue
            }
            // The new balances are saved only after this change is logged (at the end): if the check is stopped
            // before that, the next one sees the same change again instead of the payment being lost.

            var logged = false
            try {
                // Update the balances the app shows, so they match this payment without a manual refresh.
                var refreshed = false
                try {
                    val type = detect(w.address)
                    if (type != null) {
                        val results = withRequestBudget(STEP_BUDGET_MS) { lookup(w.address, type) }
                        val known = keepLastGood(results.orEmpty(), store.loadCache(w.address)?.results.orEmpty())
                        if (known.any { it.error == null } && stillSaved(store, w.address)) {
                            store.saveCache(w.address, Cached(known, System.currentTimeMillis()))
                            refreshed = includes(results.orEmpty(), moves.map { it.first to next.getValue(it.first) })
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The next app refresh will catch up.
                }

                val now = System.currentTimeMillis()
                // Find the actual transactions behind these changes (they are seconds to minutes old, so even the
                // short free BSC window has them). Lets the entry open its full details later. Only the networks that
                // changed are asked (without them, history looks up every network's balance first).
                val recent = if (moves.isEmpty()) emptyList() else try {
                    withRequestBudget(STEP_BUDGET_MS) {
                        // After a long gap there can be many transfers to account for, so look further back then.
                        history(w.address, changes.map { it.first.substringAfter("|") }.toSet(),
                            limit = if (since > 0 && now - since > 30 * 60_000L) 50 else 10)
                    }.orEmpty().flatMap { h -> h.items.map { h.network to it } }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                val taken = store.loadActivity(w.address).mapNotNull(::legOf).toMutableSet()
                val matches = changes.associate { (key, diff) ->
                    val (sym, net) = key.split("|", limit = 2)
                    key to matchTransfer(recent, sym, net, diff, now, taken)?.also { m -> legOf(m)?.let { taken += it } }
                }
                // Several transfers between two checks show up as one net change (+100.01 and −130 as −29.99): record
                // the actual transfers instead of a payment that never happened.
                val parts = if (moves.isEmpty()) missed.orEmpty() else changes.filter { matches[it.first] == null }.associate { (key, diff) ->
                    val (sym, net) = key.split("|", limit = 2)
                    key to pickTransfers(recent.filter { (n, t) -> n == net && t.symbol.equals(sym, true) && (t.hash == null || legOf(t) !in taken) }
                        .map { it.second }, diff, now, since).also { list -> list.forEach { t -> legOf(t)?.let { taken += it } } }
                }.filterValues { it.isNotEmpty() }
                // Coins (BNB, ETH, POL): not in transfer logs, so trace them now, while the node still has the balances.
                val coins = changes.filter { (key, _) ->
                    key.substringBefore("|") !in ALERT_STABLES && matches[key] == null && key !in parts
                }.mapNotNull { (key, diff) ->
                    val net = key.substringAfter("|")
                    withRequestBudget(COIN_TRACE_BUDGET_MS) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                recentCoinTransfer(w.address, net, diff)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }?.let { key to it }
                }.toMap()
                // The coin dropping by a fee-sized amount (within its FEE_CAP) while a stablecoin was sent on the same
                // network is that send's fee, not a payment of its own: leave it out. A bigger drop, or one a real
                // transfer explains, is a coin send of its own and is kept.
                val explained = matches.filterValues { it != null }.keys + parts.keys + coins.keys
                val fees = feeKeys(changes, explained, ::transferUsd)
                // Exchange wallets: money leaving is the exchange sweeping it to its own wallets, not a payment of yours,
                // so it isn't kept and only incoming payments alert.
                val exchange = w.onExchange
                val entries = changes.filter { it.first !in fees && !isCoinDust(it.second, it.first.substringBefore("|")) }.flatMap { (key, diff) ->
                    val (sym, net) = key.split("|", limit = 2)
                    val split = parts[key]
                    if (split != null) split.map { t -> seenOf(sym, net, t, now) }
                    else (matches[key] ?: coins[key]).let { m -> listOf(Seen(sym, net, diff, m?.time?.takeIf { it > 0 } ?: now, m?.hash, m?.from, m?.to)) }
                }.filter { !exchange || it.amount.signum() > 0 }

                // Respect the "only alert above" setting. Coins count by their value in USDT (3 ETH passes a 10 USDT
                // minimum, a gas-sized move doesn't); a coin with no known price is skipped when a minimum is set.
                val min = BigDecimal(store.alertMin)
                fun usdt(amount: BigDecimal, sym: String) = if (sym in ALERT_STABLES) amount.abs() else transferUsd(amount.abs(), sym)
                fun passesMin(amount: BigDecimal, sym: String) = min.signum() == 0 || usdt(amount, sym)?.let { it >= min } == true
                // The payments behind a change: the transfers it was split into (after a gap), else the change itself.
                // The minimum and "big payment" look at each of these, not at their difference (+500 and −450 is a
                // 500 payment, not a 50 one).
                fun paymentsOf(key: String, diff: BigDecimal): List<Pair<BigDecimal, Transfer?>> =
                    parts[key]?.filter { !exchange || it.incoming }?.takeIf { it.isNotEmpty() }
                        ?.map { t -> (if (t.incoming) t.amount else t.amount.negate()) to t }
                        ?: listOf(diff to (matches[key] ?: coins[key]))
                val worth = changes.filter { (key, diff) ->
                    val sym = key.substringBefore("|")
                    // Exchange wallets: only money coming in counts. A deposit and a bigger sweep out between two
                    // checks still have the deposit among their payments, though the difference is negative.
                    key !in fees && (!exchange || paymentsOf(key, diff).any { it.first.signum() > 0 }) && !isCoinDust(diff, sym) &&
                        paymentsOf(key, diff).any { passesMin(it.first, sym) }
                }

                // A tiny coin change next to a real payment (a fee, or dust) is left out.
                val shown = worth.filter { (key, diff) ->
                    val sym = key.substringBefore("|")
                    worth.size == 1 || sym.uppercase().startsWith("USD") ||
                        (transferUsd(diff.abs(), sym) ?: BigDecimal.ONE) >= BigDecimal("0.01")
                }
                // Each payment as (amount, details): "+700.00 USDT" and "USDT on TON · 23:30" (coins also give the coin
                // amount: "9.2636 TRX on Tron · 19:49"). Only the wallet's saved name is shown, never its address.
                val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(java.time.ZoneId.systemDefault())
                // Which exchange it came from or went to (only the exchange's name, never an address).
                val names = nameLabels(store.loadAddresses())
                fun via(t: Transfer?, net: String, incoming: Boolean): String =
                    exchangeFor(t?.counterparty, t?.counterparty?.let { names.labelFor(it, net) })
                        ?.let { " · " + fromTo(incoming, it) } ?: ""
                val payments = shown.flatMap { (key, diff) ->
                    val (sym, net) = key.split("|", limit = 2)
                    val coin = !sym.uppercase().startsWith("USD")
                    fun line(amount: BigDecimal, at: Long, other: Transfer?) =
                        ((if (amount.signum() > 0) "+" else "−") + transferValue(amount.abs(), sym)) to
                            ((if (coin) "${fmt(amount.abs())} $sym" else sym) + " " + tr("on") + " $net · " + clock.format(java.time.Instant.ofEpochMilli(at)) + via(other, net, amount.signum() > 0))
                    // Several payments found behind one change (after a gap): each one above the minimum.
                    paymentsOf(key, diff).filter { passesMin(it.first, sym) }
                        .map { (amount, t) -> line(amount, t?.time?.takeIf { it > 0 } ?: now, t) }
                }
                // Payments at or above the "big payment" amount use a louder channel and say so.
                val bigMin = store.bigPayment
                val big = bigMin > 0 && worth.any { (k, d) ->
                    val sym = k.substringBefore("|")
                    paymentsOf(k, d).any { p -> usdt(p.first, sym)?.let { it >= BigDecimal(bigMin) } == true }
                }

                // Log the payment, then remember the new balances, then notify, without being cut off in between
                // (all of it quick work on the phone, no network).
                withContext(NonCancellable) {
                    if (!stillSaved(store, w.address)) return@withContext
                    if (entries.isNotEmpty()) store.addActivity(w.address, entries)
                    store.saveSnapshot(w.address, next)
                    lookedAtDeposits()
                    logged = true
                    // Muted wallets: refreshed and logged above, never a notification. Nothing left worth showing: no
                    // notification at all (it used to say "0 payments").
                    if (worth.isEmpty() || w.muted || payments.isEmpty()) return@withContext
                    // You're looking at the app: the payment is already on Home (logged above), no notification.
                    if (appOnScreen) return@withContext
                    if (alreadyNotified(w, shown, System.currentTimeMillis())) return@withContext
                    // "Hide balances" keeps the wallet's total off the lock screen too. A total from before this payment
                    // (the refresh failed, or came from a node running behind) is left out instead of shown wrong.
                    val balance = if (store.hideBalances || !refreshed) null
                        else store.loadCache(w.address)?.totals?.usd?.let { tr("Balance") + " " + money(it) }
                    // Several payments to one wallet within 2 minutes: one notification, updated, instead of a stack.
                    val nowMs = System.currentTimeMillis()
                    val earlier = burst[w.address]?.takeIf { nowMs - it.start < 120_000L }
                    val all = (earlier?.lines.orEmpty() + payments).takeLast(5)
                    val count = (earlier?.count ?: 0) + payments.size
                    val start = earlier?.start ?: nowMs
                    // A small payment after a big one keeps the "Big payment" title (the sound is the new payment's own).
                    val anyBig = big || earlier?.big == true
                    burst[w.address] = Burst(start, all, count, anyBig)
                    // One payment:  "+700.00 USDT · Clean trust · Ton"  /  "USDT on TON · 23:30" + balance.
                    // Several:      "3 payments · Clean trust · BSC"   /  one line each + balance.
                    val title = (if (anyBig) tr("Big payment") + " · " else "") +
                        (if (count == 1) all.single().first else "$count " + tr("payments")) + " · " + walletLabel(w)
                    val text = (if (count == 1) listOf(all.single().second) else all.map { (amount, details) -> "$amount · $details" }) +
                        listOfNotNull(balance)
                    // Silent wallets never make a sound; in quiet hours only big payments still ring.
                    val channel = when {
                        w.silent -> QUIET_CHANNEL
                        big -> BIG_CHANNEL
                        inQuietHours(store) -> QUIET_CHANNEL
                        else -> CHANNEL
                    }
                    notify(context, start.toInt() xor w.address.hashCode(), title, text.joinToString("\n"), channel, w.address)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Something unexpected while working out the details: the changes are still logged (without
                // details) and the new balances saved, so the payment isn't lost and later checks don't trip over
                // it again (and again stop the wallets after this one).
                if (!logged) withContext(NonCancellable) {
                    if (!stillSaved(store, w.address)) return@withContext
                    val at = System.currentTimeMillis()
                    runCatching { store.addActivity(w.address, changes.map { (key, diff) -> Seen(key.substringBefore("|"), key.substringAfter("|"), diff, at) }) }
                    store.saveSnapshot(w.address, next)
                }
            }
        }
        // One small write per round: when each unchanged wallet was looked at (the round's start, so nothing that
        // arrived during it is skipped), and no entries kept for wallets that are gone.
        if (checkedNow.isNotEmpty() || answeredNow.isNotEmpty()) {
            val edit = checkedPrefs.edit()
            checkedNow.forEach { edit.putLong("checked:$it", runAt) }
            answeredNow.forEach { edit.putLong("answered:$it", runAt) }
            val live = wallets.mapTo(HashSet()) { it.address }
            checkedPrefs.all.keys.filter { k -> PER_WALLET.any { k.startsWith(it) && k.removePrefix(it) !in live } }.forEach { edit.remove(it) }
            edit.apply()
        }
        // Missing details (sender, transaction ID) are searched for only now, after every wallet was checked and
        // notified: a slow public node can't hold up any alert. One budget for all of them, so the next check isn't
        // held up either; each run starts at a different wallet, so none is always the one left without time.
        val fillUntil = System.currentTimeMillis() + FILL_BUDGET_MS
        val start = if (wallets.isEmpty()) 0 else checkRuns % wallets.size
        for (w in wallets.drop(start) + wallets.take(start)) {
            val left = fillUntil - System.currentTimeMillis()
            if (left < MIN_FILL_MS) break
            fillMissingDetails(store, w, left)
        }
    }
}

/** Whether freshly read [results] hold these new [balances] ("SYMBOL|Network" to amount): the payment is in them. */
internal fun includes(results: List<ChainResult>, balances: List<Pair<String, BigDecimal>>): Boolean {
    val read = balancesOf(results)
    return balances.all { (key, amount) -> read[key]?.compareTo(amount) == 0 }
}

/** What differs between two readings, as "SYMBOL|Network" to the difference (balances only in one of them don't count). */
internal fun balanceChanges(old: Map<String, BigDecimal>, fresh: Map<String, BigDecimal>): List<Pair<String, BigDecimal>> =
    fresh.mapNotNull { (key, now) ->
        val diff = now - (old[key] ?: return@mapNotNull null)
        if (diff.signum() == 0) null else key to diff
    }

/**
 * One movement within a transaction. A swap has two (USDT out, USDC in) and a batch several, all with the same
 * transaction ID, so the coin, direction and amount belong to it as well. Null without an ID.
 */
private fun legOf(hash: String?, symbol: String, signed: BigDecimal): String? =
    hash?.let { it.lowercase() + "|" + symbol.uppercase() + "|" + signed.stripTrailingZeros().toPlainString() }
internal fun legOf(t: Transfer): String? = legOf(t.hash, t.symbol, if (t.incoming) t.amount else t.amount.negate())
internal fun legOf(s: Seen): String? = legOf(s.hash, s.symbol, s.amount)

/** The balances of a wallet's old starting point [snap] that an older version read wrongly (see [Store.toRenew]). */
internal fun renewKeys(address: String, snap: Map<String, BigDecimal>): List<String> = buildList {
    // Tron: USDT on an address without TRX read as 0.
    if (snap["USDT|Tron"]?.signum() == 0 && snap["TRX|Tron"]?.signum() == 0) add("USDT|Tron")
    // Optimism: only the older of its two USDT contracts was counted.
    if ("USDT|Optimism" in snap) add("USDT|Optimism")
    // Stellar: another issuer's USDT was counted.
    if ("USDT|Stellar" in snap) add("USDT|Stellar")
}

/**
 * Of up to three readings of one balance, the one to believe: what two of them say, else the latest. A repeat that
 * got no answer (null) never hides what was seen first: money leaving must still alert.
 */
internal fun believe(first: BigDecimal, second: BigDecimal?, third: () -> BigDecimal?): BigDecimal {
    if (second == null || second.compareTo(first) == 0) return first
    val last = third() ?: return first
    return if (last.compareTo(first) == 0) first else if (last.compareTo(second) == 0) second else last
}

/** Within this long after a wallet's last change, a new one is looked at twice too (see [secondLook]). */
private const val SECOND_LOOK_AFTER_MS = 2 * 60_000L

/** [fresh] with its [changed] balances asked again right away, and a third time where the answers differ ([believe]). */
private suspend fun secondLook(address: String, fresh: Map<String, BigDecimal>, changed: List<String>): Map<String, BigDecimal> {
    val nets = changed.map { it.substringAfter("|") }.toSet()
    suspend fun again(): Map<String, BigDecimal> = try {
        withRequestBudget(SECOND_LOOK_BUDGET_MS, fresh = true) { snapshot(address, nets) }?.balances.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }
    val second = again()
    val differs = changed.any { k -> second[k]?.let { it.compareTo(fresh.getValue(k)) != 0 } == true }
    val third = if (differs) { kotlinx.coroutines.delay(1_000); again() } else emptyMap()
    return fresh + changed.associateWith { k -> believe(fresh.getValue(k), second[k]) { third[k] } }
}

/** Time for one repeat of a balance request (see [secondLook]). */
private const val SECOND_LOOK_BUDGET_MS = 6_000L

/**
 * [saved] plus the starting balances of networks that hadn't answered yet ([waiting]) and do now ([fresh]), as the app
 * last read them ([cached]). Without a reading they stay out, and today's balance becomes the start.
 */
internal fun startingBalances(
    saved: Map<String, BigDecimal>, fresh: Map<String, BigDecimal>, waiting: Set<String>, cached: List<ChainResult>,
): Map<String, BigDecimal> =
    saved + balancesOf(cached).filterKeys { it !in saved && it in fresh && it.substringAfter("|") in waiting }

/** Stablecoins the alerts count at face value; everything else is a coin (BNB, ETH, TRX…). */
private val ALERT_STABLES = setOf("USDT", "USDC")

/**
 * The most a stablecoin send can cost in each network's coin, with room to spare. A flat dollar limit doesn't work:
 * a USDT send on Tron burns about 6-27 TRX for energy ($2-8), and Ethereum gas spikes cost several dollars.
 */
private val FEE_CAP = mapOf(
    "TRX" to "40", "ETH" to "0.01", "BNB" to "0.005", "POL" to "1", "AVAX" to "0.05", "CELO" to "0.1", "S" to "1",
    "SOL" to "0.01", "TON" to "0.2", "APT" to "0.01", "NEAR" to "0.01", "XTZ" to "0.1", "XLM" to "0.01", "ALGO" to "0.01",
).mapValues { BigDecimal(it.value) }

/**
 * A coin amount small enough to be a stablecoin send's network fee: within that coin's [FEE_CAP]; for a coin without
 * one, worth under $1 at a known price ([usd]: a transfer's USD value, null without a price). Without either it's not
 * assumed to be a fee, so a real send is never hidden.
 */
internal fun isFeeSized(amount: BigDecimal, symbol: String, usd: (BigDecimal, String) -> BigDecimal?): Boolean {
    val sym = symbol.uppercase()
    if (sym in ALERT_STABLES) return false
    FEE_CAP[sym]?.let { return amount.abs() <= it }
    return usd(amount.abs(), symbol)?.let { it < BigDecimal.ONE } == true
}

/**
 * The balance changes ("SYMBOL|Network" to signed change) that are only the fee of a stablecoin send on the same
 * network: a fee-sized coin drop ([isFeeSized]) that no transfer explains ([explained]).
 */
internal fun feeKeys(
    changes: List<Pair<String, BigDecimal>>,
    explained: Set<String>,
    usd: (BigDecimal, String) -> BigDecimal?,
): Set<String> = changes.filter { (key, diff) ->
    val sym = key.substringBefore("|")
    val net = key.substringAfter("|")
    diff.signum() < 0 && sym !in ALERT_STABLES && key !in explained && isFeeSized(diff, sym, usd) &&
        changes.any { (k2, d2) -> k2 != key && k2.substringAfter("|") == net && d2.signum() < 0 && k2.substringBefore("|") in ALERT_STABLES }
}.map { it.first }.toSet()

/**
 * [saved] without the fee entries older versions logged as payments of their own: a fee-sized coin drop with no
 * transaction, within 2 hours of a stablecoin send on the same network. Real coin sends are kept.
 */
internal fun withoutOldFees(saved: List<Seen>, usd: (BigDecimal, String) -> BigDecimal?): List<Seen> =
    saved.filterNot { s ->
        s.hash == null && s.amount.signum() < 0 && s.symbol !in ALERT_STABLES && isFeeSized(s.amount, s.symbol, usd) &&
            saved.any { o ->
                o.network == s.network && o.symbol in ALERT_STABLES && o.amount.signum() < 0 && kotlin.math.abs(o.time - s.time) < 2 * 3_600_000L
            }
    }

/**
 * How long to wait between searches for a wallet's missing details, by the age of the newest entry still missing
 * them: every 2 minutes for the first half hour (it usually turns up within minutes), then hourly.
 */
internal fun fillGapMs(newestAgeMs: Long): Long = if (newestAgeMs < 30 * 60_000L) 2 * 60_000L else 3_600_000L

/**
 * Battery saver while charging: checks every 30 seconds for up to 4 minutes (Android may stop a job after 5),
 * then queues the next run, which Android starts again as long as the phone is still plugged in.
 */
class ChargingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = Store(applicationContext)
        if (Alerts.offWithoutPermission(applicationContext)) return Result.success()
        if (!store.alertsEnabled || store.instantAlerts) return Result.success()
        val end = System.currentTimeMillis() + 4 * 60_000L
        var rounds = 0
        while (System.currentTimeMillis() < end && !isStopped && Alerts.pluggedIn(applicationContext)) {
            runCatching { Alerts.checkInBackground(applicationContext) }
            rounds++
            delay(Alerts.INSTANT_INTERVAL_MS)
        }
        // Still plugged in: carry on in a new run. Unplugged: stop; the 15-minute job restarts it next time it
        // finds the phone plugged in.
        if (rounds > 0 && !isStopped && Alerts.pluggedIn(applicationContext)) {
            Alerts.scheduleCharging(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}

/** Standard mode (and safety net for instant mode): runs about every 15 minutes. */
class BalanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Notification permission taken away: alerts are switched off instead of checking for nothing.
        if (Alerts.offWithoutPermission(applicationContext)) return Result.success()
        val store = Store(applicationContext)
        if (store.alertsEnabled && !store.instantAlerts && Alerts.pluggedIn(applicationContext)) {
            Alerts.scheduleCharging(applicationContext, ExistingWorkPolicy.KEEP)
        }
        // Instant mode, but the phone stopped its service (memory, battery saver, a phone maker's "cleaner"): start it
        // again from here instead of waiting until the app is opened. Android allows this when Batwallet may run in
        // the background ("Allow background running"); otherwise it refuses and this check still runs.
        if (store.alertsEnabled && store.instantAlerts && !WatchService.running) {
            runCatching { ContextCompat.startForegroundService(applicationContext, Intent(applicationContext, WatchService::class.java)) }
        }
        // The instant service is checking every 30 seconds: a second check on top of it would only repeat its work.
        // Unless it has stalled (no check for 2 minutes, e.g. the phone slept while it waited for a network).
        val serviceBusy = store.instantAlerts && WatchService.running && System.currentTimeMillis() - Alerts.lastCheck(applicationContext) < 120_000L
        if (!serviceBusy) Alerts.checkInBackground(applicationContext)
        return Result.success()
    }
}

/** Instant mode: stays running with a small notification and checks every 30 seconds. */
class WatchService : Service() {
    companion object {
        /** One round and the pause to the next: the lock is renewed each round, and runs out by itself if they stop. */
        private const val WAKE_MS = 2 * 60_000L
        /** True while the service's 30-second loop runs, so the app doesn't run a second loop on top of it. */
        @Volatile var running = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = Store(this)
        runCatching { Alerts.createChannels(this) }
        // Android requires a notification while this runs; keep it as quiet as possible: no text, no sound, not on
        // the lock screen, swipe-away. "Hide" opens Android's switch for this one notification (alerts keep working).
        val n = NotificationCompat.Builder(this, Alerts.WATCH_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bat)
            .setContentTitle("Batwallet")
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(false)
            .setContentIntent(Alerts.openAppIntent(this))
            .addAction(0, tr("Hide"), Alerts.hideWatchIntent(this))
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // Always first, even when stopping straight away: a service started with startForegroundService that stops
        // without calling it crashes the app.
        try {
            ServiceCompat.startForeground(this, 7, n, type)
        } catch (_: Exception) {
            // Android 12+ can refuse it (ForegroundServiceStartNotAllowedException, e.g. when Android restarts the
            // service in the background). Stop; the 15-minute job keeps checking until the app is opened again.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!store.alertsEnabled || !store.instantAlerts) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Notification permission taken away: alerts are switched off instead of checking for nothing.
        if (Alerts.offWithoutPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Batwallet:watch")
                .apply { setReferenceCounted(false) }
        }
        if (loop == null) {
            running = true
            loop = scope.launch {
                while (isActive) {
                    // Instant: every 30 seconds. The wake lock is renewed each round (time-limited, so Android can
                    // always reclaim it) and keeps the checks on time while the screen is off. With nothing to
                    // check (no wallets to watch, or no internet) the phone is left to sleep instead: the loop then
                    // simply runs slower until there is something again.
                    if (Alerts.somethingToWatch(applicationContext)) {
                        wakeLock?.acquire(WAKE_MS)
                        runCatching { Alerts.checkInBackground(applicationContext) }
                    } else {
                        wakeLock?.takeIf { it.isHeld }?.release()
                    }
                    delay(Alerts.INSTANT_INTERVAL_MS)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}

/** "Mark as read" button on payment notifications: simply dismisses that notification. */
class MarkReadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        NotificationManagerCompat.from(context).cancel(id)
    }

    companion object {
        const val EXTRA_ID = "id"
    }
}

/** Restarts alerts after the phone reboots or the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { Alerts.apply(context) }
        }
    }
}

/** Time for one wallet's balances before the daily summary. */
private const val REFRESH_BUDGET_MS = 15_000L

/** Once a day: "Total ₹X · +1.2% today", with balances read just before. */
class DailySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = Store(applicationContext)
        try { return summary(store) } finally {
            if (store.dailySummary) runCatching { Alerts.scheduleNextDaily(applicationContext) }
        }
    }

    private suspend fun summary(store: Store): Result {
        if (!store.dailySummary || !Alerts.canNotify(applicationContext)) return Result.success()
        // In the app's language and currency, like the payment alerts.
        Alerts.useAppLanguage(applicationContext, store)
        fiat = store.currency
        fiatRate = store.currencyRate
        etherscanKey = store.etherscanKey // also when only the background runs (after a reboot)
        tronGridKey = store.tronKey
        val mine = store.loadAddresses().filter { !it.contact && !it.archived && !it.onExchange }
        // Today's balances, not the ones from when the app was last open. A wallet that doesn't answer keeps its last.
        var stale = 0
        for (w in mine) {
            val type = lookupType(w.address) ?: continue
            val fresh = try {
                withRequestBudget(REFRESH_BUDGET_MS) { lookup(w.address, type) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (fresh != null && fresh.none { it.error != null } && store.loadAddresses().any { it.address == w.address })
                store.saveCache(w.address, Cached(fresh, System.currentTimeMillis()))
            else stale++
        }
        val results = distinctResults(mine, store::loadCache)
        if (results.isEmpty()) return Result.success()
        val total = worthOf(results).usd
        val change = runCatching { dayChange(results) }.getOrNull()
        // Yesterday's payments (from midnight to midnight): what came in and went out, and how many.
        val today = java.time.LocalDate.now()
        fun midnight(d: java.time.LocalDate) = d.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val day = paymentTotals(store, midnight(today.minusDays(1)), midnight(today))
        val text = buildString {
            append(tr("Total")).append(" ").append(if (store.hideBalances) "••••" else money(total))
            if (change != null) {
                val sign = if (change.usd.signum() >= 0) "+" else "−"
                append(" · ").append(sign).append(String.format(java.util.Locale.US, "%.2f", kotlin.math.abs(change.percent)))
                    .append("% ").append(tr("today"))
            }
            if (day.inCount + day.outCount > 0 && !store.hideBalances) {
                append("\n").append(tr("Yesterday")).append(": ")
                if (day.inCount > 0) append("+").append(money(day.inUsd)).append(" ").append(tr("in")).append(" (").append(day.inCount).append(")")
                if (day.inCount > 0 && day.outCount > 0) append(" · ")
                if (day.outCount > 0) append("−").append(money(day.outUsd)).append(" ").append(tr("out")).append(" (").append(day.outCount).append(")")
            } else if (day.inCount + day.outCount == 0 && store.alertsEnabled) {
                // Only payment alerts log payments: with them off, "none" isn't known.
                append("\n").append(tr("No payments yesterday"))
            }
            if (stale > 0) append("\n").append(tr("Some balances couldn't be refreshed."))
        }
        Alerts.notify(applicationContext, 9_000_001, tr("Your daily summary"), text, Alerts.SUMMARY_CHANNEL)
        return Result.success()
    }
}