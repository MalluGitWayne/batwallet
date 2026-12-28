package com.example.walletlookup

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/**
 * A saved address. [group] is free text such as "Trust Wallet"; empty means no group.
 * [contact] marks someone else's address (address book): not counted in totals or watched by alerts.
 */
data class SavedAddress(
    val name: String,
    val address: String,
    val group: String = "",
    val contact: Boolean = false,
    /** Pinned wallets stay at the top of their list. */
    val pinned: Boolean = false,
    /** Where this wallet lives, e.g. "Binance" or "Trust Wallet" (optional). */
    val platform: String = "",
    /** Free-text note, e.g. "Ali's Binance, rent payments" (optional). */
    val note: String = "",
    /** Archived wallets are hidden everywhere (totals, alerts, lists) until you show or unarchive them. */
    val archived: Boolean = false,
    /** Muted wallets are still refreshed and their payments logged, but they never notify. */
    val muted: Boolean = false,
    /** Silent wallets notify without sound or vibration (big payments too). */
    val silent: Boolean = false,
    /** "This is an exchange account", as you set it; null when you never did, and the folder and name decide ([onExchange]). */
    val exchange: Boolean? = null,
)

/** How the Wallets tab orders addresses. CUSTOM is your own order (Move up / Move down). */
enum class WalletSort(val label: String) { CUSTOM("Custom"), VALUE("Value"), NAME("Name") }

/** A balance change noticed by payment alerts: +amount received, −amount sent. */
data class Seen(
    val symbol: String,
    val network: String,
    val amount: BigDecimal,
    val time: Long,
    /** Transaction found for this change when the alert fired (null for older entries). */
    val hash: String? = null,
    val from: String? = null,
    val to: String? = null,
)

/** A saved wallet's "exchange account" switch: missing (never touched, or saved by an older version) is null. */
private fun exchangeOf(o: JSONObject): Boolean? = o.opt("exchange") as? Boolean

/** The saved list from its stored text: every entry that can be read, and whether something couldn't. */
internal fun readSaved(text: String): Pair<List<SavedAddress>, Boolean> {
    val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList<SavedAddress>() to true
    val list = (0 until arr.length()).mapNotNull { i ->
        runCatching {
            val o = arr.getJSONObject(i)
            SavedAddress(o.getString("name"), o.getString("address"), o.optString("group", ""),
                o.optBoolean("contact", false), o.optBoolean("pinned", false), o.optString("platform", ""), o.optString("note", ""),
                o.optBoolean("archived", false), o.optBoolean("muted", false), o.optBoolean("silent", false), exchangeOf(o))
        }.getOrNull()
    }
    return list.map(::foldered) to (list.size < arr.length())
}

private val FLAT_OBJECT = Regex("\\{[^{}]*\\}")

/**
 * A payment log from its stored text: every entry that can be read, and whether something couldn't. One bad entry
 * never hides the others; in a text that is cut off or broken, the whole entries in it still count.
 */
internal fun readActivity(text: String): Pair<List<Seen>, Boolean> {
    fun seen(o: JSONObject) = Seen(o.getString("sym"), o.getString("net"), BigDecimal(o.getString("amt")), o.getLong("t"),
        o.optString("hash").ifEmpty { null }, o.optString("from").ifEmpty { null }, o.optString("to").ifEmpty { null })
    val arr = runCatching { JSONArray(text) }.getOrNull()
        ?: return FLAT_OBJECT.findAll(text).mapNotNull { m -> runCatching { seen(JSONObject(m.value)) }.getOrNull() }.toList() to true
    val list = (0 until arr.length()).mapNotNull { i -> runCatching { seen(arr.getJSONObject(i)) }.getOrNull() }
    return list to (list.size < arr.length())
}

/** The file isn't one of Batwallet's backups at all (as opposed to one with a bad entry, or cut off). */
class NotABackupException(cause: Throwable? = null) : Exception("Not a Batwallet backup", cause)

/** The wallet list in a backup file (also a bare JSON array of wallets). Throws [NotABackupException] when there is none. */
private fun backupWallets(json: String): JSONArray {
    val t = json.trim()
    return try {
        if (t.startsWith("[")) JSONArray(t) else JSONObject(t).getJSONArray("wallets")
    } catch (e: org.json.JSONException) {
        throw NotABackupException(e)
    }
}

/**
 * Reads a backup made by [Store.exportJson] (also accepts a bare JSON array of wallets). Entries that can't be read,
 * or hold no address, are left out ([backupSkipped]) and never stop the rest.
 */
