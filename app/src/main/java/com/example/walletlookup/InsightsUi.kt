package com.example.walletlookup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun short(a: String) = if (a.length > 16) a.take(8) + "…" + a.takeLast(6) else a

/** Stablecoins with 2 decimals, coins with a few more. */
private fun amountText(v: BigDecimal, symbol: String) = if (symbol.startsWith("USD")) fmt2(v) else fmt(v)

// ===================== Safety (compact) =====================

/**
 * One compact card: the verdict for sending money here, which platform the address belongs to, and the
 * individual checks as short ticks. Turns red with a clear warning when the address is flagged or a lookalike.
 */
@Composable
fun SafetyCard(
    safety: Safety?,
    loading: Boolean,
    twin: SavedAddress?,
    savedWallet: SavedAddress?,
    platform: Platform?,
    /** Every network answered and the address has no balance and no activity anywhere: not activated yet. */
    unused: Boolean = false,
    /** Networks that didn't answer: a clean result would only be partial. */
    unanswered: List<String> = emptyList(),
    /** Why the whole check couldn't run this time (the balances didn't load, no internet…). */
    error: String? = null,
    /** The check, or the balances it needs, is running again: Retry shows "Checking again…". */
    retrying: Boolean = false,
    onRetry: (() -> Unit)? = null,
    /** What the address is on when no scam list covers it ("Solana"): nothing found is then no all-clear. */
    noScamList: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    val incomplete = unanswered.isNotEmpty()
    // Checks that couldn't run are listed with their reason under the verdict, not as ticks.
    val failures = safety?.failed.orEmpty()
    val shown = safety?.checks.orEmpty().filter { !it.failed }
    val badCheck = shown.firstOrNull { it.level == Level.BAD }
    val danger = twin != null || badCheck != null
    val verdict = when {
        twin != null -> tr("Lookalike of your saved %s").replace("%s", "\"${twin.name}\"")
        badCheck != null -> badCheck.title
        savedWallet?.contact == true -> tr("Your contact") + " · ${savedWallet.name}"
        // An exchange's wallet (or your deposit address there) isn't yours to spend from.
        savedWallet != null && savedWallet.onExchange -> tr("In your wallets") + " · ${savedWallet.name}"
        savedWallet != null -> "Your own wallet"
        safety == null && loading -> "Checking…"
        safety == null && error != null -> "Couldn't run the safety check"
        safety == null -> "Couldn't check right now"
        // A caution other than "never used" (e.g. "This is a smart contract") is the headline itself.
        safety.level == Level.WARN -> shown.firstOrNull { it.level == Level.WARN && it.title != NO_ACTIVITY_TITLE }?.title
            ?: "New or unused address"
        failures.isNotEmpty() -> "Some checks didn't run"
        noScamList != null -> "Not checked for scams"
        else -> "No red flags found"
    }
    // One look per state: solid red = don't send, orange = caution, green mark = clean, grey = checking or incomplete.
    val notActivated = !danger && savedWallet == null && unused
    val partial = !danger && savedWallet == null && !notActivated && incomplete
    val unknown = R.drawable.ic_circle_question_mark
    val (tone, icon, title) = when {
        danger -> Triple(Tone.Danger, R.drawable.ic_octagon_x, "Don't send money here")
        notActivated -> Triple(Tone.Caution, R.drawable.ic_triangle_alert, "Not activated yet")
        // Your own wallet or contact: green once the checks found nothing wrong (grey while checking).
        // A contact where no scam list exists stays grey: you know them, but nobody checked the address.
        savedWallet?.contact == true && noScamList != null && safety != null && safety.level < Level.WARN -> Triple(Tone.Neutral, unknown, verdict)
        savedWallet != null -> Triple(if (safety != null && safety.level != Level.BAD) Tone.Good else Tone.Neutral,
            if (safety != null) R.drawable.ic_shield_check else unknown, verdict)
        // Grey, not green: a network didn't answer, so the all-clear would only cover part of the address.
        partial -> Triple(Tone.Neutral, unknown, "Couldn't fully check")
        safety == null -> Triple(Tone.Neutral, unknown, verdict)
        safety.level == Level.WARN -> Triple(Tone.Caution, R.drawable.ic_triangle_alert, verdict)
        // Grey too when part of the check couldn't run: "no red flags" would only cover what did.
        failures.isNotEmpty() -> Triple(Tone.Neutral, unknown, verdict)
        noScamList != null -> Triple(Tone.Neutral, unknown, verdict)
        else -> Triple(Tone.Good, R.drawable.ic_shield_check, verdict)
    }
    val subtitle = when {
        twin != null -> tr(verdict) + ". " + tr("Different address made to look like yours. Don't send money to it.")
        badCheck != null -> tr(verdict) + ". " + tr(badCheck.detail) // the reason itself: a scam report, a freeze…
        notActivated -> "This address has never received or sent anything. Double-check it before sending money."
        else -> listOfNotNull(
            // Said on the card itself, not only under Details. Not for your own wallets: nothing to warn about there.
            noScamList?.takeIf { safety != null && (savedWallet == null || savedWallet.contact) }?.let {
                tr("Free scam lists don't cover %s yet. Rely on the other checks and only send to people you trust.").replace("%s", it)
            },
            platform?.let { tr("Platform:") + " " + it.display },
        ).joinToString("\n").ifEmpty { null }
    }
    // What couldn't be checked and why, each as (what, reason).
    val problems = buildList {
        if (error != null) add("Safety check didn't run" to error)
        if (incomplete) add("Some networks didn't answer" to unanswered.joinToString(", "))
        failures.forEach { add(it.title to it.detail) }
    }
    val busy = loading && safety == null && !notActivated && !partial && !danger
    val expandable = safety != null && shown.isNotEmpty()
    Notice(
        tone, title, subtitle ?: "Checking…".takeIf { busy && savedWallet != null }, icon,
        // The not-activated caution shows straight away; it doesn't wait for the safety check.
        busy = busy,
        onClick = if (expandable) ({ open = !open }) else null,
        onClickLabel = tr(if (open) "Less" else "Details"),
    ) {
        val ink = LocalContentColor.current
        val soft = if (danger) ink else Muted
        // Anything to worry about is always listed; the passed checks wait under Details.
        // What the banner itself already says isn't repeated under it.
        val said = if (twin == null) badCheck else null
        shown.filter { it !== said && it.title != title && subtitle?.contains(it.detail) != true && (open || it.level == Level.BAD || it.level == Level.WARN) }.forEach { c ->
            Row(Modifier.padding(top = 12.dp)) {
                BatIcon(levelIcon(c.level), size = 20.dp, tint = if (danger) ink else levelColor(c.level),
                    modifier = Modifier.padding(horizontal = if (danger) Space.xs else 2.dp)) // in line with the icon above
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.title, style = MaterialTheme.typography.titleSmall)
                    if (open) Text(c.detail, style = MaterialTheme.typography.bodySmall, color = soft)
                }
            }
        }
        if (open && shown.isNotEmpty()) Text("A clean result isn't a guarantee. Only send to people you trust.",
            style = MaterialTheme.typography.bodySmall, color = soft, modifier = Modifier.padding(top = 12.dp))
        if (problems.isNotEmpty()) SafetyProblems(problems, retrying, onRetry)
        if (expandable) Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) "Less" else "Details", style = MaterialTheme.typography.titleSmall,
                color = if (danger) ink else MaterialTheme.colorScheme.primary)
            BatIcon(R.drawable.ic_chevron_down, size = 18.dp, tint = if (danger) ink else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = Space.xs).rotate(if (open) 180f else 0f))
        }
    }
}

