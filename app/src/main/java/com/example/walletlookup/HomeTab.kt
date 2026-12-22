package com.example.walletlookup

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.util.Locale
import kotlinx.coroutines.flow.first

// The Home tab: total, recent payments, and the page of the address being looked at.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeTab(
    /** Payments that came in today, for the Total card; tapping it opens the monthly summary. */
    receivedToday: PaymentTotals?,
    alertsOn: Boolean,
    onOpenMonths: () -> Unit,
    saved: List<SavedAddress>,
    cache: Map<String, Cached>,
    syncing: Set<String>,
    address: String,
    loading: Boolean,
    message: String?,
    results: List<ChainResult>,
    groups: List<String>,
    onRefresh: () -> Unit,
    onSave: (SavedAddress) -> Unit,
    safety: Safety?,
    safetyLoading: Boolean,
    safetyError: String? = null,
    onRetrySafety: () -> Unit = {},
    onHistory: () -> Unit,
    /** This address's latest transfers (network, transfer), newest first, for the list under the safety check. */
    recentOf: (String) -> List<Pair<String, Transfer>> = { emptyList() },
    onToggleHidden: () -> Unit,
    onScan: () -> Unit,
    onReceive: (SavedAddress) -> Unit,
    dayChange: DayChange?,
    tokens: List<TokenBalance>?,
    /** Opened from the Wallets tab: show a back link instead of the total and search buttons. */
    detail: Boolean,
    /** "Update available" on Home was tapped: go to Settings → Updates. */
    onOpenUpdate: () -> Unit = {},
    backLabel: String,
    onBack: () -> Unit,
    recent: List<Pair<String, Long>>,
    onPaste: (String) -> Boolean,
    onCheckTx: () -> Unit,
    onCompare: () -> Unit,
    onSendCheck: () -> Unit = {},
    /** Days since the last backup when a reminder is due (0 = never backed up), else null. */
    backupDue: Int? = null,
    onOpenBackup: () -> Unit = {},
    onOpen: (String) -> Unit,
    onClearRecent: () -> Unit,
    platform: Platform?,
    recentTx: List<Triple<String, String, Transfer>>,
    onOpenTx: (String, Transfer) -> Unit,
) {
    val context = LocalContext.current
    // A newer version found by the daily check (or in Settings), shown as one small line under the total.
    val newer = UpdateState.known
    val clipboard = LocalClipboardManager.current
    val savedWallet = saved.firstOrNull { it.address == address }
    val addressNames = remember(saved) { nameLabels(saved) }
    val type = remember(address) { lookupType(address) }
    val typo = remember(address) { mistyped(address) }
    val twin = remember(address, saved) { lookalike(address, saved) }
    var showSave by remember { mutableStateOf(false) }
    // Another address opened (shared from Telegram, say) while Save was open: close it, or saving would act on the
    // new address with the old one's fields (and could replace a different wallet).
    LaunchedEffect(address) { showSave = false }
    var showRecent by remember { mutableStateOf(false) }

    // On the overview the total card's sweeping light is the one updating sign, so the pull's dots only fill while
    // pulling. An opened address keeps them rippling in the gap until its own balances have loaded.
    BatPullToRefresh(
        isRefreshing = if (detail) loading else syncing.isNotEmpty(),
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
        ownStatus = !detail,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Every item has a key, so each keeps its own state (e.g. "See all") when others appear or go.
            if (detail) {
                item(key = "back") {
                    TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) { Text(backLabel) }
                }
            } else {
            item(key = "total") {
                TotalHeader(saved.filter { !it.contact && !it.archived && !it.onExchange }, cache, syncing, dayChange, onToggleHidden,
                    receivedToday, alertsOn, onOpenMonths)
            }
            // A newer version found by the daily check (or by Settings): one small line, tap to update.
            if (newer != null) item(key = "updateBanner") { UpdateBanner(newer, onOpenUpdate) }
            if (backupDue != null) item(key = "backup") { BackupBanner(backupDue, onOpenBackup) }
            item(key = "actions") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Tap: finds the address in whatever was copied (even a whole message), else shows recent checks.
                    // Long-press: always opens recent checks and the tools (check a transaction, compare addresses).
                    Row(
                        Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(26.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .combinedClickable(
                                onClick = { if (!onPaste(clipboard.getText()?.text.orEmpty())) showRecent = true },
                                onLongClickLabel = tr("More"),
                                onLongClick = { showRecent = true },
                            ),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.width(8.dp))
                        Text("Paste & check", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    OutlinedButton(onClick = onScan, modifier = Modifier.height(52.dp)) { Text("Scan") }
                }
            }
            // Just sent to one of your exchange deposit addresses: show it until it's surely credited.
            val deposits = recentTx.mapNotNull { (w, net, t) ->
                saved.firstOrNull { it.address == w }?.takeIf { s ->
                    t.incoming && t.time > 0 && System.currentTimeMillis() - t.time < 30 * 60_000L &&
                        s.onExchange && knownPlatform(s.address) == null
                }?.let { Triple(it, net, t) }
            }.take(3)
            if (deposits.isNotEmpty()) item(key = "deposits") { DepositsCard(deposits) }
            val mine = saved.filter { !it.contact && !it.archived }
            if (recentTx.isNotEmpty()) {
                item(key = "recentTx") {
                    // Folder · name; the short address only when two of your wallets share that name.
                    // Folder · name; the saved name is enough (no shortened address).
                    val walletName: (String) -> String? = { w -> saved.firstOrNull { it.address == w }?.let(::walletLabel) }
                    var all by remember { mutableStateOf(false) }
                    RecentTxSection(
                        recentTx.take(5),
                        names = addressNames,
                        walletName = walletName,
                        onOpen = onOpenTx,
                        onSeeAll = if (recentTx.size > 5) ({ all = true }) else null,
                    )
                    // "See all": the latest 30 across your wallets.
                    if (all) ModalBottomSheet(onDismissRequest = { all = false }) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
                            RecentTxSection(recentTx, names = addressNames, walletName = walletName,
                                onOpen = { n, t -> all = false; onOpenTx(n, t) }, title = "All recent transactions")
                        }
                    }
                }
            }
            if (mine.isEmpty()) item(key = "empty") { EmptyHint() }
            }
            if (address.isNotEmpty()) {
                item(key = "address") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                savedWallet?.let(::walletLabel) ?: addressNames.labelFor(address, netOf(address)) ?: labelOf(address),
                                translate = false,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (savedWallet != null || netOf(address) != null) {
                                Text(labelOf(address),
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            savedWallet?.note?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                            }
                            Text(
                                rawAddress(address),
                                modifier = Modifier.clickable { copyAddress(context, address) },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis,
                            )
                        }
                    }
                    if (type != null) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = onHistory) { Text("History") }
                            TextButton(onClick = { onReceive(savedWallet ?: SavedAddress(type.label, address)) }) { Text("QR") }
                            TextButton(onClick = {
                                shareWallet(context, savedWallet?.name, address)
                            }) { Text("Share") }
                            TextButton(onClick = { showSave = true }) { Text(if (savedWallet == null) "Save" else "Edit") }
                        }
                    }
                }
            }
            if (loading && results.isEmpty()) {
                item(key = "checking") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BatSpinner(size = 18.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Checking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (typo) item(key = "typo:$address") { TypoCard() }
            message?.let { m -> item(key = "message") { Text(m, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
            // Exchange identity (badge, name, balance warning) or, for a very busy business / bot address, a red
            // warning, shown above the balance so it's read first.
            val exchangeId = if (type != null && results.isNotEmpty())
                exchangeIdentity(address, platform, savedWallet?.group.orEmpty(), savedWallet?.name.orEmpty()) else null
            if (exchangeId != null) {
                item(key = "exchange:$address") { ExchangeCard(exchangeId) }
            } else if (type != null && results.isNotEmpty()) {
                val sentTx = results.mapNotNull { r -> r.rows.firstOrNull { it.first == "Transactions sent" }?.second?.toLongOrNull() }.maxOrNull() ?: 0
                exchangeNote(address, sentTx)?.let { note ->
                    item(key = "note:$address") { WalletNote(note, warning = isBusyAddress(address, sentTx)) }
                }
            }
            // Keyed by address, so "Show anyway" on one exchange wallet doesn't stay open for the next one.
            if (type != null && results.isNotEmpty()) item(key = "balance:$address") {
                BalanceCard(type, results,
                    exchange = exchangeId != null || isExchangeWallet(address, savedWallet?.group.orEmpty(), savedWallet?.name.orEmpty()),
                    // An exchange's own wallet holds everyone's coins: its total is hidden until you ask for it.
                    hiddenAtFirst = exchangeId?.ownWallet == true || savedWallet?.onExchange == true)
            }
            if (!tokens.isNullOrEmpty()) item(key = "tokens:$address") { OtherTokensCard(tokens) }
            // Not activated: every network answered and none shows a balance or any activity.
            val unused = results.isNotEmpty() && results.all { it.error == null && !it.active }
            // Networks that didn't answer: a clean result would only be partial.
            val unanswered = results.filter { it.error != null }.map { it.network }
            // Keyed by address, so its open Details don't carry over to the next address.
            if (type != null) item(key = "safety:$address") {
                SafetyCard(safety, safetyLoading, twin, savedWallet, platform, unused, unanswered,
                    error = safetyError, retrying = loading || safetyLoading, onRetry = onRetrySafety)
            }
            // This address's last 5 transactions, and a button to its full history.
            val last5 = recentOf(address).take(5)
            if (type != null && last5.isNotEmpty()) item(key = "last5:$address") {
                RecentTxSection(last5.map { (net, t) -> Triple(address, net, t) }, names = addressNames, walletName = { null },
                    onOpen = onOpenTx, title = "Recent transactions")
                OutlinedButton(onClick = onHistory, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("See all transactions") }
            }
        }
    }

    if (showRecent) {
        ModalBottomSheet(onDismissRequest = { showRecent = false }) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 32.dp)) {
                if (recent.isEmpty()) {
                    Text("Copy a wallet address first, then tap Paste & check.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                } else {
                    RecentSection(recent, { showRecent = false; onOpen(it) }, { onClearRecent(); showRecent = false })
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { showRecent = false; onCheckTx() }, modifier = Modifier.weight(1f)) { Text("Check transaction") }
                    OutlinedButton(onClick = { showRecent = false; onCompare() }, modifier = Modifier.weight(1f)) { Text("Compare") }
                }
                OutlinedButton(onClick = { showRecent = false; onSendCheck() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text("Check before sending")
                }
            }
        }
    }
    if (showSave) {
        WalletDialog(
            title = if (savedWallet == null) "Save wallet" else "Edit wallet",
            initial = savedWallet ?: SavedAddress("", address),
            addressEditable = false,
            groups = groups,
            // The network chips can change the address: never onto one that's already saved.
            existing = saved,
            onDismiss = { showSave = false },
            onConfirm = { onSave(it); showSave = false },
        )
    }
}

