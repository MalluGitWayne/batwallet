package com.example.walletlookup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.math.BigDecimal
import kotlinx.coroutines.flow.collectLatest

// The Wallets tab: saved wallets and contacts in folders, with search, sorting and dragging.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WalletsTab(
    /** 0 = Wallets, 1 = Contacts (each is its own page of the main swipe row). */
    subPage: Int,
    /** True while this page is the one on screen (only then may its selection take Back). */
    isCurrent: Boolean,
    onSubPage: (Int) -> Unit,
    /**
     * How far this page is part-way towards the other of Wallets / Contacts (0 = settled, ±1 = fully the other).
     * The header is held in place by that much and cross-fades, so swiping between the two looks like switching tabs.
     */
    headerShift: () -> Float = { 0f },
    saved: List<SavedAddress>,
    cache: Map<String, Cached>,
    syncing: Set<String>,
    failed: Set<String>,
    onRefreshAll: () -> Unit,
    onPick: (SavedAddress) -> Unit,
    onHistory: (SavedAddress) -> Unit,
    onReceive: (SavedAddress) -> Unit,
    onSave: (SavedAddress) -> Unit,
    sort: WalletSort,
    onSort: (WalletSort) -> Unit,
    onPin: (SavedAddress) -> Unit,
    onSwap: (String, String) -> Unit,
    onDelete: (SavedAddress) -> Unit,
    groupOrder: List<String>,
    onSwapGroups: (String, String, List<String>) -> Unit,
    onAdoptOrder: (addresses: List<String>, folders: List<String>) -> Unit,
    hideSmall: Boolean,
    onHideSmall: (Boolean) -> Unit,
    onRenameGroup: (String, String) -> Unit,
    onEdit: (old: SavedAddress, new: SavedAddress) -> Unit,
    collapsedInit: Set<String>,
    onCollapsedChange: (Set<String>) -> Unit,
    onToggleHidden: () -> Unit,
    onArchive: (addresses: List<String>, archive: Boolean) -> Unit,
    onBulkFolder: (addresses: List<String>, folder: String) -> Unit,
    onBulkDelete: (addresses: List<String>) -> Unit,
    /** False until the app was unlocked: a form reopened by Android mustn't open above the lock screen. */
    mayOpen: Boolean = true,
    /** Home's "Add wallet" was tapped: open the form, then say so. */
    openAdd: Boolean = false,
    onOpenAddHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    // The address a new wallet starts with (null: not adding one).
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    /** Opens the form with the address you just copied already in it. */
    fun add() { adding = addressToAdd(clipboard.getText()?.text.orEmpty(), saved) }
    LaunchedEffect(openAdd) { if (openAdd) { add(); onOpenAddHandled() } }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SavedAddress?>(null) }
    var collapsed by remember { mutableStateOf(collapsedInit) }
    val showContacts = subPage == 1
    var renaming by remember { mutableStateOf<String?>(null) }
    // Drag handles only show in "Edit order" mode (from the ⋯ menu), so normal rows stay clean.
    var moreMenu by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    // "Select" in the … menu (or a row's), then tap rows to pick several and move, archive or delete them together.
    var selected by remember { mutableStateOf(setOf<String>()) }
    var movingSelected by remember { mutableStateOf(false) }
    var deletingSelected by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val selecting = picking || selected.isNotEmpty()
    fun endSelection() { selected = emptySet(); picking = false }
    // Only while this page is on screen: a selection left on the page next to it mustn't swallow Back.
    BackHandler(enabled = selecting && isCurrent) { endSelection() }
    val mine = saved.filter { !it.contact && !it.archived }
    val groups = mine.map { it.group }.filter { it.isNotBlank() }.distinct().sorted()
    val archivedCount = saved.count { it.archived }
    fun usd(list: List<SavedAddress>) =
        worthOf(list.filter { !it.onExchange }) { cache[it] }.usd
    /** Pinned first (in their own order), then the rest by the chosen sort. */
    fun ordered(list: List<SavedAddress>): List<SavedAddress> {
        val sorted = when (sort) {
            WalletSort.CUSTOM -> list
            WalletSort.VALUE -> list.sortedByDescending { cache[it.address]?.totals?.usd ?: BigDecimal.ZERO }
            WalletSort.NAME -> list.sortedBy { it.name.lowercase() }
        }
        return sorted.filter { it.pinned } + sorted.filter { !it.pinned }
    }

    /** What one page (Wallets or Contacts) shows: its rows, folders in order, and rows per folder. */
    class Page(val shown: List<SavedAddress>, val orderedNames: List<String>, val sections: Map<String, List<SavedAddress>>, val searchable: Boolean)
    fun page(contacts: Boolean): Page {
        val tabList = saved.filter { it.contact == contacts && (showArchived || !it.archived) }
        // Search (shown once a list has 10 or more): matches name, folder, network or address.
        val searchable = tabList.size >= 10
        val q = if (searchable) query.trim() else ""
        val shown = tabList
            // Wallets worth under $1 can be hidden (ones not loaded yet stay visible), never contacts or exchange
            // accounts: their balance says nothing about them.
            .filter { w -> !hideSmall || w.contact || w.onExchange || !isSmall(cache[w.address]) }
            .filter { w ->
                q.isEmpty() || w.name.contains(q, true) || w.group.contains(q, true) ||
                    labelOf(w.address).contains(q, true) || rawAddress(w.address).contains(q, true)
            }
        // Folders: your own order (drag the handle), or by value / name when a sort is chosen. "No folder" stays last.
        val grouped = shown.groupBy { it.group }
        val named = grouped.keys.filter { it.isNotBlank() }
        val orderedNames = when (sort) {
            WalletSort.VALUE -> named.sortedByDescending { g -> usd(grouped[g].orEmpty()) }
            WalletSort.NAME -> named.sortedBy { it.lowercase() }
            WalletSort.CUSTOM -> named.sortedWith(compareBy<String> { g -> groupOrder.indexOf(g).let { if (it < 0) Int.MAX_VALUE else it } }.thenBy { it.lowercase() })
        }
        return Page(shown, orderedNames, (orderedNames + grouped.keys.filter { it.isBlank() }).associateWith { grouped.getValue(it) }, searchable)
    }
    // Grouped and sorted once per change of what goes in, not on every frame (a drag redraws many times a second).
    val pages = remember(saved, cache, sort, query, showArchived, hideSmall, groupOrder) { listOf(page(false), page(true)) }
    val current = pages[subPage]
    // Everything on this page, also what a search or "Hide balances under $1" leaves out of the list.
    val pageTotal = remember(saved, cache, showContacts) { usd(saved.filter { it.contact == showContacts && !it.archived }) }

    /**
     * Dragging while sorted by value or name first makes what's on screen your own order, then moves from there.
     * Both pages' order is kept: dragging a contact must not reshuffle the wallets (or their folders).
     */
    fun adoptShownOrder() {
        if (sort == WalletSort.CUSTOM) return
        onAdoptOrder(pages.flatMap { pg -> pg.sections.values.flatMap { ordered(it) }.map { it.address } },
            pages.flatMap { it.orderedNames }.distinct())
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
    val side = pageSide(maxWidth)
    Column(Modifier.fillMaxSize()) {
        // Header: balance (tap to hide / show), add and more, then the Wallets / Contacts switch. Refresh is pull-down.
        Column(
            Modifier.graphicsLayer {
                val o = headerShift()
                // Once faded out it goes back to its own page: left here, invisible, it would take the taps meant for the other one.
                translationX = if (kotlin.math.abs(o) < 0.5f) o * size.width else 0f
                alpha = (1f - 2f * kotlin.math.abs(o)).coerceAtLeast(0f) // one fades out before the other fades in
            }.fillMaxWidth().padding(start = side, end = side, top = Space.m)
        ) {
            if (selecting) {
                val picked = saved.filter { it.address in selected }
                val allArchived = picked.isNotEmpty() && picked.all { it.archived }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 60.dp)) {
                    IconAction(R.drawable.ic_x, "Cancel", ::endSelection)
                    Text("${selected.size} " + tr("selected"), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = Space.xs), translate = false)
                    if (picked.none { it.contact }) IconAction(R.drawable.ic_folder_input, "Move to folder", { movingSelected = true }, enabled = picked.isNotEmpty())
                    IconAction(R.drawable.ic_archive, if (allArchived) "Unarchive" else "Archive", {
                        onArchive(selected.toList(), !allArchived); endSelection()
                    }, enabled = picked.isNotEmpty())
                    IconAction(R.drawable.ic_trash_2, "Delete", { deletingSelected = true }, tint = MaterialTheme.colorScheme.error, enabled = picked.isNotEmpty())
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clip(Radius.s)
                        .clickable(role = Role.Button, onClickLabel = tr("Hide or show amounts"), onClick = onToggleHidden)) {
                        Text(if (showContacts) "Contacts" else "Total", style = MaterialTheme.typography.bodyMedium, color = Muted)
                        Text(hideable(money(pageTotal)), style = MaterialTheme.typography.headlineMedium, translate = false)
                    }
                    IconAction(R.drawable.ic_plus, if (showContacts) "Add contact" else "Add wallet", ::add, tint = MaterialTheme.colorScheme.primary)
                    Box {
                        IconAction(R.drawable.ic_ellipsis, "More", { moreMenu = true })
                        BatMenu(moreMenu, { moreMenu = false }) {
                            WalletSort.entries.forEach { s ->
                                MenuItem(tr("Sort") + ": " + tr(s.label), checked = s == sort) { moreMenu = false; onSort(s) }
                            }
                            HorizontalDivider(Modifier.padding(vertical = Space.xs))
                            MenuItem("Hide balances under $1", checked = hideSmall) { moreMenu = false; onHideSmall(!hideSmall) }
                            if (archivedCount > 0) MenuItem(tr("Show archived") + " ($archivedCount)", checked = showArchived) {
                                moreMenu = false; showArchived = !showArchived
                            }
                            if (current.shown.isNotEmpty()) {
                                HorizontalDivider(Modifier.padding(vertical = Space.xs))
                                MenuItem("Select several", R.drawable.ic_square_check) { moreMenu = false; picking = true }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.s))
            Segmented(listOf(tr("Wallets"), tr("Contacts")), subPage) { onSubPage(it) }
            // While wallets update, the same gold light as under Home's total. Its place is always kept, so the list never moves.
            val sweepAlpha by animateFloatAsState(if (syncing.isNotEmpty()) 1f else 0f, tween(400), label = "sweep")
            Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(2.dp)) {
                if (sweepAlpha > 0f) BatSweep(Modifier.fillMaxSize().alpha(sweepAlpha), color = MaterialTheme.colorScheme.primary)
            }
            if (current.searchable && !selecting) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search") },
                    leadingIcon = { BatIcon(R.drawable.ic_search, tint = Muted) },
                    trailingIcon = if (query.isEmpty()) null else ({ IconAction(R.drawable.ic_x, "Clear", { query = "" }, tint = Muted) }),
                    shape = Radius.m,
                    modifier = Modifier.fillMaxWidth().padding(top = Space.s),
                )
            }
        }

        // The light under the tabs is the updating sign, so the pull's dots only fill while pulling.
        BatPullToRefresh(isRefreshing = syncing.isNotEmpty(), onRefresh = onRefreshAll, modifier = Modifier.fillMaxSize(), ownStatus = true) {
            run {
                val p = subPage
                val pg = pages[p]
                // The search that actually filters the list (a leftover one, with the search box hidden, doesn't).
                val activeQuery = if (pg.searchable) query.trim() else ""
                val listState = rememberLazyListState()
                val drag = remember(listState) { Reorder(listState) }
                // While a row is held at the top or bottom edge, keep scrolling so it can go anywhere in the list.
                LaunchedEffect(drag) {
                    snapshotFlow { drag.key != null }.collectLatest { held ->
                        while (held) {
                            withFrameNanos { }
                            if (drag.edge != 0) {
                                listState.dispatchRawDelta(drag.edge * 14f) // the row stays under the finger by itself
                                drag.moved()
                            }
                        }
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = side, end = side, top = Space.s, bottom = Space.l),
                ) {
                    if (pg.shown.isEmpty()) {
                        item {
                            // Nothing saved, or only nothing to show: a search or "Hide balances under $1" can empty the list too.
                            val none = saved.none { it.contact == (p == 1) && !it.archived }
                            Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                BatIcon(if (none) R.drawable.ic_wallet else R.drawable.ic_search, size = 32.dp, tint = Muted)
                                Spacer(Modifier.height(Space.m))
                                Text(
                                    if (activeQuery.isNotEmpty()) "Nothing found." else if (!none) "Balances under $1 are hidden."
                                    else if (p == 1) "No contacts yet." else "No saved wallets yet.",
                                    style = MaterialTheme.typography.bodyMedium, color = Muted,
                                )
                                if (none) PrimaryButton(if (p == 1) "Add contact" else "Add wallet", ::add,
                                    Modifier.padding(top = Space.m), icon = R.drawable.ic_plus)
                            }
                        }
                    }
                    pg.sections.forEach { (group, wallets) ->
                        // While a folder is being dragged every folder shows just its name (back as before on release).
                        val isCollapsed = group in collapsed || drag.draggingFolder
                        val showHeader = pg.sections.size > 1 || group.isNotBlank()
                        if (showHeader) {
                            item(key = "group:$group") {
                                var folderMenu by remember { mutableStateOf(false) }
                                // Named folders move (not while searching or selecting); "Other" always stays last.
                                val canDragFolder = !selecting && activeQuery.isEmpty() && pg.orderedNames.size > 1 && group in pg.orderedNames
                                val swapFolder: (String, String) -> Unit = { a, b ->
                                    adoptShownOrder()
                                    onSwapGroups(a.removePrefix("group:"), b.removePrefix("group:"), pg.orderedNames)
                                }
                                Row(
                                    (if (drag.key == "group:$group") Modifier.dragged(drag, "group:$group") else Modifier.animateItem()).fillMaxWidth()
                                        .combinedClickable(
                                            onClick = {
                                                collapsed = if (isCollapsed) collapsed - group else collapsed + group
                                                onCollapsedChange(collapsed)
                                            },
                                            // Hold to drag the folder; hold without moving opens its menu.
                                            onLongClickLabel = tr("More"),
                                            onLongClick = { if (!canDragFolder && group.isNotBlank()) folderMenu = true },
                                        )
                                        .then(if (canDragFolder) Modifier.reorderable(drag, "group:$group", pg.orderedNames.map { "group:$it" }, swapFolder) {
                                            folderMenu = true
                                        } else Modifier)
                                        .heightIn(min = TapSize).padding(horizontal = Space.xs),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val turn by animateFloatAsState(if (isCollapsed) -90f else 0f, tween(200), label = "turn")
                                    BatIcon(R.drawable.ic_chevron_down, size = 18.dp, tint = Muted, modifier = Modifier.rotate(turn))
                                    Spacer(Modifier.width(Space.s))
                                    // A dot in the folder's colour: the exchange's or wallet app's brand colour, else its own.
                                    Box(Modifier.size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(folderColor(group)))
                                    Spacer(Modifier.width(8.dp))
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        group.ifBlank { tr("Other") },
                                        translate = false,
                                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (group.isNotBlank()) {
                                        Box {
                                            // Next to the name, so the amounts stay in one line down the page.
                                            if (!selecting) IconAction(R.drawable.ic_ellipsis, "Folder options", { folderMenu = true }, tint = Muted)
                                            BatMenu(folderMenu, { folderMenu = false }) {
                                                MenuItem("Rename folder", R.drawable.ic_pencil) { folderMenu = false; renaming = group }
                                                // Archive (or bring back) every wallet in this folder at once.
                                                val allArchived = wallets.all { it.archived }
                                                MenuItem(if (allArchived) "Unarchive folder" else "Archive folder", R.drawable.ic_archive) {
                                                    folderMenu = false; onArchive(wallets.map { it.address }, !allArchived)
                                                }
                                            }
                                        }
                                    }
                                    }
                                    Text(if (wallets.isNotEmpty() && wallets.all { it.onExchange }) "Exchange" else hideable(money(usd(wallets.filter { !it.archived }))), style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (!isCollapsed) {
                            val inOrder = ordered(wallets)
                            itemsIndexed(inOrder, key = { _, w -> w.address }) { i, item ->
                                val c = cache[item.address]
                                val peers = inOrder.filter { it.pinned == item.pinned }.map { it.address }
                                fun toggle() { selected = if (item.address in selected) selected - item.address else selected + item.address }
                                val swapRow: (String, String) -> Unit = { a, b -> adoptShownOrder(); onSwap(a, b) }
                                val canDrag = !selecting && activeQuery.isEmpty() && peers.size > 1
                                WalletRow(
                                    if (drag.key == item.address) Modifier.dragged(drag, item.address) else Modifier.animateItem(),
                                    // A folder's rows together look like one panel; the held one is a panel of its own.
                                    if (drag.key == item.address) Radius.l else panelShape(i, inOrder.size),
                                    item, c,
                                    syncing = item.address in syncing,
                                    failed = item.address in failed,
                                    onPick = onPick,
                                    onHistory = onHistory,
                                    onReceive = onReceive,
                                    onShare = { shareWallet(context, it.name, it.address) },
                                    onEdit = { editing = it.address },
                                    onDelete = { deleting = it },
                                    onPin = onPin,
                                    holdDrag = if (canDrag) { onHold -> Modifier.reorderable(drag, item.address, peers, swapRow, onHold) } else null,
                                    selectMode = selecting,
                                    isSelected = item.address in selected,
                                    onToggleSelect = ::toggle,
                                    onArchive = { onArchive(listOf(item.address), !item.archived) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    }

    if (movingSelected) {
        var folder by remember { mutableStateOf("") }
        BatSheet("Move to folder", { movingSelected = false }, typed = folder.isNotBlank(),
            primary = if (folder.isBlank()) "Move out of folder" else "Move",
            onPrimary = { onBulkFolder(selected.toList(), folder.trim()); endSelection(); movingSelected = false },
        ) {
            OutlinedTextField(value = folder, onValueChange = { folder = it.take(MAX_FOLDER) }, singleLine = true, label = { Text("Folder name") },
                keyboardOptions = NameKeys, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                (groups + listOf("Binance", "Bybit", "OKX", "Trust Wallet")).distinct().forEach { g ->
                    FilterChip(selected = folder == g, onClick = { folder = if (folder == g) "" else g }, label = { Text(g, translate = false) })
                }
            }
        }
    }
    if (deletingSelected) ConfirmDelete(tr("Delete") + " ${selected.size}?", "This only removes them from this app.", { deletingSelected = false }) {
        onBulkDelete(selected.toList()); endSelection(); deletingSelected = false
    }

    if (mayOpen) adding?.let { start ->
        WalletDialog(if (showContacts) "Add contact" else "Add wallet", SavedAddress("", start, contact = showContacts),
            addressEditable = true, groups = groups, existing = saved,
            onDismiss = { adding = null }) { onSave(it); adding = null }
    }
    if (mayOpen) saved.firstOrNull { it.address == editing }?.let { item ->
        WalletDialog(if (item.contact) "Edit contact" else "Edit wallet", item, addressEditable = false, groups = groups, existing = saved,
            onDismiss = { editing = null }) { onEdit(item, it); editing = null }
    }
    renaming?.let { old ->
        var text by remember(old) { mutableStateOf(old) }
        BatSheet("Rename folder", { renaming = null }, typed = text != old, primary = "Save",
            enabled = text.isNotBlank() && text.trim() != old,
            onPrimary = {
                val new = text.trim()
                onRenameGroup(old, new)
                // A folded folder stays folded under its new name.
                collapsed = collapsed.map { if (it == old) new else it }.toSet()
                renaming = null
            },
        ) {
            OutlinedTextField(value = text, onValueChange = { text = it.take(MAX_FOLDER) }, singleLine = true, label = { Text("Folder name") },
                keyboardOptions = NameKeys, modifier = Modifier.fillMaxWidth().autoFocus())
        }
    }
    deleting?.let { item ->
        ConfirmDelete(tr("Delete \"%s\"?").replace("%s", item.name), "This only removes it from this app.", { deleting = null }) { onDelete(item); deleting = null }
    }
}

/** One saved wallet: name, network and value. Tap to open; long-press for more. */
@Composable
private fun WalletRow(
    modifier: Modifier,
    shape: RoundedCornerShape,
    item: SavedAddress,
    cached: Cached?,
    syncing: Boolean,
    failed: Boolean,
    onPick: (SavedAddress) -> Unit,
    onHistory: (SavedAddress) -> Unit,
    onReceive: (SavedAddress) -> Unit,
    onShare: (SavedAddress) -> Unit,
    onEdit: (SavedAddress) -> Unit,
    onDelete: (SavedAddress) -> Unit,
    onPin: (SavedAddress) -> Unit,
    /** Hold-and-drag to reorder; given what a hold without moving should do (open the menu). */
    holdDrag: (@Composable (onHold: () -> Unit) -> Modifier)?,
    selectMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onArchive: () -> Unit = {},
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val dragging = holdDrag?.invoke { menu = true } ?: Modifier
    Row(
        modifier.fillMaxWidth().clip(shape)
            .background(if (isSelected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(
                onClick = { if (selectMode) onToggleSelect() else onPick(item) },
                // With hold-and-drag on, the drag gesture opens the menu itself when you hold without moving.
                onLongClickLabel = tr("More"),
                onLongClick = { if (selectMode) onToggleSelect() else if (holdDrag == null) menu = true },
            )
            .then(dragging)
            .heightIn(min = 64.dp).padding(vertical = 10.dp, horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectMode) {
            Box(
                Modifier.size(36.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    .background(if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) { if (isSelected) BatIcon(R.drawable.ic_check, tint = MaterialTheme.colorScheme.surface) }
        } else {
            NetworkIcon(labelOf(item.address), 36.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, translate = false, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (item.archived) tr("Archived") + " · " else "") + (if (item.pinned) tr("Pinned") + " · " else "") +
                    (if (item.muted) tr("Muted") + " · " else "") + labelOf(item.address),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            LastChecked(item, onlyOverdue = true)
        }
        Spacer(Modifier.width(Space.s))
        // What it holds in total; the wallet page breaks it down by coin. Contacts show theirs too.
        when {
            // An exchange's coins aren't yours: no balance here (the wallet page can still show it).
            item.onExchange -> Text("Exchange", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            cached != null -> {
                // A network that has never answered: this isn't everything.
                if (cached.results.any { it.error != null }) BatIcon(R.drawable.ic_triangle_alert, "Some networks didn't answer", Modifier.padding(end = Space.xs), size = 16.dp, tint = Caution)
                Text(hideable(money(cached.totals.usd)), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
            syncing -> BatSpinner(size = 16.dp)
            failed -> BatIcon(R.drawable.ic_triangle_alert, "Couldn't load", tint = Caution)
            else -> Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box {
            BatMenu(menu, { menu = false }) {
                MenuItem("Copy address", R.drawable.ic_copy) { menu = false; copyAddress(context, item.address) }
                MenuItem(if (item.pinned) "Unpin" else "Pin to top", if (item.pinned) R.drawable.ic_pin_off else R.drawable.ic_pin) { menu = false; onPin(item) }
                MenuItem("History", R.drawable.ic_history) { menu = false; onHistory(item) }
                MenuItem("Show QR", R.drawable.ic_qr_code) { menu = false; onReceive(item) }
                MenuItem("Share", R.drawable.ic_share_2) { menu = false; onShare(item) }
                MenuItem("Edit", R.drawable.ic_pencil) { menu = false; onEdit(item) }
                MenuItem("Select", R.drawable.ic_square_check) { menu = false; onToggleSelect() }
                MenuItem(if (item.archived) "Unarchive" else "Archive", R.drawable.ic_archive) { menu = false; onArchive() }
                MenuItem("Delete", R.drawable.ic_trash_2, danger = true) { menu = false; onDelete(item) }
            }
        }
    }
}

/** Drag-to-reorder state for the Wallets list: which row is held and how far it has moved. */
private class Reorder(val list: LazyListState) {
    var key by mutableStateOf<String?>(null)
    /** Where the held row's top should be on screen: follows the finger, whatever the list does underneath. */
    var top by mutableFloatStateOf(0f)
    /** -1, 0 or 1: the held row is at the top edge, in the middle, or at the bottom edge (auto-scroll). */
    var edge = 0
    var peers: List<String> = emptyList()
    var onSwap: (String, String) -> Unit = { _, _ -> }
    // After a swap, wait for the list to redraw before the next one, so a quick drag can't swap straight back.
    private var settleFrom: Int? = null
    private var settleWait = 0

    /** True while a folder is held: the list then shows folder names only, so folders swap like a short list. */
    val draggingFolder: Boolean get() = key?.startsWith("group:") == true

    private fun row(k: String) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k }

    fun start(k: String) {
        key = k; edge = 0; settleFrom = null
        top = row(k)?.offset?.toFloat() ?: 0f
    }
    fun stop() { key = null; edge = 0; settleFrom = null }

    /** How far the held row is drawn from its place in the list, so it stays under the finger. */
    fun shift(k: String): Float = row(k)?.let { top - it.offset } ?: 0f

    /** The held row moved (finger or auto-scroll): note the edge, and swap with the row it now covers. */
    fun moved() {
        val k = key ?: return
        val info = list.layoutInfo
        val cur = row(k) ?: return
        settleFrom?.let { from ->
            if (cur.offset == from && settleWait++ < 10) return
            settleFrom = null
        }
        val margin = 48f
        edge = when {
            top < info.viewportStartOffset + margin -> -1
            top + cur.size > info.viewportEndOffset - margin -> 1
            else -> 0
        }
        val mid = top + cur.size / 2f
        val target = info.visibleItemsInfo.firstOrNull { it.key != k && it.key in peers && mid > it.offset && mid < it.offset + it.size }
            ?: return
        settleFrom = cur.offset
        settleWait = 0
        onSwap(k, target.key as String)
    }
}

/** The held row follows your finger and floats above the others. */
private fun Modifier.dragged(r: Reorder, key: String): Modifier =
    if (r.key == key) zIndex(1f).graphicsLayer { translationY = r.shift(key); shadowElevation = 12f } else this

/**
 * Hold (about half a second, with a little buzz) and drag to reorder among [peers]; a plain swipe still scrolls the list.
 * Holding without moving calls [onHold] instead (the row's usual menu).
 */
@Composable
private fun Modifier.reorderable(r: Reorder, key: String, peers: List<String>, onSwap: (String, String) -> Unit, onHold: () -> Unit): Modifier {
    val peersNow by rememberUpdatedState(peers)
    val swapNow by rememberUpdatedState(onSwap)
    val holdNow by rememberUpdatedState(onHold)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    return pointerInput(key) {
        var moved = 0f
        detectDragGesturesAfterLongPress(
            onDragStart = {
                moved = 0f
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                r.start(key)
            },
            onDragEnd = {
                r.stop()
                if (moved < viewConfiguration.touchSlop) holdNow()
            },
            onDragCancel = { r.stop() },
        ) { change, amount ->
            change.consume()
            moved += kotlin.math.abs(amount.x) + kotlin.math.abs(amount.y)
            r.peers = peersNow
            r.onSwap = swapNow
            r.top += amount.y
            r.moved()
        }
    }
}
