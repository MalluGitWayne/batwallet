package com.example.walletlookup

import java.math.BigDecimal

/**
 * The account behind a saved address, the same for every way of writing it: 0x… in any case, a TON address as
 * EQ…/UQ… or raw, Bitcoin Cash with or without its prefix. Used to see that two saved wallets are the same money.
 */
fun accountKey(address: String): String {
    val raw = rawAddress(address)
    return when (detect(raw)) {
        AddrType.EVM, AddrType.APTOS -> raw.lowercase()
        AddrType.TON -> tonRawKey(raw) ?: raw
        AddrType.BITCOIN_CASH -> raw.lowercase().removePrefix("bitcoincash:")
        else -> apiAddress(raw)
    }
}

/** "0:ab12…" for any TON spelling (user-friendly forms are base64 of flags, workchain, hash, checksum). */
internal fun tonRawKey(a: String): String? {
    if (a.contains(':')) return a.lowercase()
    val b = tonBytes(a) ?: return null
    return b[1].toInt().toString() + ":" + b.copyOfRange(2, 34).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Both saved addresses cover some of the same balances: one account, and the same network or one for all networks. */
fun overlaps(a: String, b: String): Boolean =
    accountKey(a) == accountKey(b) && (netOf(a) == null || netOf(b) == null || netOf(a) == netOf(b))

/**
 * The saved balances of [wallets], each account and network once: an address saved for all networks and again for
 * BSC holds its BSC money once. Where two copies differ, the newer one counts.
 */
fun distinctResults(wallets: List<SavedAddress>, cached: (String) -> Cached?): List<ChainResult> {
    val out = LinkedHashMap<String, Pair<Long, ChainResult>>()
    for (w in wallets) {
        val c = cached(w.address) ?: continue
        val key = accountKey(w.address)
        for (r in c.results) {
            if (r.error != null) continue
            val k = key + "|" + r.network
            if ((out[k]?.first ?: Long.MIN_VALUE) < c.time) out[k] = c.time to r
        }
    }
    return out.values.map { it.second }
}

/** What [distinctResults] are worth. [incomplete]: a coin's price is missing, so only its network's stablecoins count. */
data class Worth(val usd: BigDecimal, val incomplete: Boolean)

fun worthOf(results: List<ChainResult>): Worth {
    val ok = results.filter { it.error == null }
    return Worth(
        ok.fold(BigDecimal.ZERO) { s, r -> s + (r.usd ?: (r.usdt + r.usdc)) },
        ok.any { it.usd == null && it.active && it.nativeSym.isNotEmpty() },
    )
}

/** What these wallets hold together ([distinctResults], [worthOf]). */
fun worthOf(wallets: List<SavedAddress>, cached: (String) -> Cached?): Worth = worthOf(distinctResults(wallets, cached))

/** Payments in and out over a time span, valued in USDT: totals and how many. */
data class PaymentTotals(val inUsd: BigDecimal, val inCount: Int, val outUsd: BigDecimal, val outCount: Int)

/**
 * Your own wallets' logged payments between [from] and [to] (epoch millis): money in and money out, in USDT (coins
 * at today's price; dust and network fees left out). Exchange wallets count only what came in. Money moved between
 * your own wallets is neither received nor sent ([ownMoves]).
 */
fun paymentTotals(store: Store, from: Long, to: Long): PaymentTotals {
    var inUsd = BigDecimal.ZERO; var outUsd = BigDecimal.ZERO; var ins = 0; var outs = 0
    val mine = store.loadAddresses().filter { !it.contact && !it.archived && knownPlatform(it.address) == null }
    // Archived ones are still yours: money moved to or from them isn't income either.
    val yours = store.loadAddresses().filter { !it.contact && knownPlatform(it.address) == null }
    val ownMove = ownMoves(yours.map { it to store.loadActivity(it.address) })
    for ((w, s) in distinctPayments(mine.map { it to store.loadActivity(it.address) })) {
        if (s.time < from || s.time >= to || isCoinDust(s.amount, s.symbol) || ownMove(w, s)) continue
        val usd = (if (s.symbol.uppercase().startsWith("USD")) s.amount.abs() else transferUsd(s.amount.abs(), s.symbol)) ?: continue
        if (s.amount.signum() > 0) { inUsd += usd; ins++ }
        else if (!w.onExchange && usd >= BigDecimal("0.5")) { outUsd += usd; outs++ }
    }
    return PaymentTotals(inUsd, ins, outUsd, outs)
}

/**
 * Whether a logged payment only moved money between your own wallets ([logs]: all of them): the other side is one of
 * them, or (for coins whose entries don't name it, such as Bitcoin) the same transaction and coin is logged the other
 * way round in another one.
 */
internal fun ownMoves(logs: List<Pair<SavedAddress, List<Seen>>>): (SavedAddress, Seen) -> Boolean {
    val own = logs.mapTo(HashSet()) { accountKey(it.first.address) }
    fun leg(s: Seen, incoming: Boolean) = s.hash?.let { it.lowercase() + "|" + s.symbol.uppercase() + "|" + s.network + "|" + incoming }
    val legs = HashMap<String, MutableSet<String>>()
    for ((w, log) in logs) for (s in log) leg(s, s.amount.signum() > 0)?.let { legs.getOrPut(it) { HashSet() } += accountKey(w.address) }
    return { w, s ->
        val me = accountKey(w.address)
        val other = (if (s.amount.signum() > 0) s.from else s.to)?.let(::accountKey)
        other != null && other != me && other in own ||
            leg(s, s.amount.signum() < 0)?.let { legs[it] }?.any { it != me } == true
    }
}

/** Two wallets for the same address each log a payment when they notice it: at most this far apart. */
private const val SAME_PAYMENT_MS = 20 * 60_000L

/**
 * Every logged payment once, with the wallet it belongs to. Only entries of two different wallets that share an
 * account are ever taken for the same payment; two equal payments in one wallet's log are two payments.
 */
internal fun distinctPayments(logs: List<Pair<SavedAddress, List<Seen>>>): List<Pair<SavedAddress, Seen>> {
    val out = mutableListOf<Pair<SavedAddress, Seen>>()
    for ((_, same) in logs.groupBy { accountKey(it.first.address) }) {
        val kept = mutableListOf<Pair<SavedAddress, Seen>>()
        for ((w, log) in same) {
            // Each payment already kept (from the other wallets) stands for one of this wallet's at most.
            val others = kept.toMutableList()
            for (s in log) {
                val twin = others.indexOfFirst { (_, o) ->
                    o.symbol == s.symbol && o.network == s.network && o.amount.compareTo(s.amount) == 0 &&
                        if (o.hash != null && s.hash != null) o.hash.equals(s.hash, true)
                        else kotlin.math.abs(o.time - s.time) <= SAME_PAYMENT_MS
                }
                if (twin >= 0) others.removeAt(twin) else kept += w to s
            }
        }
        out += kept
    }
    return out
}
