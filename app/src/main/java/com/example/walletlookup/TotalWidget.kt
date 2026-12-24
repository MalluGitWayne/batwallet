package com.example.walletlookup

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Home-screen widget: your total (your own wallets, like Home's) and what came in today. With "Hide balances" or
 * the app lock on it shows dots instead of amounts. Tapping it opens Batwallet. The app redraws it whenever saved
 * balances or payments change ([refresh]), and at midnight ([WidgetDayWorker]), when "today" starts again.
 */
class TotalWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        draw(context, manager, ids)
        scheduleMidnight(context)
    }

    override fun onDisabled(context: Context) {
        // The last widget was removed: nothing left to redraw.
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(MIDNIGHT) }
    }

    companion object {
        private const val MIDNIGHT = "widget-midnight"

        /** Books the redraw just after the next midnight. [again]: from the redraw itself, to follow it. */
        internal fun scheduleMidnight(context: Context, again: Boolean = false) = runCatching {
            val now = java.time.ZonedDateTime.now()
            val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).plusMinutes(1)
            val req = OneTimeWorkRequestBuilder<WidgetDayWorker>()
                .setInitialDelay(java.time.Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(MIDNIGHT,
                if (again) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, req)
        }

        /** Redraws every Batwallet widget on the home screen (nothing to do when there is none). */
        fun refresh(context: Context) {
            // Off the caller's thread (often the main one), and once for several changes in a row.
            if (waiting.getAndSet(true)) return
            drawer.execute {
                waiting.set(false)
                runCatching {
                    val manager = AppWidgetManager.getInstance(context)
                    val ids = manager.getAppWidgetIds(ComponentName(context, TotalWidget::class.java))
                    if (ids.isNotEmpty()) draw(context, manager, ids)
                }
            }
        }

        private val waiting = java.util.concurrent.atomic.AtomicBoolean()
        private val drawer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "widget").apply { isDaemon = true } }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val store = Store(context)
            I18n.load(context)
            I18n.lang = store.language
            fiat = store.currency
            fiatRate = store.currencyRate
            val hidden = store.hideBalances || Alerts.appLockOn(context, store)
            val mine = store.loadAddresses().filter { !it.contact && !it.archived && !it.onExchange }
            val results = distinctResults(mine, store::loadCache)
            val total = worthOf(results).usd
            val midnight = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val today = runCatching { paymentTotals(store, midnight, Long.MAX_VALUE) }.getOrNull()
            val views = RemoteViews(context.packageName, R.layout.widget_total).apply {
                setTextViewText(R.id.widget_total, if (results.isEmpty()) "—" else if (hidden) "••••" else money(total))
                setTextViewText(R.id.widget_today, tr("Received today") + " " + when {
                    today == null || today.inCount == 0 -> if (store.alertsEnabled) "—" else tr("needs payment alerts")
                    hidden -> "••••"
                    else -> "+" + money(today.inUsd) + " (" + today.inCount + ")"
                })
                setOnClickPendingIntent(R.id.widget_root, Alerts.openAppIntent(context))
            }
            manager.updateAppWidget(ids, views)
        }
    }
}

/** A new day: "Received today" on the widget starts from nothing again. */
class WidgetDayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = AppWidgetManager.getInstance(applicationContext)
        if (manager.getAppWidgetIds(ComponentName(applicationContext, TotalWidget::class.java)).isEmpty()) return Result.success()
        TotalWidget.refresh(applicationContext)
        TotalWidget.scheduleMidnight(applicationContext, again = true)
        return Result.success()
    }
}