/** Total of all saved wallets. Tap it to hide or show amounts. */
@Composable
private fun TotalHeader(
    saved: List<SavedAddress>,
    cache: Map<String, Cached>,
    syncing: Set<String>,
    change: DayChange?,
    onToggleHidden: () -> Unit,
    /** What came in today (logged payments), and opens the monthly summary. */
    receivedToday: PaymentTotals? = null,
    /** Payments are only logged while payment alerts are on; without them "nothing today" can't be known. */
    alertsOn: Boolean = true,
    onOpenMonths: () -> Unit = {},
) {
    // While balances load, a gold light sweeps along the card's bottom edge, fading in and out with the update.
    val busy = syncing.isNotEmpty()
    val sweepAlpha by animateFloatAsState(if (busy) 1f else 0f, tween(400), label = "sweep")
    val known = saved.mapNotNull { cache[it.address] }
    val total = remember(saved, cache) { worthOf(saved) { cache[it] } }
    // A card like the others in the theme (no fixed dark block in Light): a small gold "Total" header, the total,
    // and today's change as a green or red pill.
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onToggleHidden),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
            CardHeader(tr("Total"), Icons.Filled.Home, TabAccent.Home)
            Text(
                if (saved.isEmpty()) money(BigDecimal.ZERO) else if (known.isEmpty()) "…" else hideable(money(total.usd)),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (total.incomplete) {
                Text("A coin's price is unavailable, so this isn't everything.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            change?.takeIf { known.isNotEmpty() }?.let { ch ->
                val up = ch.usd.signum() >= 0
                val sign = if (up) "+" else "−"
                val pct = String.format(Locale.US, "%.2f", kotlin.math.abs(ch.percent))
                // Large text: "today" goes to the next line instead of being broken in the middle.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 8.dp)) {
                    Text(
                        hideable("$sign${money(ch.usd.abs())} ($sign$pct%)"),
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        color = if (up) UpGreen else DownRed,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background((if (up) UpGreen else DownRed).copy(alpha = 0.13f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                    Text(tr("today"), style = MaterialTheme.typography.labelLarge, color = Muted)
                }
            }
            // Received today: the payments that came in since midnight. Tap for this month and last month.
            receivedToday?.takeIf { known.isNotEmpty() }?.let { r ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpenMonths)
                        .padding(vertical = 2.dp),
                ) {
                    Text(tr("Received today") + " ", style = MaterialTheme.typography.labelLarge, color = Muted)
                    Text(
                        if (r.inCount == 0) (if (alertsOn) "—" else tr("needs payment alerts"))
                        else "+" + hideable(money(r.inUsd)) + " (" + r.inCount + ")",
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        color = if (r.inCount == 0) Muted else UpGreen, translate = false,
                    )
                    Text("  ›", style = MaterialTheme.typography.labelLarge, color = Muted)
                }
            }
        }
        if (sweepAlpha > 0f) {
            BatSweep(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).alpha(sweepAlpha), color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * One card per address. Networks that share the address (all EVM chains, or Bitcoin + Bitcoin Cash)
 * are combined under one total, with a short section for each network that holds something.
 */
@Composable
private fun BalanceCard(
    type: AddrType,
    results: List<ChainResult>,
    exchange: Boolean = false,
    /** An exchange's own wallet: the total is folded away until "Show anyway" (it's everyone's coins together). */
    hiddenAtFirst: Boolean = false,
) {
    val ok = results.filter { it.error == null }
    val active = ok.filter { it.active }
    val failed = results.filter { it.error != null }
    val multi = results.size > 1
    val sections = if (multi) active else ok
    var revealed by remember(hiddenAtFirst) { mutableStateOf(!hiddenAtFirst) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Text(if (multi) type.label else results.first().network,
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!revealed) {
                Text("Balance hidden", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp))
                Text("It's the exchange's money, not one person's.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { revealed = true }, contentPadding = PaddingValues(0.dp)) { Text("Show anyway") }
                return@Column
            }
            // No network answered: the balance isn't known, which is not the same as zero.
            Text(if (ok.isEmpty()) "—" else hideable(money(totalsOf(ok).usd)), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            // Scope: what this number is (and isn't) for exchange addresses.
            if (exchange) {
                Text("On-chain balance of this address only", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (multi && active.isEmpty() && failed.isEmpty()) {
                Text("Empty on every network", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            sections.forEach { r ->
                // The total is shown above; a status-only result (BNB Beacon, Lightning, no EOS account) has no total row.
                val shown = r.rows.filterNot { it.first == "Total value" }.filter { (label, value) ->
                    when {
                        label == "Status" -> true
                        label.startsWith("USDT") || label.startsWith("USDC") -> value != "0.00" || !multi && label.startsWith("USDT")
                        label == r.nativeSym -> r.native.signum() > 0 || r.usdt.signum() == 0 && !multi
                        else -> false
                    }
                }
                if (multi) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NetworkIcon(r.network, 16.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(r.network, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (shown.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                }
                shown.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (label != "Status") {
                            CoinIcon(label.substringBefore(" ("), 24.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(label.substringBefore(" ("), modifier = Modifier.weight(1f))
                        Text(
                            if (label == "Status") value else hideable(value.substringBefore(" · ")),
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(if (label == "Status") 3f else 1.4f),
                            color = if (label == "Status") MaterialTheme.colorScheme.onSurfaceVariant else ComposeColor.Unspecified,
                        )
                    }
                }
            }
            if (failed.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(tr("Couldn't reach:") + " " + failed.joinToString(", ") { it.network },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/**
 * Note shown above a wallet's balance when it isn't one person's money. [warning] (a very busy business / bot
 * address) is red with a bold title so it can't be missed; exchange wallets get a calmer grey note.
 */
@Composable
private fun WalletNote(text: String, warning: Boolean) {
    val accent = if (warning) OutRed else MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (warning) OutRed.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Icon(if (warning) Icons.Filled.Warning else Icons.Filled.Info, contentDescription = null, tint = accent,
                modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(if (warning) "Not a personal wallet" else "Exchange wallet", fontWeight = FontWeight.Bold,
                    color = if (warning) OutRed else MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(2.dp))
                Text(text, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** An address whose checksum is wrong ([mistyped]). */
@Composable
private fun TypoCard() {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text(tr("This address has a typo") + " · " + tr("don't send"), fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer, translate = false)
            Spacer(Modifier.height(4.dp))
            Text(TYPO_HELP, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

/** This month and last month: what came in and went out (logged payments of your own wallets), in your currency. */
@Composable
internal fun MonthsDialog(store: Store, onDismiss: () -> Unit) {
    val zone = java.time.ZoneId.systemDefault()
    val thisMonth = java.time.LocalDate.now().withDayOfMonth(1)
    fun start(d: java.time.LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    val rows = remember {
        listOf(thisMonth, thisMonth.minusMonths(1), thisMonth.minusMonths(2)).map { m ->
            m to paymentTotals(store, start(m), start(m.plusMonths(1)))
        }
    }
    val monthName = java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", java.util.Locale.forLanguageTag(I18n.lang))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Payments by month") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                rows.forEach { (m, t) ->
                    Column {
                        Text(monthName.format(m).replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.SemiBold, translate = false)
                        Row {
                            Text(tr("In") + " ", color = Muted)
                            Text(if (t.inCount == 0) "—" else "+" + hideable(money(t.inUsd)) + " (" + t.inCount + ")",
                                color = if (t.inCount == 0) Muted else UpGreen, translate = false)
                        }
                        Row {
                            Text(tr("Out") + " ", color = Muted)
                            Text(if (t.outCount == 0) "—" else "−" + hideable(money(t.outUsd)) + " (" + t.outCount + ")",
                                color = if (t.outCount == 0) Muted else DownRed, translate = false)
                        }
                    }
                }
                if (!store.alertsEnabled) Text("Payment alerts are off, so new payments aren't counted here.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Text("From the payments Batwallet logged for your wallets (not contacts or exchanges' own wallets).",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