fun parseBackup(json: String): List<SavedAddress> {
    val arr = backupWallets(json)
    return (0 until arr.length()).mapNotNull<Int, SavedAddress> { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val address = o.optString("address").trim()
        // Not an address (a damaged or hand-edited file): saving it would only ever show errors.
        if (detect(address) == null) null
        else SavedAddress(o.optString("name", address.take(8)), address, o.optString("group", ""),
            o.optBoolean("contact", false), o.optBoolean("pinned", false), o.optString("platform", ""), o.optString("note", ""),
            o.optBoolean("archived", false), o.optBoolean("muted", false), o.optBoolean("silent", false), exchangeOf(o))
    }.map(::foldered)
}

/** How many entries of a backup [parseBackup] leaves out because they hold no address. */
fun backupSkipped(json: String): Int = backupWallets(json).length() - parseBackup(json).size

/** What to say when a file couldn't be restored: it's another kind of file, a cut-off backup, or couldn't be read. */
fun restoreError(text: String, e: Exception): String = when {
    text.isBlank() -> "Couldn't open the file"
    e !is NotABackupException -> "Something went wrong while restoring. What is shown in Wallets was saved."
    text.contains("\"Batwallet\"") && text.contains("\"wallets\"") -> "This backup file is damaged"
    else -> "That file isn't a Batwallet backup."
}

/** The Etherscan key saved in a backup file (empty when the backup has none). */
fun parseBackupKey(json: String): String =
    runCatching { JSONObject(json.trim()).optString("etherscan_key", "").trim() }.getOrDefault("")

/** The TronGrid key saved in a backup file (empty when the backup has none). */
fun parseBackupTronKey(json: String): String =
    runCatching { JSONObject(json.trim()).optString("trongrid_key", "").trim() }.getOrDefault("")

/** The display currency saved in a backup file, null when it has none (its rate must load before it's used). */
fun parseBackupCurrency(json: String): Fiat? =
    runCatching { Fiat.valueOf(JSONObject(json.trim()).getJSONObject("settings").getString("currency")) }.getOrNull()

/** The folder order saved in a backup file (empty when the backup has none, e.g. a bare list of wallets). */
fun parseBackupGroupOrder(json: String): List<String> = runCatching {
    val arr = JSONObject(json.trim()).optJSONArray("group_order") ?: return emptyList()
    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { g -> g.isNotBlank() } }
}.getOrDefault(emptyList())

/** Your folder order with a backup's merged in: yours stays as it is, folders only the backup knew follow in its order. */
fun mergeGroupOrder(current: List<String>, imported: List<String>): List<String> =
    (current + imported.filter { it !in current }).distinct()

/**
 * Which safety-check entries to delete ([times]: key to when it was checked): those in [keep] (your saved wallets)
 * always stay; of the rest, only the [limit] most recent.
 */
fun safetyKeysToDrop(times: Map<String, Long>, keep: Set<String>, limit: Int = 50): Set<String> =
    times.filterKeys { it !in keep }.entries.sortedByDescending { it.value }.drop(limit).map { it.key }.toSet()

/** Folders and platforms are one thing now: a wallet with only a platform goes into that platform's folder. */
private fun foldered(w: SavedAddress): SavedAddress =
    if (!w.contact && w.group.isBlank() && w.platform.isNotBlank()) w.copy(group = w.platform) else w

/**
 * In the order the theme picker shows them. The saved names stay as they were: DARK has always meant black (OLED),
 * so people who chose it keep black; DIM is the newer soft dark grey.
 */
enum class ThemeMode(val label: String) { SYSTEM("System"), DIM("Dark"), DARK("OLED"), LIGHT("Light") }

/** Small on-device store for saved addresses and settings (nothing leaves the phone). */
/**
 * Held for every read-change-write of a wallet's payment log (`activity:`), which the background check, the search
 * for missing details and the old-fee cleanup each do from their own threads: without it one could save over a
 * payment the other just logged.
 */
internal val ACTIVITY_LOCK = Any()

