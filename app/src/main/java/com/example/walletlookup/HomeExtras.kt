package com.example.walletlookup

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/** Recognisable tokens beyond USDT/USDC and the native coin. Not counted in totals. */
@Composable
fun OtherTokensCard(tokens: List<TokenBalance>) {
    Card(Modifier.fillMaxWidth().animateContentSize()) {
        Column(Modifier.padding(18.dp)) {
            Text("Other tokens", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            tokens.take(20).forEach { t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(t.symbol)
                        Text(t.network, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                        Text(hideable(fmt(t.amount)), textAlign = TextAlign.End)
                        t.usd?.let {
                            Text(hideable(money(it)), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("Not included in your total.", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SectionHeader(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = TapSize), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextButton(onClick = onAction, modifier = Modifier.offset(x = 12.dp)) { Text(action) }
    }
}

/** Home's quiet backup nudge; tap to go to Settings → Backup. [days] since the last backup, 0 when there never was one. */
@Composable
fun BackupBanner(days: Int, onClick: () -> Unit) {
    QuietLine(if (days == 0) tr("No backup yet") else tr("No backup for %d days").replace("%d", days.toString()), "Export", onClick)
}

/**
 * When payment alerts last checked [wallet], in orange once that's too long ago or never happened. [onlyOverdue]: shown
 * only then (the Wallets list). Nothing while alerts are off, or for a wallet they don't watch.
 */
@Composable
internal fun LastChecked(wallet: SavedAddress, onlyOverdue: Boolean = false) {
    if (!Alerts.watches(wallet)) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun read(): Pair<String, Boolean>? {
        val store = Store(context)
        if (!store.alertsEnabled) return null
        val last = Alerts.lastAnswered(context, wallet.address)
        // Shorter in the list, where it has to fit beside the balance.
        return (if (last == 0L) tr(if (onlyOverdue) "Not checked yet" else "Not checked for payments yet")
            else tr(if (onlyOverdue) "Last checked" else "Last checked for payments") + " " + ago(last)) to
            Alerts.overdue(last, System.currentTimeMillis(), store.instantAlerts)
    }
    var line by remember(wallet.address) { mutableStateOf(read()) }
    // Read again now and then while on screen: a check may have run, and "5 min ago" grows.
    LaunchedEffect(wallet.address, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { line = read(); kotlinx.coroutines.delay(10_000) } }
    }
    line?.takeIf { it.second || !onlyOverdue }?.let { (text, overdue) ->
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (overdue) Caution else Muted, translate = false)
    }
}

/** Addresses you checked recently that aren't saved. */
@Composable
fun RecentSection(recent: List<Pair<String, Long>>, onOpen: (String) -> Unit, onClear: () -> Unit) {
    Column {
        SectionHeader("Recently checked", "Clear", onClear)
        Card(Modifier.fillMaxWidth().animateContentSize()) {
            Column(Modifier.padding(vertical = 6.dp)) {
                recent.forEach { (a, time) ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(a) }.padding(horizontal = 18.dp, vertical = 10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                rawAddress(a).let { r -> if (r.length > 22) r.take(10) + "…" + r.takeLast(8) else r },
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                            )
                            // Network and when you checked it.
                            Text(labelOf(a) + (if (time > 0) " · " + shortDate(time / 1000) else ""),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** First-run hint when there's nothing saved or checked yet. */
@Composable
fun EmptyHint(onAdd: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = Space.l), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        BatIcon(R.drawable.ic_wallet, size = 32.dp, tint = Muted)
        Spacer(Modifier.height(Space.m))
        Text(
            "Copy a wallet address and tap Paste & check, or scan its QR code. Save your own wallets to see them here.",
            style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.m))
        SecondaryButton("Add wallet", onAdd)
    }
}

/** About how long an exchange takes to credit a deposit on each network (its usual confirmations). */
private val CREDIT_MINUTES = mapOf("Tron" to 1, "BSC" to 1, "Solana" to 1, "TON" to 1, "Aptos" to 1, "Ethereum" to 3, "Polygon" to 5)

/**
 * Money that just reached one of your exchange deposit addresses (last 30 minutes): "confirming" while the exchange
 * usually waits for confirmations, then "should be in your account now".
 */
@Composable
fun DepositsCard(items: List<Triple<SavedAddress, String, Transfer>>) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(20_000); now = System.currentTimeMillis() } }
    Card(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items.forEach { (w, net, t) ->
                val exchange = w.group.ifBlank { w.name }
                val ready = now - t.time >= (CREDIT_MINUTES[net] ?: 3) * 60_000L
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (ready) BatIcon(R.drawable.ic_check, tint = InGreen, modifier = Modifier.padding(end = 4.dp))
                    else BatSpinner(Modifier.padding(end = 8.dp), size = 16.dp)
                    Column(Modifier.weight(1f)) {
                        Text(tr("Deposit to") + " $exchange · $net", fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(if (ready) tr("Should be in your") + " $exchange " + tr("account now")
                            else tr("Confirming") + " · " + tr("about") + " ${CREDIT_MINUTES[net] ?: 3} " + tr("min"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("+" + hideable(transferValue(t.amount, t.symbol)), fontWeight = FontWeight.SemiBold, color = InGreen)
                }
            }
        }
    }
}

/** Keeps the one long coin name ([FOREIGN_USDT]) on several lines, so the sender beside it stays readable. */
internal fun amountWidth(symbol: String): Modifier = if (symbol == FOREIGN_USDT) Modifier.widthIn(max = 140.dp) else Modifier

/** Latest transfers across your wallets. Tap one for its full details. */
@Composable
fun RecentTxSection(
    items: List<Triple<String, String, Transfer>>,
    names: Map<String, String>,
    walletName: (String) -> String?,
    onOpen: (String, Transfer) -> Unit,
    /** Shown as "See all" in the header when there are more than these rows. */
    onSeeAll: (() -> Unit)? = null,
    title: String = "Recent transactions",
) {
    Column {
        SectionHeader(title, if (onSeeAll != null) "See all" else null, onSeeAll ?: {})
        Card(Modifier.fillMaxWidth().animateContentSize()) {
            Column(Modifier.padding(vertical = 4.dp)) {
                items.forEach { (w, net, t) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(net, t) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        DirectionIcon(t.symbol, t.incoming)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            // Your name for the other side, looked up once for the row.
                            val named = t.counterparty?.let { names.labelFor(it, net) }
                            val unnamed = t.counterparty?.takeIf { named == null }
                            val other = t.counterparty?.let { named ?: knownPlatform(it) ?: (it.take(6) + "…" + it.takeLast(4)) }
                            val twin = unnamed?.let(::lookalikeOf)
                            if (twin != null) {
                                Text(tr("Lookalike of") + " " + walletLabel(twin) + " · " + tr("don't copy"),
                                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = OutRed)
                            }
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                exchangeFor(t.counterparty, named)?.let {
                                    ExchangeBadge(it, 16.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                // No other address (a fee or a contract call): just say which way it went.
                                // No details yet (still being matched): say so instead of a bare "Received".
                                Text(if (other != null) fromTo(t.incoming, other)
                                    else tr(if (t.incoming) "Received" else "Sent") + (if (t.hash == null && System.currentTimeMillis() - t.time < detailsWindowMs(t.symbol)) " · " + tr("finding details…") else ""),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                            }
                            // Which of your wallets it was, then when. The time is never cut off: a long wallet name
                            // gives way first ("Broke sato… · Yesterday 21:09").
                            Row {
                                Text(walletName(w) ?: net, translate = false,
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                Text(" · " + (if (t.time > 0) shortDate(t.time / 1000) else tr("Pending")),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    softWrap = false)
                            }
                        }
                        Spacer(Modifier.width(Space.s))
                        // In your chosen currency; the coin amount is on the transaction's page.
                        Text((if (t.incoming) "+" else "−") + hideable(transferValue(t.amount, t.symbol)),
                            fontWeight = FontWeight.SemiBold, color = if (t.incoming) InGreen else OutRed,
                            modifier = amountWidth(t.symbol), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
        }
    }
}