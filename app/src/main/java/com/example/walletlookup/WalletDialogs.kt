package com.example.walletlookup

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// Dialogs about one address: save or edit it, show its QR code, pick its network.

/** Address as a QR code so someone can scan it to pay you. */
@Composable
internal fun ReceiveDialog(wallet: SavedAddress, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(wallet.name, translate = false) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                QrImage(rawAddress(wallet.address), Modifier.size(230.dp))
                Spacer(Modifier.height(12.dp))
                Text(labelOf(wallet.address), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    Text(rawAddress(wallet.address), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        textAlign = TextAlign.Center)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(rawAddress(wallet.address))); onDismiss() }) { Text("Copy") }
        },
        dismissButton = {
            TextButton(onClick = { shareWallet(context, wallet.name, wallet.address) }) { Text("Share") }
        },
    )
}

/** Add or edit a wallet: name, group (pick an existing one or type a new one) and, when adding, the address. */
@Composable
internal fun WalletDialog(
    title: String,
    initial: SavedAddress,
    addressEditable: Boolean,
    groups: List<String>,
    /** Already saved wallets and contacts, so the same address (on the same network) can't be saved twice. */
    existing: List<SavedAddress> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (SavedAddress) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var name by remember { mutableStateOf(initial.name) }
    var group by remember { mutableStateOf(initial.group) }
    var addr by remember { mutableStateOf(initial.address) }
    var contact by remember { mutableStateOf(initial.contact) }
    var muted by remember { mutableStateOf(initial.muted) }
    var silent by remember { mutableStateOf(initial.silent) }
    var net by remember { mutableStateOf(netOf(initial.address)) }
    var platform by remember { mutableStateOf(initial.platform) }
    var note by remember { mutableStateOf(initial.note) }
    var more by remember { mutableStateOf(initial.note.isNotBlank() || initial.muted || initial.silent) }
    val type = detect(addr)
    val fullAddr = if (type == AddrType.EVM) withNet(rawAddress(addr), net) else addr
    // Never a new wallet with a typo; one saved before this check can still be renamed or moved.
    val typo = remember(addr) { mistyped(addr) } && existing.none { it.address == initial.address && rawAddress(it.address) == rawAddress(addr) }
    val duplicate = existing.firstOrNull { w ->
        w.address != initial.address && accountKey(w.address) == accountKey(fullAddr) && netOf(w.address) == netOf(fullAddr)
    }
    // The same address for all networks and for one of them: allowed (its payments can alert differently), but said.
    val overlap = if (duplicate != null || contact || type == null) null
        else existing.firstOrNull { !it.contact && it.address != initial.address && overlaps(it.address, fullAddr) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Segmented(listOf(tr("My wallet"), tr("Contact")), if (contact) 1 else 0) { contact = it == 1 }
                OutlinedTextField(value = name, onValueChange = { name = it },
                    label = { Text(if (contact) "Name (e.g. Ali)" else "Name (e.g. Trust wallet Aptos)") }, singleLine = true)
                if (!contact) {
                    OutlinedTextField(value = group, onValueChange = { group = it },
                        label = { Text("Folder (optional)") }, singleLine = true,
                        )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        (groups + listOf("Binance", "Bybit", "OKX", "Trust Wallet", "MetaMask", "Coinbase", "Ledger")).distinct().forEach { g ->
                            FilterChip(selected = group == g, onClick = { group = if (group == g) "" else g }, label = { Text(g, translate = false) })
                        }
                    }
                }
                if (addressEditable) {
                    OutlinedTextField(
                        value = addr, onValueChange = { addr = it.trim() }, label = { Text("Address") }, singleLine = true,
                        trailingIcon = {
                            IconAction(R.drawable.ic_clipboard_paste, "Paste address", {
                                clipboard.getText()?.text?.let { text ->
                                    // Finds the address inside a whole copied message, and its network if the message names one.
                                    val found = extractAddresses(text).firstOrNull()
                                    addr = found?.let(::rawAddress) ?: cleanAddress(text)
                                    found?.let(::netOf)?.let { net = it }
                                }
                            }, tint = MaterialTheme.colorScheme.primary)
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        supportingText = {
                            Text(
                                when {
                                    addr.isEmpty() -> "Paste a USDT address"
                                    type == null -> "Not a supported address"
                                    typo -> "This address has a typo"
                                    else -> type.label
                                },
                                color = if (addr.isNotEmpty() && (type == null || typo)) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                if (typo) Text(TYPO_HELP, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                duplicate?.let {
                    Text(tr("Already saved as") + " " + walletLabel(it), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                overlap?.let {
                    Text(tr("Also part of") + " " + walletLabel(it) + ". " + tr("Its money is counted once in your total."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                }
                if (type == AddrType.EVM) {
                    Text("Network", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        FilterChip(selected = net == null, onClick = { net = null }, label = { Text("All") })
                        EVM_PICK.forEach { n -> FilterChip(selected = net == n, onClick = { net = n }, label = { Text(n) }) }
                    }
                }
                // Rarely needed: folded away unless one of them is in use.
                if (!more) TextButton(onClick = { more = true }, contentPadding = PaddingValues(0.dp)) { Text("More options") }
                else {
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Note (optional)") }, maxLines = 3)
                    if (!contact) SwitchRow("Mute alerts", "Still refreshed and logged, never notifies", muted) { muted = it }
                    if (!contact && !muted) SwitchRow("Silent alerts", "Notifies without sound or vibration", silent) { silent = it }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val full = if (type == AddrType.EVM) withNet(rawAddress(addr), net) else addr
                    onConfirm(initial.copy(name = name.trim(), address = full, group = if (contact) "" else group.trim(),
                        contact = contact, platform = if (contact) "" else platform, note = note.trim(), muted = !contact && muted,
                        silent = !contact && !muted && silent))
                },
                enabled = name.isNotBlank() && type != null && !typo && duplicate == null,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A saved address as a key for "same wallet?": 0x addresses ignore letter case, TON's forms are one ([accountKey]). */
internal fun sameKey(address: String): String = accountKey(address) + netOf(address)?.let { "@" + it.lowercase() }.orEmpty()

/** Asks which network a 0x address is on (the same address works on every EVM network). */
@Composable
internal fun NetworkPicker(onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which network?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("This address works on several networks. Pick one, or check them all.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                (listOf<String?>(null) + EVM_PICK).forEach { n ->
                    Row(Modifier.fillMaxWidth().clip(Radius.m).clickable(role = Role.Button) { onPick(n) }.heightIn(min = TapSize).padding(Space.s),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (n != null) NetworkIcon(n, 28.dp)
                        else Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { BatIcon(R.drawable.ic_search, tint = MaterialTheme.colorScheme.onSurface) }
                        Spacer(Modifier.width(12.dp))
                        Text(n ?: "All networks", fontWeight = if (n == null) FontWeight.SemiBold else null, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Copies an address (without any network tag) and confirms with a short toast. */
fun copyAddress(context: Context, address: String) {
    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Address", rawAddress(address)))
    android.widget.Toast.makeText(context, tr("Address copied"), android.widget.Toast.LENGTH_SHORT).show()
}
