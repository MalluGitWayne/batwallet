package com.example.walletlookup

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import java.math.BigDecimal

/**
 * Home-screen widget: your total (your own wallets, like Home's) and what came in today. With "Hide balances" or
 * the app lock on it shows dots instead of amounts. Tapping it opens Batwallet. The app redraws it whenever saved
 * balances or payments change ([refresh]); it has no timer of its own.
 */
class TotalWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, manager, ids)

    companion object {
        /** Redraws every Batwallet widget on the home screen (nothing to do when there is none). */
        fun refresh(context: Context) = runCatching {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TotalWidget::class.java))
            if (ids.isNotEmpty()) draw(context, manager, ids)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val store = Store(context)
            I18n.load(context)
            I18n.lang = store.language
            fiat = store.currency
            fiatRate = store.currencyRate
            val hidden = store.hideBalances || Alerts.appLockOn(context, store)
            val mine = store.loadAddresses().filter { !it.contact && !it.archived && !it.onExchange }
            val total = mine.mapNotNull { store.loadCache(it.address)?.totals?.usd }.fold(BigDecimal.ZERO, BigDecimal::add)
            val midnight = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val today = runCatching { paymentTotals(store, midnight, Long.MAX_VALUE) }.getOrNull()
            val views = RemoteViews(context.packageName, R.layout.widget_total).apply {
                setTextViewText(R.id.widget_total, if (mine.isEmpty()) "—" else if (hidden) "••••" else money(total))
                setTextViewText(R.id.widget_today, tr("Received today") + " " + when {
                    today == null || today.inCount == 0 -> "—"
                    hidden -> "••••"
                    else -> "+" + money(today.inUsd) + " (" + today.inCount + ")"
                })
                setOnClickPendingIntent(R.id.widget_root, Alerts.openAppIntent(context))
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
