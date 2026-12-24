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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// Dialogs about one address: save or edit it, show its QR code, pick its network.

/** Address as a QR code so someone can scan it to pay you. */
@Composable
internal fun ReceiveDialog(wallet: SavedAddress, onDismiss: () -> Unit) {
    val context = LocalContext.current
    BatSheet(wallet.name, onDismiss, translateTitle = false,
        primary = "Share", onPrimary = { shareWallet(context, wallet.name, wallet.address) },
        secondary = "Copy", onSecondary = { copyAddress(context, wallet.address); onDismiss() },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            QrImage(rawAddress(wallet.address), Modifier.size(230.dp))
            Spacer(Modifier.height(12.dp))
            Text(labelOf(wallet.address), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Text(rawAddress(wallet.address), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    textAlign = TextAlign.Center, translate = false)
            }
        }
    }
}

/** The name a wallet gets when you leave it empty: its network, numbered when that name is taken ("Tron wallet 2"). */
internal fun suggestedName(address: String, existing: List<SavedAddress>): String {
    val type = detect(address)
    val base = tr("%s wallet").replace("%s", netOf(address) ?: if (type == AddrType.EVM) "Ethereum" else type?.label ?: "Crypto")
    val taken = existing.map { it.name.lowercase() }.toSet()
    return (1..existing.size + 1).map { if (it == 1) base else "$base $it" }.first { it.lowercase() !in taken }
}