/** What the safety check couldn't do and why, with a Retry button (or "Checking again…" while it runs). */
@Composable
private fun SafetyProblems(problems: List<Pair<String, String>>, retrying: Boolean, onRetry: (() -> Unit)?) {
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        val ink = LocalContentColor.current
        problems.forEach { (what, why) ->
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text(what, style = MaterialTheme.typography.titleSmall)
                Text(why, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = 0.8f))
            }
        }
        if (onRetry != null) {
            Row(Modifier.heightIn(min = TapSize), verticalAlignment = Alignment.CenterVertically) {
                if (retrying) {
                    BatSpinner(size = 16.dp, color = ink)
                    Spacer(Modifier.width(Space.s))
                    Text("Checking again…", style = MaterialTheme.typography.bodyMedium)
                } else {
                    OutlinedButton(onClick = onRetry, colors = ButtonDefaults.outlinedButtonColors(contentColor = ink)) {
                        BatIcon(R.drawable.ic_refresh_cw, size = 16.dp)
                        Spacer(Modifier.width(Space.s))
                        Text("Retry")
                    }
                }
            }
        }
    }
}

/** Title of the activity check's "never used" caution; that caution keeps the plain "New or unused address" headline. */
private const val NO_ACTIVITY_TITLE = "No stablecoin transfers found"