/** Payment logs as last read, by wallet: the stored text and what is in it. Read again only when the text changed. */
private val parsedLogs = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Pair<List<Seen>, Boolean>>>()

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("wallet_lookup", Context.MODE_PRIVATE)
    private val appContext: Context = context.applicationContext ?: context

    fun loadAddresses(): List<SavedAddress> {
        val text = prefs.getString("addresses", "[]") ?: "[]"
        val (list, damaged) = readSaved(text)
        // Never crash on it, and never lose it either: the text as it was is put aside before anything saves over it.
        if (damaged && prefs.getString("addresses_damaged", null) != text) prefs.edit().putString("addresses_damaged", text).apply()
        return list
    }

    fun saveAddresses(list: List<SavedAddress>) {
        val before = runCatching { loadAddresses().map { it.address }.toSet() }.getOrDefault(emptySet())
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("name", it.name).put("address", it.address).put("group", it.group)
                .put("contact", it.contact).put("pinned", it.pinned).put("platform", it.platform).put("note", it.note)
                .put("archived", it.archived).put("muted", it.muted).put("silent", it.silent).putOpt("exchange", it.exchange))
        }
        val edit = prefs.edit().putString("addresses", arr.toString()).putLong("addresses_changed", System.currentTimeMillis())
        // A wallet that wasn't saved before (newly added, or from a backup) starts clean: starting balances or a
        // payment log left from an earlier copy (e.g. deleted while a check was running) would show payments that
        // never happened. Its first check records fresh starting balances.
        list.map { it.address }.filter { it !in before }.forEach { edit.remove("snap:$it").remove("snapat:$it").remove("activity:$it") }
        edit.apply()
        TotalWidget.refresh(appContext) // a deleted or archived wallet leaves its total at once
    }

    /** When a backup was last exported, and when the wallet list last changed (for the backup reminder). */
    var lastBackup: Long
        get() = prefs.getLong("last_backup", 0L)
        set(v) = prefs.edit().putLong("last_backup", v).apply()
    val addressesChangedAt: Long get() = prefs.getLong("addresses_changed", 0L)

    var theme: ThemeMode
        get() = runCatching { ThemeMode.valueOf(prefs.getString("theme2", ThemeMode.SYSTEM.name)!!) }.getOrDefault(ThemeMode.SYSTEM)
        set(v) = prefs.edit().putString("theme2", v.name).apply()

    var lockEnabled: Boolean
        get() = prefs.getBoolean("lock", true)
        set(v) { prefs.edit().putBoolean("lock", v).apply(); TotalWidget.refresh(appContext) }

    /** How long the app may stay in the background before asking for the fingerprint again (0 = every time). */
    var lockTimeoutSec: Int
        get() = prefs.getInt("lock_timeout", 0)
        set(v) = prefs.edit().putInt("lock_timeout", v).apply()

    /** The fee entries older versions logged as payments were cleaned out of the payment logs (done once). */
    var oldFeesCleaned: Boolean
        get() = prefs.getBoolean("old_fees_cleaned", false)
        set(v) = prefs.edit().putBoolean("old_fees_cleaned", v).apply()

    /** Payments the background alerts detected, newest first (kept per wallet, last 500: enough for monthly totals). */
    fun addActivity(address: String, entries: List<Seen>) = synchronized(ACTIVITY_LOCK) {
        saveActivity(address, entries + loadActivity(address))
        TotalWidget.refresh(appContext)
    }

    /** Replaces the wallet's detected payments (e.g. after filling in details found later). */
    fun saveActivity(address: String, list: List<Seen>) {
        prefs.edit().putString("activity:$address", activityJson(list.take(500)).toString()).apply()
    }

    /** A payment log as it's stored, and as a backup carries it ([readActivity] reads it back). */
    private fun activityJson(list: List<Seen>): JSONArray {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("sym", it.symbol).put("net", it.network).put("amt", it.amount.toPlainString()).put("t", it.time)
                .put("hash", it.hash ?: "").put("from", it.from ?: "").put("to", it.to ?: ""))
        }
        return arr
    }

    /** Every wallet's payment log for a backup, by the address it's saved under; wallets without payments are left out. */
    private fun paymentsJson(): JSONObject = JSONObject().apply {
        loadAddresses().forEach { w -> loadActivity(w.address).takeIf { it.isNotEmpty() }?.let { put(w.address, activityJson(it)) } }
    }

    /**
     * Adds a backup's payment logs to the wallets saved here (older backups have none). A payment both have is kept
     * once ([distinctPayments]); an entry that can't be read is left out. Nothing here ever notifies.
     */
    fun importPayments(json: String) {
        val logs = runCatching { JSONObject(json.trim()).optJSONObject("payments") }.getOrNull() ?: return
        val mine = loadAddresses().associateBy { sameKey(it.address) }
        for (address in logs.keys()) {
            val w = mine[sameKey(address)] ?: continue
            val theirs = readActivity(logs.optJSONArray(address)?.toString() ?: continue).first
            if (theirs.isEmpty()) continue
            synchronized(ACTIVITY_LOCK) {
                val all = distinctPayments(listOf(w to loadActivity(w.address), w to theirs)).map { it.second }
                saveActivity(w.address, all.sortedByDescending { it.time })
            }
        }
        TotalWidget.refresh(appContext)
    }

    fun loadActivity(address: String): List<Seen> {
        val text = prefs.getString("activity:$address", "[]") ?: "[]"
        val (list, damaged) = parsedLogs[address]?.takeIf { it.first == text }?.second
            ?: readActivity(text).also { parsedLogs[address] = text to it }
        // The entries that can be read stay; the text as it was is put aside before a new payment saves over it.
        if (damaged && prefs.getString("damaged_activity:$address", null) != text) {
            prefs.edit().putString("damaged_activity:$address", text).apply()
        }
        return list
    }

    /**
     * The last safety check of an address and when it ran (re-checked every few hours, not on every open). Kept for
     * your saved wallets, and for the 50 most recently checked other addresses.
     */
    fun saveSafety(address: String, safety: Safety) {
        val arr = JSONArray()
        safety.checks.forEach {
            arr.put(JSONObject().put("level", it.level.name).put("title", it.title).put("detail", it.detail).put("failed", it.failed))
        }
        val key = "safety:" + address.lowercase()
        val now = System.currentTimeMillis()
        val edit = prefs.edit().putString(key, JSONObject().put("t", now).put("checks", arr).toString())
        runCatching {
            val saved = loadAddresses().flatMap { listOf(it.address.lowercase(), rawAddress(it.address).lowercase()) }.toSet()
            val times = prefs.all.filterKeys { it.startsWith("safety:") && it != key }
                .mapValues { (_, v) -> runCatching { JSONObject(v as String).optLong("t") }.getOrDefault(0L) } + (key to now)
            val keep = times.keys.filter { k -> k.removePrefix("safety:").let { it in saved || rawAddress(it) in saved } }.toSet()
            safetyKeysToDrop(times, keep).forEach { edit.remove(it) }
        }
        edit.apply()
    }

    fun loadSafety(address: String): Pair<Long, Safety>? = runCatching {
        val o = JSONObject(prefs.getString("safety:" + address.lowercase(), null) ?: return null)
        val arr = o.getJSONArray("checks")
        o.getLong("t") to Safety((0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Check(Level.valueOf(it.getString("level")), it.getString("title"), it.getString("detail"), it.optBoolean("failed")) })
    }.getOrNull()

    /** Daily summary notification at about 9 AM. */
    var dailySummary: Boolean
        get() = prefs.getBoolean("daily_summary", false)
        set(v) = prefs.edit().putBoolean("daily_summary", v).apply()

    /** USDT amount that counts as a "big payment" (louder alert). 0 = off. */
    var bigPayment: Int
        get() = prefs.getInt("big_payment", 0)
        set(v) = prefs.edit().putInt("big_payment", v).apply()

    /** Quiet hours: payment alerts arrive silently between [quietFrom] and [quietTo] (hours, 0–23); big ones still ring. */
    var quietHours: Boolean
        get() = prefs.getBoolean("quiet_hours", false)
        set(v) = prefs.edit().putBoolean("quiet_hours", v).apply()
    var quietFrom: Int
        get() = prefs.getInt("quiet_from", 23)
        set(v) = prefs.edit().putInt("quiet_from", v).apply()
    var quietTo: Int
        get() = prefs.getInt("quiet_to", 7)
        set(v) = prefs.edit().putInt("quiet_to", v).apply()

    /** Notes you wrote on transactions, by transaction ID. */
    fun txNote(hash: String): String = prefs.getString("txnote:" + hash.lowercase(), "").orEmpty()
    fun setTxNote(hash: String, note: String) {
        val k = "txnote:" + hash.lowercase()
        prefs.edit().apply { if (note.isBlank()) remove(k) else putString(k, note.trim()) }.apply()
    }
    /** Notes from a backup file: added, without replacing a note you already have on that transaction. */
    fun importTxNotes(json: String) = runCatching {
        val o = JSONObject(json.trim()).optJSONObject("tx_notes") ?: return@runCatching
        val edit = prefs.edit()
        o.keys().forEach { h -> if (txNote(h).isEmpty()) o.optString(h).takeIf { it.isNotBlank() }?.let { edit.putString("txnote:" + h.lowercase(), it) } }
        edit.apply()
    }

    /** All transaction notes (for backups). */
    fun txNotes(): Map<String, String> =
        prefs.all.filterKeys { it.startsWith("txnote:") }.mapKeys { it.key.removePrefix("txnote:") }.mapValues { it.value.toString() }

    /** "app" locks the whole app; "wallets" locks only the Wallets tab. */
    /** App language: "en", "ru" or "hi". */
    var language: String
        get() = prefs.getString("language", "en") ?: "en"
        set(v) = prefs.edit().putString("language", v).apply()

    /** Tabs whose first-run tips were already shown (or skipped). */
    var tipsSeen: Set<String>
        get() = prefs.getStringSet("tips_seen", emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet("tips_seen", v).apply()

    /** The crash report that was already offered for sending (its hash), so it is offered only once. */
    var crashPrompted: Int
        get() = prefs.getInt("crash_prompted", 0)
        set(v) = prefs.edit().putInt("crash_prompted", v).apply()

    /** Wallets tab: hide wallets worth less than $1. */
    var hideSmall: Boolean
        get() = prefs.getBoolean("hide_small", false)
        set(v) = prefs.edit().putBoolean("hide_small", v).apply()



    /** Only notify for USDT changes at least this big (0 = every change, including gas fees). */
    var alertMin: Int
        get() = prefs.getInt("alert_min", 0)
        set(v) = prefs.edit().putInt("alert_min", v).apply()

    /** Your own order of folders (groups) in the Wallets tab. */
    var groupOrder: List<String>
        get() = runCatching {
            val arr = JSONArray(prefs.getString("group_order", "[]"))
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(emptyList())
        set(v) = prefs.edit().putString("group_order", JSONArray(v).toString()).apply()

    /**
     * Restores the folder order from a backup file ([json], as given to [parseBackup]), merged with yours (see
     * [mergeGroupOrder]). Returns the new order, for the screen to show.
     */
    fun importGroupOrder(json: String): List<String> {
        val current = groupOrder
        val merged = mergeGroupOrder(current, parseBackupGroupOrder(json))
        if (merged != current) groupOrder = merged
        return merged
    }

    var currency: Fiat
        get() = runCatching { Fiat.valueOf(prefs.getString("currency", Fiat.USDT.name)!!) }.getOrDefault(Fiat.USDT)
        set(v) = prefs.edit().putString("currency", v.name).apply()

    /** Last known USD → currency rate, so values show instantly offline. */
    var currencyRate: Double
        get() = prefs.getFloat("currency_rate", 1f).toDouble()
        set(v) = prefs.edit().putFloat("currency_rate", v.toFloat()).putLong("currency_rate_at", System.currentTimeMillis()).apply()

    /** The phone this data belongs to (its ANDROID_ID for this app): differs after a restore onto another phone. */
    var deviceId: String?
        get() = prefs.getString("device_id", null)
        set(v) = prefs.edit().putString("device_id", v).apply()

    /** When [currencyRate] was last fetched (0: never), so it isn't asked for again on every unlock. */
    val currencyRateAt: Long get() = prefs.getLong("currency_rate_at", 0L)

    /** Folders you collapsed in the Wallets tab (kept after restarting the app). */
    var collapsedGroups: Set<String>
        get() = runCatching {
            val arr = JSONArray(prefs.getString("collapsed_groups", "[]"))
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }.getOrDefault(emptySet())
        set(v) = prefs.edit().putString("collapsed_groups", JSONArray(v.toList()).toString()).apply()

    /** Where the app opens next time: 0 Home, 1 Wallets, 2 Contacts. */
    var lastPage: Int
        get() = prefs.getInt("last_page", 0).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("last_page", v).apply()

    var walletSort: WalletSort
        get() = runCatching { WalletSort.valueOf(prefs.getString("wallet_sort", WalletSort.CUSTOM.name)!!) }.getOrDefault(WalletSort.CUSTOM)
        set(v) = prefs.edit().putString("wallet_sort", v.name).apply()

    /** Latest transfers across your wallets for Home: (wallet address, network, transfer). */
    fun saveRecentTx(list: List<Triple<String, String, Transfer>>) {
        val arr = JSONArray()
        list.forEach { (w, net, t) ->
            arr.put(JSONObject().put("w", w).put("net", net).put("in", t.incoming).put("amt", t.amount.toPlainString())
                .put("sym", t.symbol).put("t", t.time).put("hash", t.hash ?: "").put("from", t.from ?: "")
                .put("to", t.to ?: "").put("cp", t.counterparty ?: "").put("url", t.txUrl ?: ""))
        }
        prefs.edit().putString("recent_tx", arr.toString()).apply()
    }

    fun loadRecentTx(): List<Triple<String, String, Transfer>> = runCatching {
        val arr = JSONArray(prefs.getString("recent_tx", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Triple(o.getString("w"), o.getString("net"), Transfer(
                o.getBoolean("in"), BigDecimal(o.getString("amt")), o.optString("cp").ifEmpty { null }, o.getLong("t"), o.optString("url").ifEmpty { null },
                o.optString("hash").ifEmpty { null }, o.optString("from").ifEmpty { null }, o.optString("to").ifEmpty { null },
                o.getString("sym"),
            ))
        }
    }.getOrDefault(emptyList())
    /** Addresses checked on Home that aren't saved, newest first (last 5), with when they were checked. */
    fun addRecent(address: String) {
        saveRecent((listOf(address to System.currentTimeMillis()) + loadRecentTimed().filter { it.first != address }).take(5))
    }

    fun saveRecent(list: List<Pair<String, Long>>) {
        val arr = JSONArray()
        list.forEach { (a, t) -> arr.put(JSONObject().put("a", a).put("t", t)) }
        prefs.edit().putString("recent", arr.toString()).apply()
    }

    fun loadRecentTimed(): List<Pair<String, Long>> = runCatching {
        val arr = JSONArray(prefs.getString("recent", "[]"))
        (0 until arr.length()).map { i ->
            // Older versions kept plain addresses without a time.
            arr.optJSONObject(i)?.let { it.getString("a") to it.optLong("t") } ?: (arr.getString(i) to 0L)
        }
    }.getOrDefault(emptyList())

    fun clearRecent() = prefs.edit().remove("recent").apply()

    /** Lock straight away when the phone screen turns off, whatever the auto-lock time. */
    var lockOnScreenOff: Boolean
        get() = prefs.getBoolean("lock_screen_off", true)
        set(v) = prefs.edit().putBoolean("lock_screen_off", v).apply()

    /**
     * Forget everything stored about a deleted wallet (balances, alert baseline, payment log, saved history, and your
     * notes on its transactions). [moved]: payments that go on under another address, which keep their notes.
     */
    fun forget(address: String, moved: List<Seen> = emptyList()) {
        val notes = txNotes().keys - moved.mapNotNull { it.hash?.lowercase() }.toSet()
        fun noted(texts: List<String>) = texts.map { it.lowercase() }.let { all -> notes.filterTo(HashSet()) { h -> all.any { h in it } } }
        fun histories() = appContext.getSharedPreferences("history", Context.MODE_PRIVATE).all.filterKeys { it.startsWith("histcache:") }
        val its = if (notes.isEmpty()) emptySet() else runCatching {
            noted(listOfNotNull(prefs.getString("activity:$address", null), histories()["histcache:" + address.lowercase()]?.toString()))
        }.getOrDefault(emptySet())
        // Under the payment log's lock, so a background check that is logging a payment can't write it back.
        synchronized(ACTIVITY_LOCK) {
            prefs.edit().remove("cache:$address").remove("snap:$address").remove("snapat:$address").remove("activity:$address")
                .remove("damaged_activity:$address").remove("safety:" + address.lowercase()).apply()
        }
        runCatching {
            // The "history" file: saved transaction lists ("histcache:<address>") and node logs ("loghist:<chain>:<address>").
            val hist = appContext.getSharedPreferences("history", Context.MODE_PRIVATE)
            val raw = rawAddress(address).lowercase()
            val edit = hist.edit().remove("histcache:" + address.lowercase())
            // The same address saved again (another network, or as a contact) keeps the history it shares.
            if (loadAddresses().none { it.address != address && rawAddress(it.address).lowercase() == raw }) {
                edit.remove("histcache:$raw")
                hist.all.keys.filter { (it.startsWith("loghist:") || it.startsWith("loghist2:")) && it.endsWith(":$raw") }.forEach { edit.remove(it) }
            }
            edit.apply()
        }
        // A note stays while another wallet still has that transaction (money moved between two of yours).
        if (its.isNotEmpty()) runCatching {
            val others = prefs.all.filterKeys { it.startsWith("activity:") }.values + histories().values
            val gone = its - noted(others.map { it.toString() })
            prefs.edit().apply { gone.forEach { remove("txnote:$it") } }.apply()
        }
    }

    var hideBalances: Boolean
        get() = prefs.getBoolean("hide", false)
        set(v) { prefs.edit().putBoolean("hide", v).apply(); TotalWidget.refresh(appContext) }

    var etherscanKey: String
        get() = prefs.getString("etherscan_key", "").orEmpty()
        set(v) = prefs.edit().putString("etherscan_key", v).apply()

    /** Optional free TronGrid key: keyless Tron requests are limited hard and get refused when busy. */
    var tronKey: String
        get() = prefs.getString("trongrid_key", "").orEmpty()
        set(v) = prefs.edit().putString("trongrid_key", v).apply()

    /**
     * How the app looks and when it alerts, for a backup. The lock and whether alerts are on stay out: a file must
     * not loosen the first, and the second needs this phone's permission.
     */
    private fun settingsJson(): JSONObject = JSONObject()
        .put("theme", theme.name).put("language", language).put("currency", currency.name)
        .put("hide_small", hideSmall).put("wallet_sort", walletSort.name)
        .put("alert_min", alertMin).put("big_payment", bigPayment)
        .put("quiet_hours", quietHours).put("quiet_from", quietFrom).put("quiet_to", quietTo)

    /**
     * Restores [settingsJson] from a backup, each only when it's there and valid (older backups have none). The
     * currency isn't set here: its exchange rate has to load first ([parseBackupCurrency]).
     */
    fun importSettings(json: String) {
        val o = runCatching { JSONObject(json.trim()).optJSONObject("settings") }.getOrNull() ?: return
        runCatching { ThemeMode.valueOf(o.getString("theme")) }.onSuccess { theme = it }
        o.optString("language").takeIf { l -> LANGUAGES.any { it.first == l } }?.let { language = it }
        if (o.has("hide_small")) hideSmall = o.optBoolean("hide_small")
        runCatching { WalletSort.valueOf(o.getString("wallet_sort")) }.onSuccess { walletSort = it }
        o.optInt("alert_min", -1).takeIf { it >= 0 }?.let { alertMin = it }
        o.optInt("big_payment", -1).takeIf { it >= 0 }?.let { bigPayment = it }
        if (o.has("quiet_hours")) quietHours = o.optBoolean("quiet_hours")
        o.optInt("quiet_from", -1).takeIf { it in 0..23 }?.let { quietFrom = it }
        o.optInt("quiet_to", -1).takeIf { it in 0..23 }?.let { quietTo = it }
    }

    /**
     * Saved wallets, their payment history and settings as a JSON backup file. [withKeys]: also your API keys; only for a file that gets a
     * password, since anyone can read the others.
     */
    fun exportJson(withKeys: Boolean = false): String {
        val arr = JSONArray()
        loadAddresses().forEach {
            arr.put(JSONObject().put("name", it.name).put("address", it.address).put("group", it.group)
                .put("contact", it.contact).put("pinned", it.pinned).put("platform", it.platform).put("note", it.note)
                .put("archived", it.archived).put("muted", it.muted).put("silent", it.silent).putOpt("exchange", it.exchange))
        }
        return JSONObject().put("app", "Batwallet").put("version", 2).put("wallets", arr)
            .put("group_order", JSONArray(groupOrder)).put("settings", settingsJson())
            .apply { if (withKeys) put("etherscan_key", etherscanKey).put("trongrid_key", tronKey) }
            .put("tx_notes", JSONObject(txNotes())).put("payments", paymentsJson()).toString(2)
    }

    var alertsEnabled: Boolean
        get() = prefs.getBoolean("alerts", false)
        set(v) = prefs.edit().putBoolean("alerts", v).apply()

    /** Instant mode: a foreground service checks every 30 seconds instead of every 15 minutes. */
    var instantAlerts: Boolean
        get() = prefs.getBoolean("instant", false)
        set(v) = prefs.edit().putBoolean("instant", v).apply()

    /** Calls [listener] with the address whenever its saved balances change (e.g. after a payment alert). */
    fun onCacheChanged(listener: (String) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith("cache:")) listener(key.removePrefix("cache:"))
        }
        prefs.registerOnSharedPreferenceChangeListener(l)
        return l
    }

    /** Calls [listener] with the address whenever payment alerts record (or fill in) a payment for it. */
    fun onActivityChanged(listener: (String) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith("activity:")) listener(key.removePrefix("activity:"))
        }
        prefs.registerOnSharedPreferenceChangeListener(l)
        return l
    }

    fun stopListening(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(l)

    /** Last full lookup of an address, shown straight away while a fresh one loads. */
    fun loadCache(address: String): Cached? = runCatching {
        val o = JSONObject(prefs.getString("cache:$address", null) ?: return null)
        val arr = o.getJSONArray("results")
        val results = (0 until arr.length()).map { i ->
            val r = arr.getJSONObject(i)
            val rows = r.getJSONArray("rows").let { rs ->
                (0 until rs.length()).map { j -> rs.getJSONArray(j).let { it.getString(0) to it.getString(1) } }
            }
            ChainResult(
                chain = r.getString("chain"),
                rows = rows,
                active = r.optBoolean("active", true),
                unsure = r.optBoolean("unsure"),
                error = r.optString("error").ifEmpty { null },
                usdt = BigDecimal(r.optString("usdt", "0")),
                usdc = BigDecimal(r.optString("usdc").ifEmpty { "0" }),
                nativeSym = r.optString("nativeSym"),
                native = BigDecimal(r.optString("native", "0")),
                usd = r.optString("usd").ifEmpty { null }?.let { BigDecimal(it) },
            )
        }
        Cached(results, o.getLong("time"))
    }.getOrNull()

    fun saveCache(address: String, cached: Cached) {
        val arr = JSONArray()
        cached.results.forEach { r ->
            val rows = JSONArray()
            r.rows.forEach { (l, v) -> rows.put(JSONArray().put(l).put(v)) }
            arr.put(
                JSONObject()
                    .put("chain", r.chain).put("rows", rows)
                    .put("error", r.error.orEmpty())
                    .put("active", r.active).put("unsure", r.unsure).put("usdt", r.usdt.toPlainString()).put("usdc", r.usdc.toPlainString())
                    .put("nativeSym", r.nativeSym).put("native", r.native.toPlainString())
                    .put("usd", r.usd?.toPlainString().orEmpty())
            )
        }
        prefs.edit().putString("cache:$address", JSONObject().put("time", cached.time).put("results", arr).toString()).apply()
        TotalWidget.refresh(appContext)
    }

    /** Last balances seen by the background checker, or null if this address was never checked. */
    fun loadSnapshot(address: String): Map<String, BigDecimal>? = runCatching {
        // A damaged entry counts as "never checked": the next check records fresh starting balances.
        val o = JSONObject(prefs.getString("snap:$address", null) ?: return null)
        o.keys().asSequence().associateWith { BigDecimal(o.getString(it)) }
    }.getOrNull()

    /**
     * Forgets the background checker's last balances for [addresses] (all when null), so its next check takes the
     * current balances as the new starting point instead of alerting everything that arrived while it wasn't looking
     * (alerts were off, or the wallet was archived).
     */
    fun clearSnapshots(addresses: Collection<String>? = null) = synchronized(ACTIVITY_LOCK) {
        val keys = addresses?.flatMap { listOf("snap:$it", "snapat:$it") }
            ?: prefs.all.keys.filter { it.startsWith("snap:") || it.startsWith("snapat:") }
        if (keys.isNotEmpty()) prefs.edit().apply { keys.forEach { remove(it) } }.apply()
    }

    /**
     * Balances the app read wrongly before (as "address|SYMBOL|Network") and now reads right: each wallet's next
     * reading of one becomes its new starting point, once, so money that was there all along isn't alerted as a
     * payment. Worked out once, at the first check after the update ([renewKeys]); wallets added later need none.
     */
    fun toRenew(wallets: List<SavedAddress>): Set<String> {
        prefs.getStringSet("renew_baseline", null)?.let { return it.toSet() }
        val keys = wallets.flatMapTo(HashSet()) { w -> renewKeys(w.address, loadSnapshot(w.address).orEmpty()).map { "${w.address}|$it" } }
        prefs.edit().putStringSet("renew_baseline", keys).apply()
        return keys
    }

    /** The new starting points [snap] of [address] replace its old ones (when the check was made stays), for good. */
    fun renewed(address: String, snap: Map<String, BigDecimal>, left: Set<String>) {
        val o = JSONObject()
        snap.forEach { (k, v) -> o.put(k, v.toPlainString()) }
        prefs.edit().putString("snap:$address", o.toString()).putStringSet("renew_baseline", left).apply()
    }

    fun saveSnapshot(address: String, snap: Map<String, BigDecimal>) {
        val o = JSONObject()
        snap.forEach { (k, v) -> o.put(k, v.toPlainString()) }
        prefs.edit().putString("snap:$address", o.toString()).putLong("snapat:$address", System.currentTimeMillis()).apply()
    }

    /**
     * When [address]'s last balances were taken (0 if unknown): a change found now is everything that moved since
     * then, which after a long gap (phone off, app stopped) is several payments, not one.
     */
    fun snapshotTime(address: String): Long = prefs.getLong("snapat:$address", 0L)
}