/** The one address in a copied text, when there is exactly one, it has no typo and it isn't saved yet: ready to add. */
internal fun addressToAdd(copied: String, existing: List<SavedAddress>): String {
    val a = extractAddresses(copied).singleOrNull() ?: return ""
    val raw = rawAddress(a)
    return if (mistyped(raw) || existing.any { accountKey(it.address) == accountKey(raw) }) "" else a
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
    // Saveable: going to another app for the address doesn't lose what was typed, even if Android closes this one.
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var group by rememberSaveable { mutableStateOf(initial.group) }
    var addr by rememberSaveable { mutableStateOf(rawAddress(initial.address)) }
    var contact by rememberSaveable { mutableStateOf(initial.contact) }
    var muted by rememberSaveable { mutableStateOf(initial.muted) }
    var silent by rememberSaveable { mutableStateOf(initial.silent) }
    // Null until you touch it: then the folder and the name decide.
    var exchange by rememberSaveable { mutableStateOf(initial.exchange) }
    var net by rememberSaveable { mutableStateOf(netOf(initial.address)) }
    var note by rememberSaveable { mutableStateOf(initial.note) }
    var more by rememberSaveable { mutableStateOf(initial.note.isNotBlank() || initial.muted || initial.silent) }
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
    // A wallet can go without a name; a contact can't (the name is the point of it).
    val fallback = if (contact || type == null) "" else suggestedName(fullAddr, existing.filter { it.address != initial.address })
    val finalName = name.trim().ifEmpty { fallback }
    fun save() = onConfirm(initial.copy(name = finalName, address = fullAddr, group = if (contact) "" else group.trim(),
        contact = contact, platform = if (contact) "" else initial.platform, note = note.trim(), muted = !contact && muted,
        silent = !contact && !muted && silent, exchange = if (contact) null else exchange))
    BatSheet(
        title, onDismiss, primary = "Save", onPrimary = ::save,
        enabled = finalName.isNotEmpty() && type != null && !typo && duplicate == null,
        typed = name != initial.name || group != initial.group || note != initial.note || addr != rawAddress(initial.address),
    ) {
        Segmented(listOf(tr("My wallet"), tr("Contact")), if (contact) 1 else 0) { contact = it == 1 }
        val wide = Modifier.fillMaxWidth()
        // The address first: it's what you came with, and the rest follows from it.
        if (addressEditable) OutlinedTextField(
            value = addr, onValueChange = { v -> addr = v.filterNot { it.isWhitespace() }.take(MAX_ADDRESS) }, label = { Text("Address") }, modifier = wide,
            maxLines = 3, keyboardOptions = CodeKeys,
            isError = addr.isNotEmpty() && (type == null || typo) || duplicate != null,
            trailingIcon = {
                IconAction(R.drawable.ic_clipboard_paste, "Paste address", {
                    clipboard.getText()?.text?.let { text ->
                        // Finds the address inside a whole copied message, and its network if the message names one.
                        val found = extractAddresses(text).firstOrNull()
                        addr = found?.let(::rawAddress) ?: cleanAddress(text).take(MAX_ADDRESS)
                        found?.let(::netOf)?.let { net = it }
                    }
                }, tint = MaterialTheme.colorScheme.primary)
            },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            supportingText = {
                Text(
                    when {
                        addr.isEmpty() -> "Paste a wallet address"
                        type == null -> "Not a supported address"
                        typo -> tr("This address has a typo") + ". " + tr(TYPO_HELP)
                        duplicate != null -> tr("Already saved as") + " " + walletLabel(duplicate)
                        else -> type.label
                    },
                )
            },
        ) else duplicate?.let {
            Text(tr("Already saved as") + " " + walletLabel(it), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall, translate = false)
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
        OutlinedTextField(value = name, onValueChange = { name = it.take(MAX_NAME) }, modifier = wide, keyboardOptions = NameKeys,
            label = { Text(if (contact) "Name (e.g. Ali)" else "Name (optional)") }, singleLine = true,
            supportingText = if (name.isNotBlank() || type == null) null else ({
                Text(if (contact) tr("Add a name to save this contact") else tr("Saved as “%s” if you leave it empty").replace("%s", fallback), translate = false)
            }))
        if (!contact) {
            OutlinedTextField(value = group, onValueChange = { group = it.take(MAX_FOLDER) }, modifier = wide, keyboardOptions = NameKeys,
                label = { Text("Folder (optional)") }, singleLine = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                (groups + listOf("Binance", "Bybit", "OKX", "Trust Wallet", "MetaMask", "Coinbase", "Ledger")).distinct().forEach { g ->
                    FilterChip(selected = group == g, onClick = { group = if (group == g) "" else g }, label = { Text(g, translate = false) })
                }
            }
        }
        val asExchange = SavedAddress(name, fullAddr, group.trim(), exchange = exchange).onExchange
        // Shown where it matters: an exchange is named, or it was set; else under More options.
        val exchangeRow = !contact && knownPlatform(fullAddr) == null && (more || asExchange || exchange != null || namesExchange("$group $name"))
        if (exchangeRow) SwitchRow("This is an exchange account", "Its balance stays out of your total, and only money coming in alerts", asExchange) { exchange = it }
        // Rarely needed: folded away unless one of them is in use.
        if (!more) TextButton(onClick = { more = true }, contentPadding = PaddingValues(0.dp)) { Text("More options") }
        else {
            OutlinedTextField(value = note, onValueChange = { note = it.take(MAX_NOTE) }, modifier = wide, label = { Text("Note (optional)") }, maxLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            if (!contact) SwitchRow("Mute alerts", "Still refreshed and logged, never notifies", muted) { muted = it }
            if (!contact && !muted) SwitchRow("Silent alerts", "Notifies without sound or vibration", silent) { silent = it }
        }
    }
}

/** A saved address as a key for "same wallet?": 0x addresses ignore letter case, TON's forms are one ([accountKey]). */
internal fun sameKey(address: String): String = accountKey(address) + netOf(address)?.let { "@" + it.lowercase() }.orEmpty()

/** Asks which network a 0x address is on (the same address works on every EVM network). */
@Composable
internal fun NetworkPicker(onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    BatSheet("Which network?", onDismiss) {
        Text("This address works on several networks. Pick one, or check them all.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            (listOf<String?>(null) + EVM_PICK).forEach { n ->
                Row(Modifier.fillMaxWidth().clip(Radius.m).clickable(role = Role.Button) { onPick(n) }.heightIn(min = TapSize).padding(vertical = Space.s),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (n != null) NetworkIcon(n, 28.dp)
                    else Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { BatIcon(R.drawable.ic_search, tint = MaterialTheme.colorScheme.onSurface) }
                    Spacer(Modifier.width(12.dp))
                    Text(n ?: "All networks", fontWeight = if (n == null) FontWeight.SemiBold else null, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

/** Copies an address (without any network tag) and confirms with a short toast. */
fun copyAddress(context: Context, address: String) {
    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Address", rawAddress(address)))
    android.widget.Toast.makeText(context, tr("Address copied"), android.widget.Toast.LENGTH_SHORT).show()
}