internal fun levelIcon(level: Level) = when (level) {
    Level.GOOD -> R.drawable.ic_check
    Level.INFO -> R.drawable.ic_info
    Level.WARN -> R.drawable.ic_triangle_alert
    Level.BAD -> R.drawable.ic_octagon_x
}

/** One colour per check level: green clean, amber caution, red danger, grey for plain information. */
@Composable
internal fun levelColor(level: Level): Color = when (level) {
    Level.GOOD -> InGreen
    Level.WARN -> Caution
    Level.BAD -> MaterialTheme.colorScheme.error
    Level.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
}

// ===================== History =====================

/**
 * Recent transfers of one address, newest first, per network, with totals in and out.
 * Tap a transfer for its details; tap the other address there to follow the money.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    address: String,
    name: String?,
    preloaded: List<History>?,
    networks: Set<String>?,
    names: Map<String, String>,
    seen: List<Seen>,
    onClose: () -> Unit,
    onOpenAddress: (address: String, network: String) -> Unit,
    onSaveContact: (address: String, network: String, name: String) -> Unit,
    /** Last known balances of this address per network (shown at the top of each network's list). */
    balances: List<ChainResult> = emptyList(),
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Shown at once: what Home just loaded, or the last history saved for this address. A fresh copy loads behind it.
    var data by remember { mutableStateOf(preloaded ?: HistoryCache.load(address)) }
    var loading by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(if (preloaded == null) 1 else 0) }
    var limit by remember { mutableIntStateOf(25) }
    var selected by remember { mutableStateOf<Pair<String, Transfer>?>(null) }
    val scope = rememberCoroutineScope()
    // Networks being asked again after their history failed to load.
    var retrying by remember { mutableStateOf(setOf<String>()) }

    /**
     * One network failed to load: ask just that one again (the others stay as they are). An address with a single
     * network, or one pinned to a network, reloads the whole list instead.
     */
    fun retry(network: String) {
        val nets = networks
        if (nets == null || nets.size <= 1 || netOf(address) != null || network !in nets) { reload++; return }
        if (network in retrying) return
        retrying = retrying + network
        // A pull-down or Load more started after this one supersedes it: its result is then dropped, not mixed in.
        val startedAt = reload to limit
        scope.launch {
            try {
                val fresh = try {
                    history(address, setOf(network), limit)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (fresh.isNotEmpty() && (reload to limit) == startedAt) {
                    val order = nets.toList()
                    val kept = fresh.map { n2 ->
                        val old = data?.firstOrNull { it.network == n2.network }
                        if (n2.error != null && old != null && old.items.isNotEmpty()) old.copy(error = n2.error) else n2
                    }
                    data = (data.orEmpty().filter { it.network != network } + kept)
                        .sortedBy { order.indexOf(it.network).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                    data?.let { HistoryCache.save(address, it) }
                }
            } finally {
                retrying = retrying - network
            }
        }
    }

    LaunchedEffect(reload) {
        if (reload == 0) { preloaded?.let { HistoryCache.save(address, it) }; return@LaunchedEffect }
        loading = true
        try {
            val nets = networks
            if (nets != null && nets.size > 1 && netOf(address) == null) {
                // Several networks: each one appears as soon as it has loaded, instead of all waiting for the slowest.
                val order = nets.toList()
                val fresh = java.util.concurrent.ConcurrentHashMap<String, History>()
                kotlinx.coroutines.coroutineScope {
                    order.forEach { n ->
                        launch {
                            val h = try {
                                history(address, setOf(n), limit)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                            // A network that failed keeps the transfers already shown, with the error (and Retry) on top.
                            h.forEach { n2 ->
                                fresh[n2.network] = keepShown(n2, data)
                            }
                            // Fresh networks replace their old copy; the rest stay until theirs arrive.
                            data = (data.orEmpty().filter { it.network !in fresh.keys } + fresh.values)
                                .sortedBy { order.indexOf(it.network).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                        }
                    }
                }
            } else {
                data = history(address, networks, limit).map { keepShown(it, data) }
            }
            data?.let { HistoryCache.save(address, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            loading = false
        }
    }

    // Kept here, above the transaction page, so Back from a transaction returns to the same place in the list.
    val listState = rememberLazyListState()
    selected?.let { (network, t) ->
        TransactionScreen(
            network, t, names,
            onBack = { selected = null },
            onOpenAddress = { a -> onOpenAddress(a, network) },
            onSaveContact = { a, n -> onSaveContact(a, network, n) },
        )
        return
    }
    BackHandler(onBack = onClose)

    Scaffold { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
        val side = pageSide(maxWidth)
        Column(Modifier.fillMaxSize()) {
            BackRow("Back", onClose, Modifier.padding(horizontal = side)) {
                val loaded = data
                if (loaded != null && loaded.any { it.items.isNotEmpty() }) {
                    IconAction(R.drawable.ic_download, "Export history", { shareHistoryCsv(context, name, address, loaded) }, tint = MaterialTheme.colorScheme.primary)
                }
                explorerUrl(address)?.let { url ->
                    IconAction(R.drawable.ic_external_link, "Open in blockchain explorer", { openInBrowser(context, url) }, tint = MaterialTheme.colorScheme.primary)
                }
            }
            BatPullToRefresh(isRefreshing = loading, onRefresh = { reload++ }, modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(start = side, end = side, bottom = Space.l),
                ) {
                    item(key = "title") {
                        Text("History", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                        Text(listOfNotNull(name, short(rawAddress(address)), labelOf(address).takeIf { it != name }).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = Muted, translate = false)
                    }
                    val d = data
                    if (d == null) {
                        item {
                            Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(Space.m)) {
                                if (loading) {
                                    BatSpinner(size = 28.dp)
                                    Text("Loading transfers…", color = Muted)
                                } else {
                                    BatIcon(R.drawable.ic_triangle_alert, size = 28.dp, tint = Caution)
                                    Text("Couldn't load history.", color = Muted)
                                    SecondaryButton("Retry", { reload++ })
                                }
                            }
                        }
                    } else {
                        val shown = d.filter { it.items.isNotEmpty() || it.error != null || it.note != null }
                        val quiet = d.filter { it.items.isEmpty() && it.error == null && it.note == null }
                        if (shown.isEmpty()) {
                            item {
                                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(Space.m)) {
                                    BatIcon(R.drawable.ic_history, size = 28.dp, tint = Muted)
                                    Text("No transfers found.", color = Muted)
                                }
                            }
                        }
                        shown.forEach { h ->
                            item(key = "h:${h.network}") {
                                Column(Modifier.padding(top = Space.l, bottom = Space.s)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    NetworkIcon(h.network, 24.dp)
                                    Spacer(Modifier.width(Space.s))
                                    Text(h.network, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                                }
                                balances.firstOrNull { it.network == h.network && it.error == null }?.let { NetworkBalance(it) }
                                h.error?.let { err ->
                                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    // Ask this network again without pulling down the whole list.
                                    val again = h.network in retrying
                                    TextButton(onClick = { retry(h.network) }, enabled = !loading && !again,
                                        contentPadding = PaddingValues(0.dp)) {
                                        if (again) {
                                            BatSpinner(size = 14.dp)
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(if (again) "Loading…" else "Retry")
                                    }
                                }
                                h.note?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                }
                            }
                            itemsIndexed(h.items, key = { i, _ -> "${h.network}:$i" }) { i, t ->
                                TransferRow(t, h.network, names, panelShape(i, h.items.size), onClick = { selected = h.network to t })
                            }
                        }
                        if (shown.isNotEmpty() && quiet.isNotEmpty()) {
                            item {
                                Text(tr("No transfers on:") + " " + quiet.joinToString(", ") { it.network },
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = Space.m))
                            }
                        }
                    }
                    // More transfers: fetch a bigger batch (each source has its own maximum).
                    // Each source says whether a bigger page would add anything (a fixed-size one can't).
                    if (d != null && d.any { it.canLoadMore } && limit < 200) {
                        item(key = "more") {
                            TextButton(onClick = { limit += 50; reload++ }, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                                if (loading) {
                                    BatSpinner(size = 14.dp)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(if (loading) "Loading…" else "Load more")
                            }
                        }
                    }
                    // Payments the alerts caught that the blockchain list above doesn't already show (no doubles).
                    val unmatched = seen.filter { s -> !isCoinDust(s.amount, s.symbol) && d.orEmpty().none { h -> h.network == s.network && h.items.any { sameTransfer(it, s) } } }
                    if (unmatched.isNotEmpty()) {
                        item(key = "seen") {
                            Text("Detected by payment alerts", style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(top = Space.l, bottom = Space.s).semantics { heading() })
                        }
                        itemsIndexed(unmatched, key = { i, _ -> "s:$i" }) { i, s ->
                            SeenRow(s, panelShape(i, unmatched.size), onClick = {
                                val incoming = s.amount.signum() > 0
                                selected = s.network to Transfer(
                                    incoming, s.amount.abs(), if (incoming) s.from else s.to, s.time, null, s.hash, s.from, s.to, s.symbol,
                                )
                            })
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * Whether an alert's payment is this blockchain transfer: same transaction ID, or (older alerts without one) same
 * direction, coin and amount, noticed within an hour after it happened.
 */
private fun sameTransfer(t: Transfer, s: Seen): Boolean {
    if (s.hash != null && t.hash != null) return s.hash.equals(t.hash, ignoreCase = true)
    return t.incoming == (s.amount.signum() > 0) && t.symbol == s.symbol && t.amount.compareTo(s.amount.abs()) == 0 &&
        s.time - t.time in -5 * 60_000L..60 * 60_000L
}

/** The address's current balance on one network: value, then its stablecoins and coin. */
@Composable
private fun NetworkBalance(r: ChainResult) {
    // Plain text, not a second panel: the transfers below are the content.
    Row(Modifier.padding(top = Space.s)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Balance", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(hideable(money(r.usd)), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            Column(horizontalAlignment = Alignment.End) {
                if (r.usdt.signum() > 0 || (r.usdc.signum() == 0 && r.native.signum() == 0)) {
                    Text(hideable(fmt2(r.usdt)) + " USDT", style = MaterialTheme.typography.bodyMedium)
                }
                if (r.usdc.signum() > 0) {
                    Text(hideable(fmt2(r.usdc)) + " USDC", style = MaterialTheme.typography.bodyMedium)
                }
                if (r.native.signum() > 0) {
                    Text(hideable(fmt(r.native)) + " " + r.nativeSym, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}@Composable
private fun TransferRow(t: Transfer, network: String, names: Map<String, String>, shape: RoundedCornerShape, onClick: () -> Unit) {
    val other = t.counterparty
    val saved = other?.let { names.labelFor(it, network) }
    val twin = other?.takeIf { saved == null }?.let(::lookalikeOf)
    val exchange = exchangeFor(other, saved)
    Box(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = Space.m, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DirectionIcon(t.symbol, t.incoming)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // An exchange on the other side gets its badge, also when it's under your own name for it.
                    if (exchange != null) {
                        ExchangeBadge(exchange, 18.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        fromTo(t.incoming, saved ?: exchange ?: other?.let(::tiny) ?: "—"),
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                // Address poisoning: looks like one of yours but isn't.
                twin?.let {
                    Text(tr("Lookalike of") + " " + walletLabel(it) + " · " + tr("don't copy"),
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = OutRed)
                }
                Row {
                    Text(
                        listOfNotNull(
                            if (saved != null || exchange != null) other?.let(::tiny) else null,
                            if (t.time > 0) shortDate(t.time / 1000) else tr("Pending"),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            // In your chosen currency, like Home; the coin amount is on the transaction's page.
            Text(
                (if (t.incoming) "+" else "−") + hideable(transferValue(t.amount, t.symbol)),
                fontWeight = FontWeight.SemiBold, maxLines = if (t.symbol == FOREIGN_USDT) 3 else 1, softWrap = t.symbol == FOREIGN_USDT,
                color = if (t.incoming) InGreen else OutRed,
                modifier = amountWidth(t.symbol), textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
        }
    }
}

/** Very short address for list rows: TCLg…JJpx. */
private fun tiny(a: String) = rawAddress(a).let {
    val head = if (it.startsWith("0x") || it.startsWith("0:")) 6 else 4
    if (it.length > 12) it.take(head) + "…" + it.takeLast(4) else it
}

/** Full details of one transfer. Tap From/To to open that address and keep following the money. */
@Composable
internal fun TransactionScreen(
    network: String,
    t: Transfer,
    names: Map<String, String>,
    onBack: () -> Unit,
    onOpenAddress: (String) -> Unit,
    onSaveContact: (String, String) -> Unit,
    /** Looked up by transaction ID (not from one of your wallets): no "sent/received" side, shows its real status. */
    neutral: Boolean = false,
    status: String = "Confirmed",
) {
    val clipboard = LocalClipboardManager.current
    var naming by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)
    naming?.let { addr ->
        var contactName by remember(addr) { mutableStateOf("") }
        fun save() { onSaveContact(addr, contactName.trim()); naming = null }
        BatSheet("Save as contact", { naming = null }, primary = "Save", onPrimary = ::save, enabled = contactName.isNotBlank(),
            typed = contactName.isNotEmpty()) {
            androidx.compose.material3.OutlinedTextField(value = contactName, onValueChange = { contactName = it.take(MAX_NAME) },
                label = { Text("Name (e.g. Ali)") }, singleLine = true, keyboardOptions = NameKeys, modifier = Modifier.fillMaxWidth().autoFocus())
        }
    }
    @Composable
    fun Party(label: String, addr: String?) {
        if (addr.isNullOrBlank()) return
        val named = names.labelFor(addr, network)
        val tag = named ?: knownPlatform(addr)
        // Tap to open the address and keep following the money.
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = tr("Open this address")) { onOpenAddress(addr) }.padding(Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (tag != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        exchangeFor(addr, named)?.let {
                            ExchangeBadge(it, 18.dp)
                            Spacer(Modifier.width(Space.s))
                        }
                        Text(tag, style = MaterialTheme.typography.titleMedium, translate = false)
                    }
                    // Slightly tighter, so a 0x address fits on one line of most phones.
                    Text(addr, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = (-0.4).sp), translate = false)
                }
                Spacer(Modifier.width(Space.m))
                BatIcon(R.drawable.ic_chevron_right, size = 18.dp, tint = Muted)
            }
            if (tag == null) lookalikeOf(addr)?.let {
                Spacer(Modifier.height(Space.s))
                Notice(Tone.Danger, tr("Lookalike of") + " " + walletLabel(it), "Different address made to look like yours. Don't send money to it.")
            }
            if (names.labelFor(addr, null) == null) TextButton(onClick = { naming = addr }, contentPadding = PaddingValues(0.dp)) { Text("Save as contact") }
        }
    }
    Scaffold { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
        val side = pageSide(maxWidth)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = side, end = side, bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            item {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                BackRow("Back", onBack) {
                    t.txUrl?.let { url ->
                        IconAction(R.drawable.ic_external_link, "Open in blockchain explorer", { openInBrowser(ctx, url) }, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CoinIcon(t.symbol, 44.dp)
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(if (neutral) "Transfer" else if (t.incoming) "Received" else "Sent", style = MaterialTheme.typography.bodyMedium, color = Muted)
                        Text((if (neutral) "" else if (t.incoming) "+" else "−") + hideable(amountText(t.amount, t.symbol)) + " " + t.symbol,
                            style = MaterialTheme.typography.headlineMedium, translate = false,
                            color = if (neutral) MaterialTheme.colorScheme.onSurface else if (t.incoming) InGreen else OutRed)
                        // Coins: what it's worth in your currency (stablecoins already are).
                        if (!t.symbol.uppercase().startsWith("USD")) transferUsd(t.amount, t.symbol)?.let { v ->
                            Text("≈ " + hideable(money(v)), color = Muted, translate = false)
                        }
                    }
                }
            }
            item {
                val failed = status == "Failed"
                val waiting = t.time <= 0 || status == "Pending"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BatIcon(if (failed) R.drawable.ic_octagon_x else if (waiting) R.drawable.ic_history else R.drawable.ic_check,
                        tint = if (failed) OutRed else if (waiting) Muted else InGreen)
                    Spacer(Modifier.width(Space.s))
                    Text(if (t.time > 0) tr(status) + " · " + network + " · " + date(t.time / 1000) else tr(if (failed) status else "Pending") + " · " + network,
                        style = MaterialTheme.typography.bodyMedium, color = if (failed) OutRed else Muted, translate = false)
                }
            }
            if (!neutral && t.hash == null && t.from == null && t.to == null) {
                item {
                    // Still being matched to the blockchain: say so clearly, with a spinner, not as an error.
                    // After a day it won't be found any more (coin transfers can only be traced for minutes): say that.
                    val stale = t.time > 0 && System.currentTimeMillis() - t.time > detailsWindowMs(t.symbol)
                    Notice(
                        Tone.Neutral, if (stale) "Details not available" else "Finding the transaction details",
                        if (stale) "Payment alerts noticed this from a balance change, but the transaction couldn't be " +
                            "matched. Coin transfers (BNB, ETH, POL) can only be traced in the first minutes on free nodes."
                        else "Payment alerts noticed this from a balance change. Batwallet is matching it to the " +
                            "blockchain; the sender, receiver and transaction ID show up here once found.",
                        busy = !stale,
                    )
                }
            }
            if (!t.from.isNullOrBlank() || !t.to.isNullOrBlank()) item {
                Panel {
                    Party("From", t.from)
                    if (!t.from.isNullOrBlank() && !t.to.isNullOrBlank()) HorizontalDivider(Modifier.padding(horizontal = Space.m), color = MaterialTheme.colorScheme.outlineVariant)
                    Party("To", t.to)
                }
            }
            t.hash?.let { h ->
                item {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    Panel {
                        Row(Modifier.padding(start = Space.m, top = Space.s, bottom = Space.s, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Transaction ID", style = MaterialTheme.typography.bodySmall, color = Muted)
                                SelectionContainer {
                                    Text(h, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), translate = false)
                                }
                            }
                            IconAction(R.drawable.ic_copy, "Copy", {
                                clipboard.setText(AnnotatedString(h))
                                android.widget.Toast.makeText(ctx, tr("Copied"), android.widget.Toast.LENGTH_SHORT).show()
                            }, tint = Muted)
                        }
                    }
                }
                // Your own note on this payment ("rent for May", "Ali, 2 of 3"), kept with the transaction ID.
                item {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val store = remember { Store(ctx) }
                    var note by rememberSaveable(h) { mutableStateOf(store.txNote(h)) }
                    // Saved by itself: a moment after you stop typing, and when you leave the page.
                    LaunchedEffect(h, note) {
                        if (note.trim() == store.txNote(h)) return@LaunchedEffect
                        kotlinx.coroutines.delay(600)
                        store.setTxNote(h, note)
                    }
                    DisposableEffect(h) { onDispose { if (note.trim() != store.txNote(h)) store.setTxNote(h, note) } }
                    androidx.compose.material3.OutlinedTextField(
                        value = note, onValueChange = { note = it.take(MAX_NOTE) }, modifier = Modifier.fillMaxWidth(), shape = Radius.m, label = { Text("Note") },
                        placeholder = { Text("e.g. rent for May") }, maxLines = 4,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun SeenRow(s: Seen, shape: RoundedCornerShape, onClick: () -> Unit) {
    val incoming = s.amount.signum() > 0
    Box(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = Space.m, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DirectionIcon(s.symbol, incoming)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (incoming) "Received" else "Sent", fontWeight = FontWeight.SemiBold)
                Text("${s.network} · ${shortDate(s.time / 1000)}" + (if (s.hash == null && System.currentTimeMillis() - s.time < detailsWindowMs(s.symbol)) " · " + tr("finding details…") else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text((if (incoming) "+" else "−") + hideable(transferValue(s.amount.abs(), s.symbol)),
                fontWeight = FontWeight.SemiBold, color = if (incoming) InGreen else OutRed)
        }
    }
}

/** Opens a block-explorer page in the phone's browser. */
fun openInBrowser(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
/** Coin logo with a small green ↓ (received) or red ↑ (sent) badge on its corner. */
@Composable
fun DirectionIcon(symbol: String, incoming: Boolean) {
    // The arrow is drawn (not a text character), so it sits exactly in the middle of its badge.
    val ring = MaterialTheme.colorScheme.surfaceContainer
    val way = if (incoming) InGreen else OutRed
    val arrow = if (LocalPalette.current.isLight) Color.White else Color(0xFF111113)
    Box(Modifier.size(38.dp)) {
        Box(Modifier.align(Alignment.TopStart)) { CoinIcon(symbol, 34.dp) }
        androidx.compose.foundation.Canvas(Modifier.align(Alignment.BottomEnd).size(18.dp)) {
            val r = size.minDimension / 2
            drawCircle(ring, r) // thin ring separates the badge from the coin
            drawCircle(way, r - 1.5.dp.toPx())
            val c = center
            val half = r * 0.42f
            val arm = r * 0.34f
            val w = 1.6.dp.toPx()
            val tip = if (incoming) c.y + half else c.y - half
            val tail = if (incoming) c.y - half else c.y + half
            val back = if (incoming) -arm else arm
            val cap = androidx.compose.ui.graphics.StrokeCap.Round
            drawLine(arrow, androidx.compose.ui.geometry.Offset(c.x, tail), androidx.compose.ui.geometry.Offset(c.x, tip), w, cap)
            drawLine(arrow, androidx.compose.ui.geometry.Offset(c.x, tip), androidx.compose.ui.geometry.Offset(c.x - arm, tip + back), w, cap)
            drawLine(arrow, androidx.compose.ui.geometry.Offset(c.x, tip), androidx.compose.ui.geometry.Offset(c.x + arm, tip + back), w, cap)
        }
    }
}