/** "Folder · Name" for a saved wallet (just the name when it has no folder). */
fun walletLabel(w: SavedAddress): String = if (w.group.isNotBlank()) "${w.group} · ${w.name}" else w.name

/**
 * Labels by address, for showing who is on the other side of a transfer. Keys are the bare address and
 * "address@network", so the wallet saved for that exact network wins (e.g. your BSC one in a BSC transfer).
 * Your own wallets win over contacts with the same address. The address is its [accountKey]: TON's spellings are one
 * wallet, while on Tron, Solana or Bitcoin capitals matter.
 */
fun nameLabels(saved: List<SavedAddress>): Map<String, String> {
    val out = HashMap<String, String>()
    // Later puts win: contacts first, then your wallets (network-pinned ones before "all networks").
    val order = saved.filter { it.contact } + saved.filter { !it.contact && netOf(it.address) != null } +
        saved.filter { !it.contact && netOf(it.address) == null }
    for (w in order) {
        val raw = accountKey(w.address)
        out[raw] = walletLabel(w)
        netOf(w.address)?.let { out["$raw@${it.lowercase()}"] = walletLabel(w) }
    }
    return out
}

/** Label for [address] on [network] from [nameLabels]. */
fun Map<String, String>.labelFor(address: String, network: String?): String? {
    val raw = accountKey(address)
    return network?.let { this["$raw@${it.lowercase()}"] } ?: this[raw]
}