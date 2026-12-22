package com.example.walletlookup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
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
) {
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SavedAddress?>(null) }
    var deleting by remember { mutableStateOf<SavedAddress?>(null) }
    var collapsed by remember { mutableStateOf(collapsedInit) }
    val showContacts = subPage == 1
    var renaming by remember { mutableStateOf<String?>(null) }
    // Drag handles only show in "Edit order" mode (from the ⋯ menu), so normal rows stay clean.
    var moreMenu by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    // Long-press → Select, then tap rows to pick several and move, archive or delete them together.
    var selected by remember { mutableStateOf(setOf<String>()) }
    var movingSelected by remember { mutableStateOf(false) }
    var deletingSelected by remember { mutableStateOf(false) }
    val selecting = selected.isNotEmpty()
    // Only while this page is on screen: a selection left on the page next to it mustn't swallow Back.
    BackHandler(enabled = selecting && isCurrent) { selected = emptySet() }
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
            // Wallets worth under $1 can be hidden (ones not loaded yet stay visible).
            .filter { w -> !hideSmall || (cache[w.address]?.totals?.usd ?: return@filter true) >= BigDecimal.ONE }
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

    Column(Modifier.fillMaxSize()) {
        // Header: balance (tap to hide / show), + and ⋯, then the Wallets / Contacts tabs. Refresh is pull-down.
        Column(
            Modifier.graphicsLayer {
                val o = headerShift()
                translationX = o * size.width
                alpha = (1f - 2f * kotlin.math.abs(o)).coerceAtLeast(0f) // one fades out before the other fades in
            }.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp)
        ) {
            if (selecting) {
                val picked = saved.filter { it.address in selected }
                val allArchived = picked.isNotEmpty() && picked.all { it.archived }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(64.dp)) {
                    IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Filled.Close, contentDescription = "Cancel") }
                    Text("${selected.size} " + tr("selected"), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (picked.none { it.contact }) TextButton(onClick = { movingSelected = true }) { Text("Move") }
                    TextButton(onClick = { onArchive(selected.toList(), !allArchived); selected = emptySet() }) {
                        Text(if (allArchived) "Unarchive" else "Archive")
                    }
                    TextButton(onClick = { deletingSelected = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClick = onToggleHidden)) {
                        Text(if (showContacts) "Contacts" else "Total balance", style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                        Text(hideable(money(pageTotal)), style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold)
                    }
                    run {
                        IconButton(onClick = { adding = true }) {
                            Icon(Icons.Filled.Add, contentDescription = if (showContacts) "Add contact" else "Add wallet")
                        }
                        Box {
                            IconButton(onClick = { moreMenu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                            DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                                WalletSort.entries.forEach { s ->
                                    DropdownMenuItem(
                                        text = { Text((if (s == sort) "✓  " else "     ") + tr("Sort") + ": " + tr(s.label)) },
                                        onClick = { moreMenu = false; onSort(s) },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text((if (hideSmall) "✓  " else "     ") + tr("Hide balances under $1")) },
                                    onClick = { moreMenu = false; onHideSmall(!hideSmall) },
                                )
                                if (archivedCount > 0) DropdownMenuItem(
                                    text = { Text((if (showArchived) "✓  " else "     ") + tr("Show archived") + " ($archivedCount)") },
                                    onClick = { moreMenu = false; showArchived = !showArchived },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth()) {
                UnderlineTab("Wallets", subPage == 0, Modifier.weight(1f)) { onSubPage(0) }
                UnderlineTab("Contacts", subPage == 1, Modifier.weight(1f)) { onSubPage(1) }
            }
            // While wallets update, the same gold light as Home's total card sweeps along the line under the tabs.
            val sweepAlpha by animateFloatAsState(if (syncing.isNotEmpty()) 1f else 0f, tween(400), label = "sweep")
            // The box keeps the line's own 1dp height, so the 2dp light (centred on it) never moves the list below.
            Box(Modifier.fillMaxWidth().height(1.dp), contentAlignment = Alignment.Center) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                if (sweepAlpha > 0f) BatSweep(Modifier.fillMaxWidth().requiredHeight(2.dp).alpha(sweepAlpha), color = MaterialTheme.colorScheme.primary)
            }
            if (current.searchable && !selecting) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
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
                    contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 24.dp),
                ) {
                    if (pg.shown.isEmpty()) {
                        item {
                            Text(
                                if (p == 1) "No contacts yet." else "No saved wallets yet.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 24.dp),
                            )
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
                                        .padding(top = 18.dp, bottom = 6.dp, end = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(if (isCollapsed) "▸" else "▾", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(8.dp))
                                    // A dot in the folder's colour: the exchange's or wallet app's brand colour, else its own.
                                    Box(Modifier.size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(folderColor(group)))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        group.ifBlank { tr("Other") },
                                        translate = false,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(if (wallets.isNotEmpty() && wallets.all { it.onExchange }) "Exchange" else hideable(money(usd(wallets.filter { !it.archived }))), style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (group.isNotBlank()) {
                                        Box {
                                            DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                                                DropdownMenuItem(text = { Text("Rename folder") },
                                                    onClick = { folderMenu = false; renaming = group })
                                                // Archive (or bring back) every wallet in this folder at once.
                                                val allArchived = wallets.all { it.archived }
                                                DropdownMenuItem(
                                                    text = { Text(if (allArchived) "Unarchive folder" else "Archive folder") },
                                                    onClick = { folderMenu = false; onArchive(wallets.map { it.address }, !allArchived) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (!isCollapsed) {
                            val inOrder = ordered(wallets)
                            items(inOrder, key = { it.address }) { item ->
                                val c = cache[item.address]
                                val peers = inOrder.filter { it.pinned == item.pinned }.map { it.address }
                                fun toggle() { selected = if (item.address in selected) selected - item.address else selected + item.address }
                                val swapRow: (String, String) -> Unit = { a, b -> adoptShownOrder(); onSwap(a, b) }
                                val canDrag = !selecting && activeQuery.isEmpty() && peers.size > 1
                                WalletRow(
                                    if (drag.key == item.address) Modifier.dragged(drag, item.address) else Modifier.animateItem(),
                                    item, c,
                                    syncing = item.address in syncing,
                                    failed = item.address in failed,
                                    onPick = onPick,
                                    onHistory = onHistory,
                                    onReceive = onReceive,
                                    onShare = { shareWallet(context, it.name, it.address) },
                                    onEdit = { editing = it },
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

    if (movingSelected) {
        var folder by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { movingSelected = false },
            title = { Text("Move to folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = folder, onValueChange = { folder = it }, singleLine = true, label = { Text("Folder name") })
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (groups + listOf("Binance", "Bybit", "OKX", "Trust Wallet")).distinct().forEach { g ->
                            FilterChip(selected = folder == g, onClick = { folder = g }, label = { Text(g, translate = false) })
                        }
                        FilterChip(selected = false, onClick = { folder = "" }, label = { Text("No folder") })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onBulkFolder(selected.toList(), folder.trim()); selected = emptySet(); movingSelected = false }) { Text("Move") }
            },
            dismissButton = { TextButton(onClick = { movingSelected = false }) { Text("Cancel") } },
        )
    }
    if (deletingSelected) {
        AlertDialog(
            onDismissRequest = { deletingSelected = false },
            title = { Text(tr("Delete") + " ${selected.size}?") },
            text = { Text("This only removes them from this app.") },
            confirmButton = {
                TextButton(onClick = { onBulkDelete(selected.toList()); selected = emptySet(); deletingSelected = false }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deletingSelected = false }) { Text("Cancel") } },
        )
    }

    if (adding) {
        WalletDialog(if (showContacts) "Add contact" else "Add wallet", SavedAddress("", "", contact = showContacts),
            addressEditable = true, groups = groups, existing = saved,
            onDismiss = { adding = false }) { onSave(it); adding = false }
    }
    editing?.let { item ->
        WalletDialog("Edit wallet", item, addressEditable = false, groups = groups, existing = saved,
            onDismiss = { editing = null }) { onEdit(item, it); editing = null }
    }
    renaming?.let { old ->
        var text by remember(old) { mutableStateOf(old) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename folder") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Folder name") }) },
            confirmButton = {
                TextButton(onClick = {
                    val new = text.trim()
                    onRenameGroup(old, new)
                    // A folded folder stays folded under its new name.
                    collapsed = collapsed.map { if (it == old) new else it }.toSet()
                    renaming = null
                },
                    enabled = text.isNotBlank() && text.trim() != old) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${item.name}\"?") },
            text = { Text("This only removes it from this app.") },
            confirmButton = { TextButton(onClick = { onDelete(item); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** One saved wallet: name, network and value. Tap to open; long-press for more. */
@Composable
private fun WalletRow(
    modifier: Modifier,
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
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) MaterialTheme.colorScheme.surfaceVariant else ComposeColor.Transparent)
            .combinedClickable(
                onClick = { if (selectMode) onToggleSelect() else onPick(item) },
                // With hold-and-drag on, the drag gesture opens the menu itself when you hold without moving.
                onLongClickLabel = tr("More"),
                onLongClick = { if (selectMode) onToggleSelect() else if (holdDrag == null) menu = true },
            )
            .then(dragging)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectMode) {
            Box(
                Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    .background(if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) { if (isSelected) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.surface) }
        } else {
            NetworkIcon(labelOf(item.address), 40.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, translate = false, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (item.archived) tr("Archived") + " · " else "") + (if (item.pinned) tr("Pinned") + " · " else "") +
                    (if (item.muted) tr("Muted") + " · " else "") + labelOf(item.address),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        // Value on top, the USDT it holds underneath (like a token row in Trust Wallet). Contacts show theirs too.
        when {
            // An exchange's coins aren't yours: no balance here (the wallet page can still show it).
            item.onExchange -> Text("Exchange", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            cached != null -> Column(horizontalAlignment = Alignment.End) {
                Text(hideable(money(cached.totals.usd)), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(hideable(fmt2(cached.totals.usdt)) + " USDT", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            syncing -> BatSpinner(size = 16.dp)
            failed -> Text("—", color = MaterialTheme.colorScheme.error)
            else -> Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Box {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Copy address") }, onClick = { menu = false; copyAddress(context, item.address) })
                DropdownMenuItem(text = { Text(if (item.pinned) "Unpin" else "Pin to top") }, onClick = { menu = false; onPin(item) })
                DropdownMenuItem(text = { Text("History") }, onClick = { menu = false; onHistory(item) })
                DropdownMenuItem(text = { Text("Show QR") }, onClick = { menu = false; onReceive(item) })
                DropdownMenuItem(text = { Text("Share") }, onClick = { menu = false; onShare(item) })
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit(item) })
                DropdownMenuItem(text = { Text("Select") }, onClick = { menu = false; onToggleSelect() })
                DropdownMenuItem(text = { Text(if (item.archived) "Unarchive" else "Archive") }, onClick = { menu = false; onArchive() })
                DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete(item) })
            }
        }
    }
}

/** Text tab with a line under the selected one. */
@Composable
private fun UnderlineTab(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.selectable(selected = selected, role = Role.Tab, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp))
        Box(Modifier.width(48.dp).height(2.dp).background(if (selected) MaterialTheme.colorScheme.primary else ComposeColor.Transparent))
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
