package com.example.walletlookup

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
    /** False until the app was unlocked: a form reopened by Android mustn't open above the lock screen. */
    mayOpen: Boolean = true,
    onAddWallet: () -> Unit = {},
    onPin: (SavedAddress) -> Unit = {},
    onArchive: (SavedAddress) -> Unit = {},
    onDelete: (SavedAddress) -> Unit = {},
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
    // Another address opened (shared from Telegram, say) while Save was open: it closes, or saving would act on the
    // new address with the old one's fields (and could replace a different wallet).
    var showSave by rememberSaveable(address) { mutableStateOf(false) }
    var showRecent by remember { mutableStateOf(false) }
    // Paste & check found nothing to use: the sheet says so.
    var nothingCopied by remember { mutableStateOf(false) }
    var deleting by remember(address) { mutableStateOf(false) }

    // On the overview the total card's sweeping light is the one updating sign, so the pull's dots only fill while
    // pulling. An opened address keeps them rippling in the gap until its own balances have loaded.
    BatPullToRefresh(
        isRefreshing = if (detail) loading else syncing.isNotEmpty(),
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
        ownStatus = !detail,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
        // On a tablet or sideways the page stays a readable column in the middle.
        val side = pageSide(maxWidth)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = side, end = side, top = if (detail) Space.s else Space.l, bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            // Every item has a key, so each keeps its own state (e.g. "See all") when others appear or go.
            if (detail) {
                item(key = "back") {
                    // Where you came from on the left; the page's main action, saving, on the right.
                    BackRow(backLabel, onBack) {
                        // Not offered for an address with a typo: it can't be right.
                        if (type != null) TextButton(onClick = { showSave = true }, modifier = Modifier.offset(x = Space.s), contentPadding = PaddingValues(horizontal = Space.s)) {
                            Text(if (savedWallet == null) "Save" else "Edit", style = MaterialTheme.typography.titleMedium)
                        }
                        savedWallet?.let { w ->
                            var menu by remember { mutableStateOf(false) }
                            Box {
                                IconAction(R.drawable.ic_ellipsis, "More", { menu = true })
                                BatMenu(menu, { menu = false }) {
                                    MenuItem(if (w.pinned) "Unpin" else "Pin to top", if (w.pinned) R.drawable.ic_pin_off else R.drawable.ic_pin) { menu = false; onPin(w) }
                                    MenuItem(if (w.archived) "Unarchive" else "Archive", R.drawable.ic_archive) { menu = false; onArchive(w) }
                                    MenuItem("Delete", R.drawable.ic_trash_2, danger = true) { menu = false; deleting = true }
                                }
                            }
                        }
                    }
                }
            } else {
            item(key = "total") {
                TotalHeader(saved.filter { !it.contact && !it.archived && !it.onExchange }, cache, syncing, dayChange, onToggleHidden,
                    receivedToday, alertsOn, onOpenMonths)
            }
            item(key = "actions") {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    // Finds the address in whatever was copied (even a whole message), else shows recent checks.
                    PrimaryButton("Paste & check", { if (!onPaste(clipboard.getText()?.text.orEmpty())) { nothingCopied = true; showRecent = true } },
                        Modifier.weight(1f).fillMaxHeight(), icon = R.drawable.ic_clipboard_paste, onLongClick = { nothingCopied = false; showRecent = true })
                    IconTileButton(R.drawable.ic_scan_line, "Scan", onScan, Modifier.fillMaxHeight())
                    // Recent checks and the tools (check a transaction, compare addresses, check before sending).
                    IconTileButton(R.drawable.ic_ellipsis, "More", { nothingCopied = false; showRecent = true }, Modifier.fillMaxHeight())
                }
            }
            // A newer version, or a backup that's due: a quiet line each, never competing with the main button.
            if (newer != null) item(key = "updateBanner") { UpdateBanner(newer, onOpenUpdate) }
            if (backupDue != null) item(key = "backup") { BackupBanner(backupDue, onOpenBackup) }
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
                    if (all) ModalBottomSheet(onDismissRequest = { all = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
                            RecentTxSection(recentTx, names = addressNames, walletName = walletName,
                                onOpen = { n, t -> all = false; onOpenTx(n, t) }, title = "All recent transactions")
                        }
                    }
                }
            }
            if (mine.isEmpty()) item(key = "empty") { EmptyHint(onAddWallet) }
            }
            if (address.isNotEmpty()) {
                item(key = "address") {
                    Column {
                        Text(
                            savedWallet?.let(::walletLabel) ?: addressNames.labelFor(address, netOf(address)) ?: labelOf(address),
                            translate = false, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() },
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if (savedWallet != null) Text(labelOf(address), style = MaterialTheme.typography.bodyMedium, color = Muted)
                        savedWallet?.note?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = Space.xs), translate = false)
                        }
                        Row(
                            Modifier.heightIn(min = TapSize).clip(Radius.s)
                                .clickable(onClickLabel = tr("Copy"), role = Role.Button) { copyAddress(context, address) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                rawAddress(address), modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = Muted, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, translate = false,
                            )
                            Spacer(Modifier.width(Space.s))
                            BatIcon(R.drawable.ic_copy, size = 16.dp, tint = Muted)
                        }
                        savedWallet?.let { LastChecked(it) }
                    }
                }
            }
            // First of all: is it safe? A wrong address or a danger is a solid red banner, before any balance.
            if (typo) item(key = "typo:$address") { TypoCard() }
            message?.let { m -> item(key = "message") { Text(m, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }
            // Not activated: every network answered and none shows a balance or any activity.
            val unused = neverUsed(results)
            // Networks that didn't answer: a clean result would only be partial.
            val unanswered = notSure(results)
            // Keyed by address, so its open Details don't carry over to the next address.
            if (type != null) item(key = "safety:$address") {
                SafetyCard(safety, safetyLoading || loading && results.isEmpty(), twin, savedWallet, platform, unused, unanswered,
                    error = safetyError, retrying = loading || safetyLoading, onRetry = onRetrySafety,
                    noScamList = type.label.takeUnless { scamListCovers(type) })
            }
            // Exchange identity (badge, name, balance warning) or, for a very busy business / bot address, a red
            // warning, shown above the balance so it's read first.
            val exchangeId = if (type != null && results.isNotEmpty())
                exchangeIdentity(address, platform, savedWallet?.group.orEmpty(), savedWallet?.name.orEmpty(), savedWallet?.exchange) else null
            if (exchangeId != null) {
                item(key = "exchange:$address") { ExchangeCard(exchangeId) }
            } else if (type != null && results.isNotEmpty()) {
                val sentTx = results.mapNotNull { r -> r.rows.firstOrNull { it.first == "Transactions sent" }?.second?.toLongOrNull() }.maxOrNull() ?: 0
                exchangeNote(address, sentTx)?.let { note ->
                    item(key = "note:$address") { WalletNote(note, warning = isBusyAddress(address, sentTx)) }
                }
            }
            // Keyed by address, so "Show anyway" on one exchange wallet doesn't stay open for the next one.
            if (type != null) item(key = "balance:$address") {
                BalanceCard(type, results, loading = loading && results.isEmpty(),
                    exchange = exchangeId != null || (savedWallet?.onExchange ?: isExchangeWallet(address)),
                    // An exchange's own wallet holds everyone's coins: its total is hidden until you ask for it.
                    hiddenAtFirst = exchangeId?.ownWallet == true || savedWallet?.onExchange == true) {
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        val tile = Modifier.weight(1f).fillMaxHeight()
                        ActionTile(R.drawable.ic_history, "History", onHistory, tile)
                        ActionTile(R.drawable.ic_qr_code, "QR code", { onReceive(savedWallet ?: SavedAddress(type.label, address)) }, tile)
                        ActionTile(R.drawable.ic_share_2, "Share", { shareWallet(context, savedWallet?.name, address) }, tile)
                    }
                }
            }
            if (!tokens.isNullOrEmpty()) item(key = "tokens:$address") { OtherTokensCard(tokens) }
            // This address's last 5 transactions, and a button to its full history.
            val last5 = recentOf(address).take(5)
            if (type != null && last5.isNotEmpty()) item(key = "last5:$address") {
                RecentTxSection(last5.map { (net, t) -> Triple(address, net, t) }, names = addressNames, walletName = { null },
                    onOpen = onOpenTx, title = "Recent transactions")
                TextButton(onClick = onHistory, modifier = Modifier.fillMaxWidth().padding(top = Space.s)) { Text("See all transactions") }
            }
        }
        }
    }

    if (showRecent) {
        ModalBottomSheet(onDismissRequest = { showRecent = false; nothingCopied = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = Space.m, end = Space.m, bottom = Space.xl)) {
                if (nothingCopied) {
                    // A step lighter than the sheet, like the panel below it.
                    Notice(Tone.Neutral, "No wallet address found", "Copy a wallet address first, then tap Paste & check.")
                    Spacer(Modifier.height(Space.m))
                }
                Panel {
                    NavRow(R.drawable.ic_shield_check, "Check before sending", { showRecent = false; onSendCheck() })
                    NavRow(R.drawable.ic_search, "Check transaction", { showRecent = false; onCheckTx() })
                    NavRow(R.drawable.ic_copy, "Compare addresses", { showRecent = false; onCompare() })
                }
                Spacer(Modifier.height(Space.m))
                if (recent.isEmpty()) { if (!nothingCopied) Text("Copy a wallet address first, then tap Paste & check.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(horizontal = Space.m)) }
                else RecentSection(recent, { showRecent = false; onOpen(it) }, { onClearRecent(); showRecent = false })
            }
        }
    }
    if (deleting && savedWallet != null) {
        ConfirmDelete(tr("Delete \"%s\"?").replace("%s", savedWallet.name), "This only removes it from this app.", { deleting = false }) { deleting = false; onDelete(savedWallet) }
    }
    if (showSave && mayOpen) {
        WalletDialog(
            title = if (savedWallet == null) "Save wallet" else if (savedWallet.contact) "Edit contact" else "Edit wallet",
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
    // No card: the number itself is the top of the page.
    Column {
        Column(Modifier.fillMaxWidth().clip(Radius.s).clickable(role = Role.Button, onClickLabel = tr("Hide or show amounts"), onClick = onToggleHidden)) {
            Text("Total", style = MaterialTheme.typography.bodyMedium, color = Muted)
            Text(
                if (saved.isEmpty()) money(BigDecimal.ZERO) else if (known.isEmpty()) "…" else hideable(money(total.usd)),
                style = MaterialTheme.typography.displaySmall, translate = false,
            )
            if (total.incomplete) {
                Text("A coin's price is unavailable, so this isn't everything.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            change?.takeIf { known.isNotEmpty() }?.let { ch ->
                val up = ch.usd.signum() >= 0
                val sign = if (up) "+" else "−"
                val pct = String.format(Locale.US, "%.2f", kotlin.math.abs(ch.percent))
                // Large text: "today" goes to the next line instead of being broken in the middle.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.padding(top = Space.xs)) {
                    Text(hideable("$sign${money(ch.usd.abs())} ($sign$pct%)"), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium, color = if (up) InGreen else OutRed, translate = false)
                    Text("today", style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
            }
        }
        // Received today: the payments that came in since midnight. Tap for this month and last month.
        receivedToday?.takeIf { known.isNotEmpty() }?.let { r ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = TapSize).clip(Radius.s).clickable(role = Role.Button, onClick = onOpenMonths),
            ) {
                // Large text: the amount goes under the label instead of being squeezed beside it.
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Received today", style = MaterialTheme.typography.bodyMedium, color = Muted, modifier = Modifier.padding(end = Space.s))
                Text(
                    if (r.inCount == 0) (if (alertsOn) "—" else tr("needs payment alerts"))
                    else "+" + hideable(money(r.inUsd)) + " (" + r.inCount + ")",
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                    color = if (r.inCount == 0) Muted else InGreen, translate = false,
                )
                }
                BatIcon(R.drawable.ic_chevron_right, size = 18.dp, tint = Muted)
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (sweepAlpha > 0f) BatSweep(Modifier.fillMaxSize().alpha(sweepAlpha), color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * What the address holds: the total, then [actions], then its coins. Networks that share the address (all EVM
 * chains, or Bitcoin + Bitcoin Cash) are one row each with what they're worth; tap one for its coins.
 */
@Composable
private fun BalanceCard(
    type: AddrType,
    results: List<ChainResult>,
    /** Nothing has arrived yet: "…" keeps the place, so the page doesn't jump when it does. */
    loading: Boolean = false,
    exchange: Boolean = false,
    /** An exchange's own wallet: the total is folded away until "Show anyway" (it's everyone's coins together). */
    hiddenAtFirst: Boolean = false,
    actions: @Composable () -> Unit,
) {
    val ok = results.filter { it.error == null }
    val active = ok.filter { it.active }
    val failed = results.filter { it.error != null }
    val multi = results.size > 1
    val sections = if (multi) active.sortedByDescending { totalsOf(listOf(it)).usd ?: it.usdt } else ok
    var revealed by remember(hiddenAtFirst) { mutableStateOf(!hiddenAtFirst) }

    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Column {
            Text(if (results.size == 1 && results.first().network != type.label) results.first().network else "Balance",
                style = MaterialTheme.typography.bodyMedium, color = Muted)
            if (!revealed) {
                Text("Balance hidden", style = MaterialTheme.typography.titleLarge)
                Text("It's the exchange's money, not one person's.", style = MaterialTheme.typography.bodyMedium, color = Muted)
                TextButton(onClick = { revealed = true }, contentPadding = PaddingValues(0.dp)) { Text("Show anyway") }
            } else {
                // No network answered: the balance isn't known, which is not the same as zero.
                Text(if (loading) "…" else if (ok.isEmpty()) "—" else hideable(money(totalsOf(ok).usd)), style = MaterialTheme.typography.displaySmall, translate = false)
                // Scope: what this number is (and isn't) for exchange addresses.
                if (exchange) Text("On-chain balance of this address only", style = MaterialTheme.typography.bodySmall, color = Muted)
                if (multi && active.isEmpty() && failed.isEmpty()) {
                    Text("Empty on every network", style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
            }
            if (failed.isNotEmpty()) Text(tr("Couldn't reach:") + " " + failed.joinToString(", ") { it.network },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        actions()
        if (revealed) {
            val coins = sections.map { it to coinRows(it, multi) }.filter { (_, rows) -> multi || rows.isNotEmpty() }
            if (coins.isNotEmpty()) Column(
                Modifier.fillMaxWidth().clip(Radius.l).background(MaterialTheme.colorScheme.surfaceContainer).padding(vertical = Space.s),
            ) {
                coins.forEach { (r, rows) -> androidx.compose.runtime.key(r.network) {
                    if (multi) NetworkCoins(r, rows, openAtFirst = coins.size == 1) else Coins(rows, Modifier.padding(horizontal = Space.m))
                } }
            }
        }
    }
}

/** The rows worth showing: the coins it holds, or a status when that's all there is. The total is shown above. */
private fun coinRows(r: ChainResult, multi: Boolean) = r.rows.filterNot { it.first == "Total value" }.filter { (label, value) ->
    when {
        label == "Status" -> true
        label.startsWith("USDT") || label.startsWith("USDC") -> value != "0.00" || !multi && label.startsWith("USDT")
        label == r.nativeSym -> r.native.signum() > 0 || r.usdt.signum() == 0 && !multi
        else -> false
    }
}

/** One network: its name and what it's worth; tapping shows its coins. */
@Composable
private fun NetworkCoins(r: ChainResult, rows: List<Pair<String, String>>, openAtFirst: Boolean) {
    var open by rememberSaveable(r.network) { mutableStateOf(openAtFirst) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "turn")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = tr(if (open) "Less" else "Details")) { open = !open }.padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NetworkIcon(r.network, 28.dp)
        Spacer(Modifier.width(12.dp))
        Text(r.network, modifier = Modifier.weight(1f))
        Text(hideable(money(totalsOf(listOf(r)).usd)), color = Muted, translate = false)
        Spacer(Modifier.width(Space.s))
        BatIcon(R.drawable.ic_chevron_down, size = 18.dp, tint = Muted, modifier = Modifier.rotate(turn))
    }
    AnimatedVisibility(open, enter = expandVertically(tween(200)) + fadeIn(tween(200)), exit = shrinkVertically(tween(200)) + fadeOut(tween(200))) {
        Coins(rows, Modifier.padding(start = 56.dp, end = Space.m, bottom = Space.s))
    }
}

@Composable
private fun Coins(rows: List<Pair<String, String>>, modifier: Modifier) {
    Column(modifier) {
        rows.forEach { (label, value) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                val coin = if (label == FOREIGN_USDT) label else label.substringBefore(" (")
                if (label != "Status") {
                    CoinIcon(coin, 24.dp)
                    Spacer(Modifier.width(12.dp))
                }
                Text(coin, modifier = Modifier.weight(1f))
                Text(
                    if (label == "Status") value else hideable(value.substringBefore(" · ")),
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(if (label == "Status") 3f else 1.4f),
                    color = if (label == "Status") Muted else ComposeColor.Unspecified,
                )
            }
        }
    }
}

/**
 * Note shown above a wallet's balance when it isn't one person's money. [warning]: a very busy business or bot
 * address, in the caution colour; exchange wallets get a plain panel.
 */
@Composable
private fun WalletNote(text: String, warning: Boolean) =
    Notice(if (warning) Tone.Caution else Tone.Neutral, if (warning) "Not a personal wallet" else "Exchange wallet", text)

/** An address whose checksum is wrong ([mistyped]). */
@Composable
private fun TypoCard() = Notice(Tone.Danger, "Don't send money here", tr("This address has a typo") + ". " + tr(TYPO_HELP))

/** This month and last month: what came in and went out (logged payments of your own wallets), in your currency. */
@Composable
internal fun MonthsDialog(store: Store, onAlerts: () -> Unit, onDismiss: () -> Unit) {
    val zone = java.time.ZoneId.systemDefault()
    val thisMonth = java.time.LocalDate.now().withDayOfMonth(1)
    fun start(d: java.time.LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    val rows = remember {
        listOf(thisMonth, thisMonth.minusMonths(1), thisMonth.minusMonths(2)).map { m ->
            m to paymentTotals(store, start(m), start(m.plusMonths(1)))
        }
    }
    val monthName = java.time.format.DateTimeFormatter.ofPattern("LLLL yyyy", java.util.Locale.forLanguageTag(I18n.lang))
    BatSheet("Payments by month", onDismiss, primary = if (store.alertsEnabled) null else "Turn on payment alerts", onPrimary = onAlerts) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Text("Moves between your own wallets aren't counted.", style = MaterialTheme.typography.bodySmall, color = Muted)
                rows.forEach { (m, t) ->
                    Column {
                        Text(monthName.format(m).replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.SemiBold, translate = false)
                        Row {
                            Text(tr("In") + " ", color = Muted)
                            Text(if (t.inCount == 0) "—" else "+" + hideable(money(t.inUsd)) + " (" + t.inCount + ")",
                                color = if (t.inCount == 0) Muted else InGreen, translate = false)
                        }
                        Row {
                            Text(tr("Out") + " ", color = Muted)
                            Text(if (t.outCount == 0) "—" else "−" + hideable(money(t.outUsd)) + " (" + t.outCount + ")",
                                color = if (t.outCount == 0) Muted else OutRed, translate = false)
                        }
                    }
                }
                if (!store.alertsEnabled) Text("Payment alerts are off, so new payments aren't counted here.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Text("From the payments Batwallet logged for your wallets (not contacts or exchanges' own wallets).",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}
