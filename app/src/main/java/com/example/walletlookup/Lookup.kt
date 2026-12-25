package com.example.walletlookup

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Address families the app understands. One address can live on several networks
 * (every 0x… address works on all EVM chains; old 1…/3… Bitcoin addresses also exist on Bitcoin Cash),
 * so a family is looked up on all of its networks and shown as one card.
 */
enum class AddrType(val label: String) {
    EVM("Ethereum & EVM networks"),
    BITCOIN("Bitcoin"),
    BITCOIN_CASH("Bitcoin Cash"),
    LITECOIN("Litecoin"),
    DOGECOIN("Dogecoin"),
    TRON("Tron"),
    SOLANA("Solana"),
    TON("TON"),
    XRP("XRP Ledger"),
    APTOS("Aptos"),
    CARDANO("Cardano"),
    POLKADOT("Polkadot"),
    COSMOS("Cosmos Hub"),
    STELLAR("Stellar"),
    ALGORAND("Algorand"),
    NEAR("NEAR Protocol"),
    TEZOS("Tezos"),
    EOS("EOS"),
    BNB_BEACON("BNB Beacon Chain (BEP2)"),
    LIGHTNING("Bitcoin Lightning"),
}

/** Balances of one address on one network. [chain] is the network name, e.g. "BSC" or "Aptos". */
data class ChainResult(
    val chain: String,
    val rows: List<Pair<String, String>> = emptyList(),
    val active: Boolean = true,
    val error: String? = null,
    val usdt: BigDecimal = BigDecimal.ZERO,
    val usdc: BigDecimal = BigDecimal.ZERO,
    val nativeSym: String = "",
    val native: BigDecimal = BigDecimal.ZERO,
    /** Everything on this network in dollars (stablecoins + native coin), null if the price is unavailable. */
    val usd: BigDecimal? = null,
    /** The balances are known, but whether it was ever used couldn't be checked ([active] only tells the balances). */
    val unsure: Boolean = false,
) {
    /** Network name without the older " · USDT …" suffix that cached results may still carry. */
    val network: String get() = chain.substringBefore(" ·")
}

/**
 * Every balance an address holds, keyed "SYMBOL|Network" (e.g. "USDT|Aptos", "USDC|Solana", "APT|Aptos").
 * Networks that failed to load are left out so they are never mistaken for a change.
 */
suspend fun snapshot(address: String, networks: Set<String>? = null): Snapshot {
    val type = detect(address) ?: return Snapshot(emptyMap(), emptySet())
    val results = lookup(address, type, withPrices = false, networks = networks)
    return Snapshot(balancesOf(results), results.filter { it.error != null }.map { it.network }.toSet())
}

/** An address's balances ([balancesOf]), and the networks that didn't answer. */
data class Snapshot(val balances: Map<String, BigDecimal>, val failed: Set<String>)

/** [results] as "SYMBOL|Network" to amount, without the networks that failed. */
internal fun balancesOf(results: List<ChainResult>): Map<String, BigDecimal> =
    results.filter { it.error == null && it.nativeSym.isNotEmpty() }.flatMap { r ->
        listOf("USDT|${r.network}" to r.usdt, "USDC|${r.network}" to r.usdc, "${r.nativeSym}|${r.network}" to r.native)
    }.toMap()

/** [fresh] results, with a network's last good one from [old] where it failed this time. */
internal fun keepLastGood(fresh: List<ChainResult>, old: List<ChainResult>): List<ChainResult> {
    val had = old.filter { it.error == null }.associateBy { it.chain }
    return fresh.map { r -> if (r.error != null) had[r.chain] ?: r else r }
}

data class WalletTotals(val usdt: BigDecimal, val usd: BigDecimal?)

/** Networks that can't say whether the address was ever used: no answer, or none about its activity. */
internal fun notSure(results: List<ChainResult>): List<String> =
    results.filter { it.error != null || it.unsure && !it.active }.map { it.network }

/** Never used: every network answered, about its activity too, and none shows any. */
internal fun neverUsed(results: List<ChainResult>): Boolean =
    results.isNotEmpty() && notSure(results).isEmpty() && results.none { it.active }

/** A saved lookup result and when it was fetched (epoch millis). */
data class Cached(val results: List<ChainResult>, val time: Long) {
    // Worked out once: it's read for every row, sort comparison and header on each redraw. (Not part of equals.)
    val totals: WalletTotals = totalsOf(results)
}

/** Known to be worth under $1: every network answered, and prices are there. */
internal fun isSmall(c: Cached?): Boolean =
    c != null && c.results.none { it.error != null } && c.totals.usd?.let { it < BigDecimal.ONE } == true

fun totalsOf(results: List<ChainResult>): WalletTotals = WalletTotals(
    results.fold(BigDecimal.ZERO) { s, r -> s + r.usdt },
    if (results.any { it.error == null && it.usd == null && it.active }) null
    else results.fold(BigDecimal.ZERO) { s, r -> s + (r.usd ?: BigDecimal.ZERO) },
)

// ===================== Address detection =====================

/** EIP-155 numbers of the networks the app knows, as payment links name them (ethereum:0x…@56). */
private val CHAIN_IDS = mapOf(
    "1" to "Ethereum", "56" to "BSC", "137" to "Polygon", "42161" to "Arbitrum", "10" to "Optimism", "8453" to "Base",
    "43114" to "Avalanche", "42220" to "Celo", "146" to "Sonic", "61" to "Ethereum Classic",
)
private val LINK_CHAIN = Regex("0x[0-9a-fA-F]{40}@(\\d+)")

/** The chain number in a payment link, or null when it names none. */
private fun linkChainId(raw: String): String? = LINK_CHAIN.find(raw)?.groupValues?.get(1)

private const val B58 = "[1-9A-HJ-NP-Za-km-z]"

/**
 * Turns whatever was pasted or scanned into a bare address: strips payment-URI schemes
 * ("ethereum:", "bitcoin:", "tron:", "ton://transfer/" …), amounts and chain ids, and
 * picks the recipient out of ERC-20 transfer links.
 */
private val URI_RECIPIENT = Regex("[?&]address=([^&]+)")
private val TON_RAW_ADDRESS = Regex("^-?\\d:[0-9a-fA-F]{64}$")
private val URI_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

private const val INVISIBLE = "\u200B\u200C\u200D\u2060\uFEFF"

fun cleanAddress(raw: String): String {
    // Any whitespace (CR/LF, tabs, …) and the invisible characters chats and web pages add (zero-width, BOM).
    var s = raw.filterNot { it.isWhitespace() || it in INVISIBLE }
    // EIP-681 token transfer: ethereum:0xTOKEN@56/transfer?address=0xRECIPIENT&uint256=…
    URI_RECIPIENT.find(s)?.let { if (s.contains("/transfer")) return it.groupValues[1] }
    s = s.removePrefix("ton://transfer/")
    if (!TON_RAW_ADDRESS.matches(s.substringBefore('?')) && URI_SCHEME.containsMatchIn(s)) {
        val scheme = s.substringBefore(':').lowercase()
        s = s.substringAfter(':').removePrefix("//")
        if (scheme in setOf("bitcoincash", "bchtest")) s = "bitcoincash:$s"
    }
    s = s.substringBefore('?')
    if (s.startsWith("pay-0x")) s = s.removePrefix("pay-") // EIP-681: ethereum:pay-0x…
    if (s.startsWith("0x")) s = s.substringBefore('@').substringBefore('/')
    return s
}

// ===================== Network-specific addresses =====================

/** EVM networks a 0x address can be pinned to (shown in the network picker). */
val EVM_PICK = listOf("Ethereum", "BSC", "Polygon", "Arbitrum", "Optimism", "Base", "Avalanche", "Celo", "Sonic",
    "Ethereum Classic", "VeChain")

/**
 * A saved/viewed address may carry one EVM network after an @ (e.g. "0xabc…@BSC") so the same 0x address
 * can be saved separately for BSC and Ethereum. These helpers split that apart.
 */
fun rawAddress(a: String): String = a.trim().substringBefore('@')
fun netOf(a: String): String? = a.substringAfter('@', "").ifEmpty { null }
fun withNet(raw: String, network: String?): String = if (network == null) raw else "$raw@$network"

/** Network label for display: the pinned network, or the address family. */
fun labelOf(a: String): String = netOf(a) ?: detect(a)?.label ?: "Unknown network"

/** Block-explorer page for an address on its network (DeBank for "all EVM networks"). */
fun explorerUrl(a: String): String? {
    val r = rawAddress(a)
    netOf(a)?.let { n ->
        return when (n) {
            "Ethereum" -> "https://etherscan.io/address/$r"
            "BSC" -> "https://bscscan.com/address/$r"
            "Polygon" -> "https://polygonscan.com/address/$r"
            "Arbitrum" -> "https://arbiscan.io/address/$r"
            "Optimism" -> "https://optimistic.etherscan.io/address/$r"
            "Base" -> "https://basescan.org/address/$r"
            "Avalanche" -> "https://snowtrace.io/address/$r"
            "Celo" -> "https://celoscan.io/address/$r"
            "Sonic" -> "https://sonicscan.org/address/$r"
            "Ethereum Classic" -> "https://etc.blockscout.com/address/$r"
            "VeChain" -> "https://vechainstats.com/account/$r"
            else -> "https://debank.com/profile/$r"
        }
    }
    return when (detect(r)) {
        AddrType.EVM -> "https://debank.com/profile/$r"
        AddrType.BITCOIN -> "https://mempool.space/address/$r"
        AddrType.BITCOIN_CASH -> "https://blockchair.com/bitcoin-cash/address/${r.removePrefix("bitcoincash:")}"
        AddrType.LITECOIN -> "https://litecoinspace.org/address/$r"
        AddrType.DOGECOIN -> "https://blockchair.com/dogecoin/address/$r"
        AddrType.TRON -> "https://tronscan.org/#/address/$r"
        AddrType.SOLANA -> "https://solscan.io/account/$r"
        AddrType.TON -> "https://tonviewer.com/$r"
        AddrType.XRP -> "https://livenet.xrpl.org/accounts/$r"
        AddrType.APTOS -> "https://explorer.aptoslabs.com/account/$r?network=mainnet"
        AddrType.CARDANO -> "https://cardanoscan.io/address/$r"
        AddrType.POLKADOT -> "https://polkadot.subscan.io/account/$r"
        AddrType.COSMOS -> "https://www.mintscan.io/cosmos/address/$r"
        AddrType.STELLAR -> "https://stellar.expert/explorer/public/account/$r"
        AddrType.ALGORAND -> "https://allo.info/account/$r"
        AddrType.NEAR -> "https://nearblocks.io/address/$r"
        AddrType.TEZOS -> "https://tzkt.io/$r"
        AddrType.EOS -> "https://bloks.io/account/$r"
        else -> null
    }
}

/** One address pattern: matched against the address as typed, or ([lower]) its lower-case form. */
private class AddrRule(pattern: String, val type: AddrType, val lower: Boolean = false) {
    val regex = Regex(pattern)
}

/**
 * The patterns, in the order they are tried (the first match wins). Built once: [detect] runs for every list row,
 * label and name lookup, and compiling two dozen patterns on each call made long wallet lists stutter.
 */
private val ADDR_RULES = listOf(
    AddrRule("^0x[0-9a-fA-F]{40}$", AddrType.EVM),
    AddrRule("^0x[0-9a-fA-F]{41,64}$", AddrType.APTOS),
    AddrRule("^(bc1)[02-9ac-hj-np-z]{11,87}$", AddrType.BITCOIN, lower = true),
    AddrRule("^[13]$B58{25,33}$", AddrType.BITCOIN),
    AddrRule("^(bitcoincash:)?[qp][02-9ac-hj-np-z]{41}$", AddrType.BITCOIN_CASH, lower = true),
    AddrRule("^ltc1[02-9ac-hj-np-z]{11,87}$", AddrType.LITECOIN, lower = true),
    AddrRule("^[LM]$B58{26,33}$", AddrType.LITECOIN),
    AddrRule("^D$B58{25,33}$", AddrType.DOGECOIN),
    // Dogecoin multisig (P2SH): A… or 9…, 34 characters. Would otherwise be taken for Solana.
    AddrRule("^[9A]$B58{33}$", AddrType.DOGECOIN),
    AddrRule("^T$B58{33}$", AddrType.TRON),
    AddrRule("^r$B58{24,34}$", AddrType.XRP),
    AddrRule("^addr1[02-9ac-hj-np-z]{50,120}$", AddrType.CARDANO, lower = true),
    AddrRule("^cosmos1[02-9ac-hj-np-z]{38,58}$", AddrType.COSMOS, lower = true),
    AddrRule("^bnb1[02-9ac-hj-np-z]{38}$", AddrType.BNB_BEACON, lower = true),
    AddrRule("^G[A-Z2-7]{55}$", AddrType.STELLAR),
    AddrRule("^[A-Z2-7]{58}$", AddrType.ALGORAND),
    AddrRule("^(tz1|tz2|tz3|tz4|KT1)$B58{33}$", AddrType.TEZOS),
    AddrRule("^1$B58{46,47}$", AddrType.POLKADOT),
    // Workchain 0 (EQ/UQ, testnet kQ/0Q) and the masterchain (Ef/Uf, testnet kf/0f).
    AddrRule("^(EQ|UQ|kQ|0Q|Ef|Uf|kf|0f)[A-Za-z0-9_+/-]{46}$", AddrType.TON),
    AddrRule("^-?[0-9]:[0-9a-fA-F]{64}$", AddrType.TON),
    AddrRule("^[0-9a-f]{64}$", AddrType.NEAR),
    AddrRule("^([a-z0-9_-]+\\.)+(near|tg)$", AddrType.NEAR, lower = true),
    AddrRule("^$B58{32,44}$", AddrType.SOLANA),
    AddrRule("^[a-z1-5.]{1,12}$", AddrType.EOS),
)

fun detect(raw: String): AddrType? {
    val a = rawAddress(raw)
    if (a.isEmpty()) return null
    val l = a.lowercase()
    if (l.startsWith("lnbc") || l.startsWith("lnurl") || l.startsWith("lightning:")) return AddrType.LIGHTNING
    return ruleFor(a)?.type
}

private fun ruleFor(a: String): AddrRule? {
    val l = a.lowercase()
    return ADDR_RULES.firstOrNull { it.regex.matches(if (it.lower) l else a) }
}

/** The address as the network's services expect it: lower case for the formats matched case-blind (bech32, cashaddr, NEAR names). */
internal fun apiAddress(raw: String): String {
    val a = rawAddress(raw)
    return if (ruleFor(a)?.lower == true) a.lowercase() else a
}

// ===================== Lookup =====================

suspend fun lookup(
    raw: String,
    type: AddrType,
    withPrices: Boolean = true,
    /** Check just these networks (null = all): the EVM networks, and Bitcoin Cash for a legacy Bitcoin address. */
    networks: Set<String>? = null,
): List<ChainResult> = coroutineScope {
    val a = apiAddress(raw)
    @Suppress("NAME_SHADOWING")
    val networks = netOf(raw)?.let { setOf(it) } ?: networks
    // Prices load at the same time as the balances, not before them: each network is built without prices and
    // priced at the end ([priced]), so a slow price service no longer holds up every balance request.
    val prices = async(Dispatchers.IO) { if (withPrices) prices() else emptyMap() }
    fun job(name: String, block: suspend () -> ChainResult) =
        async(Dispatchers.IO) { safe(name) { block() } }

    val jobs = when (type) {
        AddrType.EVM -> EVM_CHAINS.filter { networks == null || it.name in networks }.map { c -> job(c.name) { evm(c, a) } } +
            (if (networks == null || "VeChain" in networks) listOf(job("VeChain") { vechain(a) }) else emptyList())
        AddrType.BITCOIN -> buildList {
            add(job("Bitcoin") { esplora("Bitcoin", "https://mempool.space/api", "BTC", "bitcoin", a) })
            // Legacy 1…/3… addresses also exist on Bitcoin Cash (unless [networks] leaves it out).
            if (!a.lowercase().startsWith("bc1") && (networks == null || "Bitcoin Cash" in networks)) {
                add(job("Bitcoin Cash") { bch(a) })
            }
        }
        AddrType.BITCOIN_CASH -> listOf(job("Bitcoin Cash") { bch(a) })
        AddrType.LITECOIN -> listOf(job("Litecoin") {
            // litecoinspace.org is sometimes slow; BlockCypher is the backup.
            runCatching {
                esplora("Litecoin", "https://litecoinspace.org/api", "LTC", "litecoin", a)
            }.getOrElse { blockcypher("Litecoin", "ltc", "LTC", "litecoin", a) }
        })
        AddrType.DOGECOIN -> listOf(job("Dogecoin") {
            dogecoin(a)
        })
        AddrType.TRON -> listOf(job("Tron") { tron(a) })
        AddrType.SOLANA -> listOf(job("Solana") { solana(a) })
        AddrType.TON -> listOf(job("TON") { ton(a) })
        AddrType.XRP -> listOf(job("XRP Ledger") { xrp(a) })
        AddrType.APTOS -> listOf(job("Aptos") { aptos(a) })
        AddrType.CARDANO -> listOf(job("Cardano") { cardano(a) })
        AddrType.POLKADOT -> listOf(job("Polkadot") { polkadot(a) })
        AddrType.COSMOS -> listOf(job("Cosmos Hub") { cosmos(a) })
        AddrType.STELLAR -> listOf(job("Stellar") { stellar(a) })
        AddrType.ALGORAND -> listOf(job("Algorand") { algorand(a) })
        AddrType.NEAR -> listOf(job("NEAR") { near(a) })
        AddrType.TEZOS -> listOf(job("Tezos") { tezos(a) })
        AddrType.EOS -> listOf(job("EOS") { eos(a) })
        AddrType.BNB_BEACON -> listOf(job("BNB Beacon Chain") {
            ChainResult("BNB Beacon Chain", listOf("Status" to
                "BNB Beacon Chain (BEP2) was shut down in 2024. Its balances can't be checked anymore."), active = false)
        })
        AddrType.LIGHTNING -> listOf(job("Lightning") {
            ChainResult("Lightning", listOf("Status" to
                "Lightning balances are private, so they can't be looked up from an invoice or address."), active = false)
        })
    }
    val done = jobs.awaitAll()
    val p = prices.await()
    // Networks with balance/activity first, failures last.
    done.map { if (withPrices) priced(it, p) else it }.sortedBy { if (it.error != null) 2 else if (it.active) 0 else 1 }
}

private inline fun safe(chain: String, block: () -> ChainResult): ChainResult =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ChainResult(chain, error = e.message ?: e.javaClass.simpleName)
    }

/**
 * Adds the dollar values to a result [build] made without prices: the "Total value" row, the coin's own row and
 * [ChainResult.usd]. The coin's price is found from its symbol; stablecoins count at $1.
 */
internal fun priced(r: ChainResult, p: Map<String, Double>): ChainResult {
    if (r.error != null || r.nativeSym.isEmpty()) return r
    val price = SYM_GECKO[r.nativeSym]?.let { p[it] }
    val total = worth(r.usdt + r.usdc, r.native, price)
    return r.copy(
        rows = r.rows.map { (label, value) ->
            when (label) {
                "Total value" -> label to money(total)
                r.nativeSym -> label to "${fmt(r.native)} · ${usd(r.native, price)}"
                else -> label to value
            }
        },
        usd = total,
    )
}

/** Builds a result: "Total value", stablecoins, the native coin, then any extra rows. */
private fun build(
    chain: String,
    sym: String,
    gecko: String,
    native: BigDecimal,
    stables: List<Pair<String, BigDecimal>> = emptyList(),
    extra: List<Pair<String, String>> = emptyList(),
    activity: Boolean = false,
): ChainResult {
    val stableSum = stables.fold(BigDecimal.ZERO) { s, x -> s + x.second }
    val total = worth(stableSum, native, null) // priced later ([priced])
    val rows = mutableListOf("Total value" to money(total))
    stables.forEach { (label, v) ->
        if (v.signum() > 0 || label.startsWith("USDT")) rows += label to fmt2(v)
    }
    rows += sym to "${fmt(native)} · ${usd(native, null)}"
    rows += extra
    return ChainResult(
        chain, rows,
        active = native.signum() > 0 || stableSum.signum() > 0 || activity,
        usdt = stables.filter { it.first.startsWith("USDT") }.fold(BigDecimal.ZERO) { s, x -> s + x.second },
        usdc = stables.filter { it.first.startsWith("USDC") }.fold(BigDecimal.ZERO) { s, x -> s + x.second },
        nativeSym = sym, native = native, usd = total,
    )
}

// ---------- EVM networks (public JSON-RPC) ----------

internal data class Token(val symbol: String, val contract: String, val decimals: Int)
internal data class EvmChain(
    val name: String, val rpcs: List<String>, val sym: String, val gecko: String,
    val explorer: String, val tokens: List<Token>,
)

/**
 * Each network with at least two free nodes, asked in turn: one that is down, or refuses a question (publicnode
 * won't say "no such transaction" on BSC, Polygon and Base), doesn't take the network with it.
 */
internal val EVM_CHAINS = listOf(
    EvmChain("Ethereum", listOf("https://ethereum-rpc.publicnode.com", "https://rpc.mevblocker.io"), "ETH", "ethereum", "https://etherscan.io/address/", listOf(
        Token("USDT (ERC20)", "0xdAC17F958D2ee523a2206206994597C13D831ec7", 6),
        Token("USDC (ERC20)", "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48", 6),
    )),
    EvmChain("BSC", listOf("https://bsc-rpc.publicnode.com", "https://bsc-dataseed.bnbchain.org"), "BNB", "binancecoin", "https://bscscan.com/address/", listOf(
        Token("USDT (BEP20)", "0x55d398326f99059fF775485246999027B3197955", 18),
        Token("USDC (BEP20)", "0x8AC76a51cc950d9822D68b83fE1Ad97B32Cd580d", 18),
    )),
    EvmChain("Polygon", listOf("https://polygon-bor-rpc.publicnode.com", "https://1rpc.io/matic", "https://polygon.drpc.org"), "POL", "polygon-ecosystem-token", "https://polygonscan.com/address/", listOf(
        Token("USDT (Polygon)", "0xc2132D05D31c914a87C6611C10748AEb04B58e8F", 6),
        Token("USDC (Polygon)", "0x3c499c542cEF5E3811e1192ce70d8cC03d5c3359", 6),
    )),
    EvmChain("Arbitrum", listOf("https://arbitrum-one-rpc.publicnode.com", "https://arb1.arbitrum.io/rpc"), "ETH", "ethereum", "https://arbiscan.io/address/", listOf(
        Token("USDT (Arbitrum)", "0xFd086bC7CD5C481DCC9C85ebE478A1C0b69FCbb9", 6),
        Token("USDC (Arbitrum)", "0xaf88d065e77c8cC2239327C5EDb3A432268e5831", 6),
    )),
    EvmChain("Optimism", listOf("https://optimism-rpc.publicnode.com", "https://mainnet.optimism.io"), "ETH", "ethereum", "https://optimistic.etherscan.io/address/", listOf(
        // Two USDT contracts, shown as one amount: the older bridged one and USDT0, which replaced it
        // (address from docs.usdt0.to, Deployments).
        Token("USDT (Optimism)", "0x94b008aA00579c1307B0EF2c499aD98a8ce58e58", 6),
        Token("USDT (Optimism)", "0x01bFF41798a0BcF287b996046Ca68b395DbC1071", 6),
        Token("USDC (Optimism)", "0x0b2C639c533813f4Aa9D7837CAf62653d097Ff85", 6),
    )),
    EvmChain("Base", listOf("https://base-rpc.publicnode.com", "https://mainnet.base.org"), "ETH", "ethereum", "https://basescan.org/address/", listOf(
        Token("USDC (Base)", "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913", 6),
    )),
    EvmChain("Avalanche", listOf("https://avalanche-c-chain-rpc.publicnode.com", "https://api.avax.network/ext/bc/C/rpc"), "AVAX", "avalanche-2", "https://snowtrace.io/address/", listOf(
        Token("USDT (Avalanche)", "0x9702230A8Ea53601f5cD2dc00fDBc13d4dF4A8c7", 6),
        Token("USDC (Avalanche)", "0xB97EF9Ef8734C71904D8002F8b6Bc66Dd9c48a6E", 6),
    )),
    EvmChain("Celo", listOf("https://forno.celo.org", "https://celo-rpc.publicnode.com"), "CELO", "celo", "https://celoscan.io/address/", listOf(
        Token("USDT (Celo)", "0x48065fbBE25f71C9282ddf5e1cD6D6A887483D5e", 6),
        Token("USDC (Celo)", "0xcebA9300f2b948710d2653dD7B07f33A8B32118C", 6),
    )),
    EvmChain("Sonic", listOf("https://rpc.soniclabs.com", "https://sonic-rpc.publicnode.com"), "S", "sonic-3", "https://sonicscan.org/address/", listOf(
        Token("USDC (Sonic)", "0x29219dd400f2Bf60E5a23d13Be72B486D4038894", 6),
    )),
    EvmChain("Ethereum Classic", listOf("https://etc.etcdesktop.com", "https://0xrpc.io/etc"), "ETC", "ethereum-classic",
        "https://etc.blockscout.com/address/", emptyList()),
)

private fun evm(c: EvmChain, a: String): ChainResult {
    fun call(id: Int, method: String, params: JSONArray) =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)

    val batch = JSONArray()
        .put(call(1, "eth_getBalance", JSONArray().put(a).put("latest")))
        .put(call(2, "eth_getTransactionCount", JSONArray().put(a).put("latest")))
    val balanceOf = "0x70a08231" + a.removePrefix("0x").lowercase().padStart(64, '0')
    c.tokens.forEachIndexed { i, t ->
        batch.put(call(10 + i, "eth_call", JSONArray().put(JSONObject().put("to", t.contract).put("data", balanceOf)).put("latest")))
    }

    // Each RPC in turn. A node that answers the batch but refuses a call inside it (rate limit, a bad batch) counts
    // as failed too, so the next RPC is asked; only when every RPC fails does this network fail.
    var lastError: Exception? = null
    for (url in c.rpcs) {
        try {
            val resp = JSONArray(http(url, batch.toString()))
            val byId = (0 until resp.length()).map { resp.getJSONObject(it) }.associateBy { it.optInt("id") }
            fun hex(id: Int): BigInteger {
                val r = byId[id] ?: throw IOException("No response from RPC")
                r.optJSONObject("error")?.let { throw IOException(it.optString("message")) }
                val h = r.optString("result").removePrefix("0x")
                // An empty "0x" is a node that couldn't answer (out of step, say), never a balance: zero is "0x0".
                if (h.isEmpty()) throw IOException("Empty answer from RPC")
                return BigInteger(h, 16)
            }
            // A refused token call must fail this network, not read as "0 USDT": the alerts would then see every
            // USDT the wallet holds as sent, and received again on the next check.
            val stables = c.tokens.mapIndexed { i, t -> t.symbol to amount(hex(10 + i), t.decimals) }
                .groupBy({ it.first }, { it.second }).map { (label, held) -> label to held.reduce(BigDecimal::add) }
            val nonce = hex(2)
            val native = amount(hex(1), 18)
            return build(
                c.name, c.sym, c.gecko, native, stables,
                extra = listOf("Transactions sent" to nonce.toString()),
                activity = nonce.signum() > 0,
            )
        } catch (e: Exception) {
            lastError = e
        }
    }
    throw lastError ?: IOException("No response")
}

private fun vechain(a: String): ChainResult {
    val j = JSONObject(http("https://mainnet.vechain.org/accounts/$a"))
    val vet = amount(BigInteger(j.getString("balance").removePrefix("0x").ifEmpty { "0" }, 16), 18)
    val vtho = amount(BigInteger(j.getString("energy").removePrefix("0x").ifEmpty { "0" }, 16), 18)
    return build(
        "VeChain", "VET", "vechain", vet,
        extra = listOf("VTHO (energy)" to fmt(vtho)),
        activity = vtho.signum() > 0,
    )
}

// ---------- Bitcoin / Litecoin (Esplora), Bitcoin Cash (Haskoin), Dogecoin (BlockCypher) ----------

private fun esplora(name: String, base: String, sym: String, gecko: String, a: String): ChainResult {
    val addr = if (a.startsWith("bc1", true) || a.startsWith("ltc1", true)) a.lowercase() else a
    val j = JSONObject(http("$base/address/$addr"))
    val c = j.getJSONObject("chain_stats")
    val m = j.getJSONObject("mempool_stats")
    val received = c.getLong("funded_txo_sum")
    val sent = c.getLong("spent_txo_sum")
    val pending = m.getLong("funded_txo_sum") - m.getLong("spent_txo_sum")
    val txCount = c.getInt("tx_count") + m.getInt("tx_count")
    val extra = mutableListOf(
        "Total received" to "${fmt(amount(BigInteger.valueOf(received), 8))} $sym",
        "Total sent" to "${fmt(amount(BigInteger.valueOf(sent), 8))} $sym",
        "Transactions" to txCount.toString(),
    )
    if (pending != 0L) extra += "Pending" to "${fmt(amount(BigInteger.valueOf(pending), 8))} $sym"
    return build(name, sym, gecko, amount(BigInteger.valueOf(received - sent), 8),
        extra = extra, activity = txCount > 0)
}

private fun bch(a: String): ChainResult {
    val j = JSONObject(http("https://api.haskoin.com/bch/address/${URLEncoder.encode(a, "UTF-8")}/balance"))
    val bal = amount(BigInteger.valueOf(j.getLong("confirmed") + j.optLong("unconfirmed")), 8)
    val txs = j.optInt("txs")
    return build("Bitcoin Cash", "BCH", "bitcoin-cash", bal,
        extra = listOf(
            "Total received" to "${fmt(amount(BigInteger.valueOf(j.optLong("received")), 8))} BCH",
            "Transactions" to txs.toString(),
        ),
        activity = txs > 0)
}

/** Dogecoin answers by address: when, and the balances or the error. */
private val dogeAnswers = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Result<ChainResult>>>()

/**
 * BlockCypher is the only free Dogecoin source and allows 100 requests an hour. One answer is used for 2 minutes, and
 * with more than two Dogecoin wallets for as many minutes as there are: at most 60 an hour, the rest is for history.
 */
private fun dogecoin(a: String): ChainResult {
    val now = System.currentTimeMillis()
    val wallets = dogeAnswers.values.count { now - it.first < Pace.HOUR_MS } + if (dogeAnswers.containsKey(a)) 0 else 1
    dogeAnswers[a]?.takeIf { !freshOnly() && now - it.first < maxOf(2, wallets) * 60_000L }?.let { return it.second.getOrThrow() }
    val answer = runCatching { blockcypher("Dogecoin", "doge", "DOGE", "dogecoin", a) }
    if (answer.exceptionOrNull() !is OutOfTime) dogeAnswers[a] = now to answer
    return answer.getOrThrow()
}

private fun blockcypher(name: String, coin: String, sym: String, gecko: String, a: String): ChainResult {
    val j = JSONObject(http("https://api.blockcypher.com/v1/$coin/main/addrs/$a/balance"))
    val txs = j.getInt("final_n_tx")
    // The confirmed balance, as the main source (esplora) counts it: otherwise a pending payment would come and go
    // as the two sources take turns, and alert "received" then "sent".
    return build(name, sym, gecko, amount(BigInteger.valueOf(j.getLong("balance")), 8),
        extra = listOf(
            "Total received" to "${fmt(amount(BigInteger.valueOf(j.getLong("total_received")), 8))} $sym",
            "Transactions" to txs.toString(),
        ),
        activity = txs > 0)
}

// ---------- Tron (TronGrid) ----------

/** Tether's USDT contracts, used by balances, history, the freeze check and transaction lookup alike. */
internal const val USDT_TRC20 = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"

private fun tron(a: String): ChainResult {
    // TronGrid rate-limits quick bursts; publicnode's Tron node answers the same balances as a backup.
    // An answer without the "data" list is a failure (the backup node is asked); only an empty list means "not activated".
    val data = try {
        JSONObject(http("https://api.trongrid.io/v1/accounts/$a")).optJSONArray("data")
            ?: throw IOException("TronGrid sent no account data")
    } catch (e: Exception) {
        return tronBackup(a)
    }
    if (data.length() == 0) return tronWithoutTrx(a)
    val acc = data.getJSONObject(0)
    var usdt = BigDecimal.ZERO
    acc.optJSONArray("trc20")?.let { list ->
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            if (o.has(USDT_TRC20)) usdt = amount(BigInteger(o.getString(USDT_TRC20)), 6)
        }
    }
    val extra = mutableListOf<Pair<String, String>>()
    if (acc.has("create_time")) extra += "Created" to date(acc.getLong("create_time") / 1000)
    acc.optLong("latest_opration_time").takeIf { it > 0 }?.let { extra += "Last activity" to date(it / 1000) }
    return build("Tron", "TRX", "tron", amount(BigInteger.valueOf(acc.optLong("balance")), 6),
        listOf("USDT (TRC20)" to usdt), extra, activity = true)
}

private const val TRON_NODE = "https://tron-rpc.publicnode.com/wallet"

/**
 * An address that never held TRX has no account on Tron, but can still hold USDT (it is kept in Tether's contract):
 * the contract is asked. When it can't answer, the network fails; the balance never reads as 0.
 */
private fun tronWithoutTrx(a: String): ChainResult {
    val usdt = tronUsdt(a)
    return build("Tron", "TRX", "tron", BigDecimal.ZERO, listOf("USDT (TRC20)" to usdt),
        extra = listOf("Status" to if (usdt.signum() > 0) "Not activated (it needs some TRX before it can send)"
            else "Not activated (no on-chain activity yet)"))
}

private fun tronBackup(a: String): ChainResult {
    val acc = JSONObject(http("$TRON_NODE/getaccount", JSONObject().put("address", a).put("visible", true).toString()))
    // The node answers an unknown account with an empty {}; an "Error" or "code" in the answer is a failed request,
    // never "not activated" (that would read as the wallet's whole balance gone).
    if (acc.has("Error") || acc.has("code")) {
        throw IOException("Tron node error: " + acc.optString("Error").ifEmpty { acc.optString("message", acc.optString("code")) })
    }
    if (acc.length() == 0) return tronWithoutTrx(a)
    if (!acc.has("address")) throw IOException("Unexpected answer from the Tron node")
    val usdt = tronUsdt(a)
    val extra = mutableListOf<Pair<String, String>>()
    if (acc.has("create_time")) extra += "Created" to date(acc.getLong("create_time") / 1000)
    return build("Tron", "TRX", "tron", amount(BigInteger.valueOf(acc.optLong("balance")), 6),
        listOf("USDT (TRC20)" to usdt), extra, activity = true)
}

/** The USDT [a] holds, straight from Tether's contract. Throws when that can't be read. */
private fun tronUsdt(a: String): BigDecimal {
    // USDT: ask the token contract for balanceOf(address); the address goes in as 32 bytes of hex.
    val param = tronHex(a).padStart(64, '0')
    val r = JSONObject(http("$TRON_NODE/triggerconstantcontract", JSONObject().put("owner_address", a).put("contract_address", USDT_TRC20)
        .put("function_selector", "balanceOf(address)").put("parameter", param).put("visible", true).toString()))
    // Only a successful call with a result is a balance: a refused or failed call fails the network, not "0 USDT".
    if (r.has("Error")) throw IOException("Tron node error: " + r.optString("Error"))
    if (r.optJSONObject("result")?.optBoolean("result") != true) {
        throw IOException("Tron node error: " + (r.optJSONObject("result")?.optString("message") ?: "no result"))
    }
    val word = r.optJSONArray("constant_result")?.optString(0).orEmpty().ifEmpty { throw IOException("Tron node sent no USDT balance") }
    return amount(BigInteger(word, 16), 6)
}

// ---------- Solana (public RPC) ----------

/**
 * Solana's free public RPC rate-limits *batched* requests (it answers "Too many requests"), so each call is
 * sent on its own. One failed token call doesn't fail the whole lookup.
 */
internal fun solanaCall(method: String, params: JSONArray): JSONObject {
    val body = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params).toString()
    var last: Exception? = null
    var partial: JSONObject? = null
    // publicnode answers in well under a second; Solana's own public node is slow and often refuses, so it's the backup.
    val nodes = listOf("https://solana-rpc.publicnode.com", "https://api.mainnet-beta.solana.com")
    for ((n, url) in nodes.withIndex()) {
        // A "Too many requests" refusal is asked once more after a short pause before moving on to the backup.
        for (attempt in 0..1) {
            try {
                val r = JSONObject(http(url, body))
                r.optJSONObject("error")?.let { throw IOException(it.optString("message")) }
                // publicnode only keeps about a day of transactions: it answers "none" for older ones and lists only
                // the last day's signatures. Then the backup, which keeps them all, is asked too. If it fails, a
                // missing transaction is an error (not "doesn't exist"), and a short signature list is used as it is.
                if (n < nodes.lastIndex && solanaMaybePruned(method, params, r)) {
                    if (method == "getSignaturesForAddress") partial = r
                    break
                }
                return r
            } catch (e: Exception) {
                last = e
                // http() turns an HTTP 429 into "Rate limited by the API…"; a JSON-RPC refusal says 429 / too many.
                val limited = e.message.orEmpty().let { "429" in it || it.contains("too many", ignoreCase = true) || it.startsWith("Rate limited") }
                if (!limited || attempt == 1 || requestTimeLeft() < 2_000) break
                Thread.sleep(700)
            }
        }
    }
    partial?.let { return it.put(CUT, true) }
    throw last ?: IOException("Solana RPC error")
}

/** Set on a signature list that only covers the last day, because the node that keeps them all didn't answer. */
internal const val CUT = "cut_to_last_day"

/** Whether publicnode's answer may be cut short by its one-day memory: no transaction, or fewer signatures than asked. */
internal fun solanaMaybePruned(method: String, params: JSONArray, r: JSONObject): Boolean = when (method) {
    "getTransaction" -> r.isNull("result")
    "getSignaturesForAddress" -> (r.optJSONArray("result")?.length() ?: 0) < (params.optJSONObject(1)?.optInt("limit", 1000) ?: 1000)
    else -> false
}

private fun solana(a: String): ChainResult {
    val lamports = solanaCall("getBalance", JSONArray().put(a)).getJSONObject("result").getLong("value")
    // A failed token read fails the whole Solana lookup (the last good balances stay), never reads as 0 USDT.
    val tokens = solanaTokenAccounts(a, SOL_STABLES.keys)
    fun token(mint: String): BigDecimal = tokens[mint]?.second ?: BigDecimal.ZERO
    val sigs = runCatching {
        solanaCall("getSignaturesForAddress", JSONArray().put(a).put(JSONObject().put("limit", 1)))
            // Nothing in the last day isn't "never".
            .takeUnless { it.optBoolean(CUT) && it.getJSONArray("result").length() == 0 }?.getJSONArray("result")
    }.getOrNull()
    val extra = mutableListOf<Pair<String, String>>()
    sigs?.takeIf { it.length() > 0 }?.getJSONObject(0)?.optLong("blockTime")?.takeIf { it > 0 }?.let {
        extra += "Last activity" to date(it)
    }
    return build("Solana", "SOL", "solana", amount(BigInteger.valueOf(lamports), 9),
        listOf("USDT (Solana)" to token("Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"),
            "USDC (Solana)" to token("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")),
        extra, activity = sigs != null && sigs.length() > 0).copy(unsure = sigs == null)
}
// ---------- TON (toncenter; tonapi for an account it doesn't know) ----------

internal const val USDT_TON = "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs"
/** [USDT_TON] in the raw form tonapi gives ("0:" + hex), to tell real USDT from lookalike jettons named "USD₮". */
internal const val USDT_TON_RAW = "0:b113a994b5024a16719f69139328eb759596c38a25f59028b146fecdc3621dfe"

/** One TON wallet's balances as read at [at] (epoch millis), or the error the services gave then. */
private class TonState(val at: Long, val nano: BigInteger, val status: String, val usdt: BigInteger, val error: IOException? = null)

/** Your saved TON wallets. toncenter allows 1 request a second but answers for many wallets at once, so they share. */
@Volatile private var tonTogether: List<String> = emptyList()
private val tonStates = HashMap<String, TonState>()
private const val TON_REUSE_MS = 8_000L

/** Says which wallets are about to be asked, so that TON's are asked together (see [tonState]). */
internal fun askTogether(wallets: List<SavedAddress>) {
    tonTogether = wallets.filter { !it.archived }.map { apiAddress(it.address) }.filter { detect(it) == AddrType.TON }
}

private fun tonState(a: String): TonState = synchronized(tonStates) {
    val key = tonRawKey(a) ?: throw IOException("Not a TON address")
    if (!freshOnly()) tonStates[key]?.takeIf { System.currentTimeMillis() - it.at < TON_REUSE_MS }?.let { s -> s.error?.let { throw it }; return s }
    val asked = (listOf(a) + tonTogether).associateBy { tonRawKey(it) ?: it }.entries.take(50).associate { it.key to it.value }
    try {
        fun query(name: String) = asked.values.joinToString("&") { name + "=" + URLEncoder.encode(it, "UTF-8") }
        fun rows(j: JSONObject, list: String, owner: String): Map<String, JSONObject> {
            val arr = j.optJSONArray(list) ?: throw IOException("toncenter sent no $list")
            // A row that can't be matched to a wallet must fail this, never read as a wallet without money.
            return (0 until arr.length()).map { arr.getJSONObject(it) }.associateBy { o ->
                o.optString(owner).takeIf { it.isNotEmpty() }?.let(::tonRawKey) ?: throw IOException("toncenter sent an unknown address")
            }
        }
        val accounts = rows(JSONObject(http("https://toncenter.com/api/v3/accountStates?include_boc=false&" + query("address"))), "accounts", "address")
        val jettons = rows(JSONObject(http("https://toncenter.com/api/v3/jetton/wallets?jetton_address=$USDT_TON&limit=1000&" + query("owner_address"))),
            "jetton_wallets", "owner")
        val now = System.currentTimeMillis()
        for ((k, address) in asked) {
            val usdt = jettons[k]?.let { BigInteger(it.getString("balance")) } ?: BigInteger.ZERO
            // Not in the answer: usually never used. The other service is asked, so it never just reads as empty.
            val acc = accounts[k] ?: if (k != key) continue
                else JSONObject(http("https://tonapi.io/v2/accounts/" + URLEncoder.encode(address, "UTF-8")))
            tonStates[k] = TonState(now, BigInteger(acc.get("balance").toString()), acc.optString("status", "unknown"), usdt)
        }
        return tonStates.getValue(key)
    } catch (e: IOException) {
        // The other wallets asked in the same moment get the same answer instead of more requests.
        if (e !is OutOfTime) for (k in asked.keys) tonStates[k] = TonState(System.currentTimeMillis(), BigInteger.ZERO, "", BigInteger.ZERO, e)
        throw e
    }
}

private fun ton(a: String): ChainResult {
    val s = tonState(a)
    // "uninit" just means the wallet hasn't sent anything yet (TON sets it up on the first send): say that plainly.
    val extra = listOf("Status" to when (s.status) {
        "uninit", "nonexist" -> "Not set up yet (normal until it sends)"
        "active" -> "Active"
        "frozen" -> "Frozen"
        else -> s.status.replaceFirstChar { it.uppercase() }
    })
    return build("TON", "TON", "the-open-network", amount(s.nano, 9), listOf("USDT (TON)" to amount(s.usdt, 6)), extra, activity = s.status == "active")
}

// ---------- XRP Ledger ----------

private fun xrp(a: String): ChainResult {
    val body = JSONObject().put("method", "account_info")
        .put("params", JSONArray().put(JSONObject().put("account", a).put("ledger_index", "validated")))
    val res = JSONObject(http("https://xrplcluster.com/", body.toString())).getJSONObject("result")
    if (res.optString("status") == "error") {
        if (res.optString("error") == "actNotFound") {
            return build("XRP Ledger", "XRP", "ripple", BigDecimal.ZERO,
                extra = listOf("Status" to "Not activated (no on-chain activity yet)"))
        }
        throw IOException(res.optString("error_message", res.optString("error")))
    }
    val d = res.getJSONObject("account_data")
    return build("XRP Ledger", "XRP", "ripple", amount(BigInteger(d.getString("Balance")), 6),
        // Not "Transactions sent": accounts made since 2020 start their Sequence at the ledger number (tens of millions).
        extra = listOf("Account sequence" to d.optLong("Sequence").toString()), activity = true)
}

// ---------- Aptos (official fullnode REST API) ----------

internal const val APTOS_NODE = "https://fullnode.mainnet.aptoslabs.com/v1"
internal const val USDT_APTOS = "0x357b0b74bc833e95a115ad22604854d6b0fca151cecd94111770e5d6ffc9dc2b"

private fun aptos(raw: String): ChainResult {
    val a = "0x" + raw.removePrefix("0x").lowercase().padStart(64, '0')
    fun view(fn: String, type: String, vararg args: String): BigInteger {
        val body = JSONObject().put("function", fn)
            .put("type_arguments", JSONArray().put(type))
            .put("arguments", JSONArray(args.toList()))
        return BigInteger(JSONArray(http("$APTOS_NODE/view", body.toString())).getString(0))
    }
    val usdt = amount(view("0x1::primary_fungible_store::balance", "0x1::fungible_asset::Metadata", a, USDT_APTOS), 6)
    val apt = amount(view("0x1::coin::balance", "0x1::aptos_coin::AptosCoin", a), 8)
    // Null: couldn't be checked. "Not found" is an answer: an account that was never set up.
    val seq = try {
        JSONObject(http("$APTOS_NODE/accounts/$a")).optString("sequence_number", "0")
    } catch (e: Exception) {
        if (e.message?.startsWith("HTTP 404") == true) "0" else null
    }
    return build("Aptos", "APT", "aptos", apt,
        listOf("USDT (Aptos)" to usdt), listOfNotNull(seq?.let { "Transactions sent" to it }),
        activity = seq != null && seq != "0").copy(unsure = seq == null)
}

// ---------- Cardano (Koios) ----------

private fun cardano(a: String): ChainResult {
    val arr = JSONArray(http("https://api.koios.rest/api/v1/address_info",
        JSONObject().put("_addresses", JSONArray().put(a)).toString()))
    val o = if (arr.length() > 0) arr.getJSONObject(0) else null
    val ada = amount(BigInteger(o?.optString("balance")?.ifEmpty { "0" } ?: "0"), 6)
    val extra = mutableListOf<Pair<String, String>>()
    o?.optString("stake_address")?.takeIf { it.isNotBlank() && it != "null" }?.let { extra += "Stake address" to it.take(14) + "…" }
    return build("Cardano", "ADA", "cardano", ada, extra = extra, activity = o != null)
}

// ---------- Polkadot (Parity public Sidecar) ----------

/**
 * Since the 2025 migration most DOT balances live on Asset Hub, while some (older or staking accounts) are still on
 * the relay chain: both are asked and added up. Either one failing fails Polkadot, so a partial total never shows.
 */
private fun polkadot(a: String): ChainResult {
    fun balance(sidecar: String): Pair<BigInteger, BigInteger> {
        val j = JSONObject(http("$sidecar/accounts/$a/balance-info"))
        if (!j.has("free")) throw IOException("Polkadot: no balance in the answer")
        val free = BigInteger(j.optString("free", "0").ifEmpty { "0" })
        val reserved = BigInteger(j.optString("reserved", "0").ifEmpty { "0" })
        return free to reserved
    }
    val (relayFree, relayReserved) = balance("https://polkadot-public-sidecar.parity-chains.parity.io")
    val (hubFree, hubReserved) = balance("https://polkadot-asset-hub-public-sidecar.parity-chains.parity.io")
    val reserved = relayReserved + hubReserved
    val extra = if (reserved.signum() > 0) listOf("Reserved / staked" to "${fmt(amount(reserved, 10))} DOT") else emptyList()
    return build("Polkadot", "DOT", "polkadot", amount(relayFree + hubFree + reserved, 10), extra = extra)
}

// ---------- Cosmos Hub (public LCD) ----------

private fun cosmos(a: String): ChainResult {
    // Pages of 100 denoms in name order: "uatom" comes after any "factory/…" and "ibc/…" ones, so on a wallet full
    // of airdropped tokens it can be on a later page.
    var uatom = BigInteger.ZERO
    var any = false
    var next: String? = null
    for (page in 0 until 10) {
        val url = "https://cosmos-rest.publicnode.com/cosmos/bank/v1beta1/balances/$a" +
            (next?.let { "?pagination.key=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
        val j = JSONObject(http(url))
        val arr = j.getJSONArray("balances")
        if (arr.length() > 0) any = true
        for (i in 0 until arr.length()) {
            val b = arr.getJSONObject(i)
            if (b.getString("denom") == "uatom") uatom = BigInteger(b.getString("amount"))
        }
        if (uatom.signum() > 0) break
        next = j.optJSONObject("pagination")?.optString("next_key")?.takeIf { it.isNotBlank() && it != "null" } ?: break
    }
    return build("Cosmos Hub", "ATOM", "cosmos", amount(uatom, 6),
        activity = any)
}

// ---------- Stellar (Horizon) ----------

/** A "USDT" on Stellar that isn't Tether's. The app once took it for the real one, so it still shows, without a value. */
internal const val FOREIGN_USDT = "USDT (not issued by Tether)"

/**
 * The stablecoins on Stellar: "asset code:issuer" → what the app calls it. USDC is Circle's. USDT0 is the official
 * USDT there (docs.usdt0.to, deployments): a classic asset; its contract CBSJZEIO…26YF is only the network's own
 * wrapper around it, so an account has one balance of it, however it was sent.
 */
private val STELLAR_STABLES = mapOf(
    "USDC:GA5ZSEJYB37JRC5AVCIA5MOP4RHTM335X2KGX3IHOJAPP5RE34K4KZVN" to "USDC",
    "USDT0:GATISXX6BZ6NC7IKQBY37CJD4SOZL3CYZJWXEDG6JVIY4WBS6KXJHN6Q" to "USDT",
    "USDT:GCQTGZQQ5G4PTM2GL7CDIFKUBIPEC52BROAQIAPW53XBRJVN6ZJVTG6V" to FOREIGN_USDT,
)

/** What a Stellar asset is here ("USDC", "USDT", [FOREIGN_USDT]), or null for any other asset, whatever its code. */
internal fun stellarStable(code: String, issuer: String): String? = STELLAR_STABLES["$code:$issuer"]

private fun stellar(a: String): ChainResult {
    val j = try {
        JSONObject(http("https://horizon.stellar.org/accounts/$a"))
    } catch (e: IOException) {
        if (e.message?.startsWith("HTTP 404") == true) {
            return build("Stellar", "XLM", "stellar", BigDecimal.ZERO,
                extra = listOf("Status" to "Not activated (no on-chain activity yet)"))
        }
        throw e
    }
    val balances = j.getJSONArray("balances")
    var xlm = BigDecimal.ZERO
    val stables = mutableListOf<Pair<String, BigDecimal>>()
    val extra = mutableListOf<Pair<String, String>>()
    for (i in 0 until balances.length()) {
        val b = balances.getJSONObject(i)
        if (b.getString("asset_type") == "native") { xlm = BigDecimal(b.getString("balance")); continue }
        // Anyone can issue an asset called USDT or USDC on Stellar: only the real issuers' count.
        val sym = stellarStable(b.optString("asset_code"), b.optString("asset_issuer")) ?: continue
        val held = BigDecimal(b.getString("balance"))
        if (sym != FOREIGN_USDT) stables += "$sym (Stellar)" to held
        else if (held.signum() > 0) extra += sym to fmt2(held)
    }
    return build("Stellar", "XLM", "stellar", xlm, stables, extra, activity = true)
}

// ---------- Algorand (AlgoNode) ----------

private fun algorand(a: String): ChainResult {
    val j = JSONObject(http("https://mainnet-api.algonode.cloud/v2/accounts/$a"))
    val assets = j.optJSONArray("assets") ?: JSONArray()
    fun asset(id: Long): BigDecimal {
        for (i in 0 until assets.length()) {
            val o = assets.getJSONObject(i)
            if (o.optLong("asset-id") == id) return amount(BigInteger.valueOf(o.optLong("amount")), 6)
        }
        return BigDecimal.ZERO
    }
    return build("Algorand", "ALGO", "algorand", amount(BigInteger.valueOf(j.optLong("amount")), 6), listOf("USDT (Algorand)" to asset(312769), "USDC (Algorand)" to asset(31566704)))
}

// ---------- NEAR (FastNEAR public RPC) ----------

private fun near(a: String): ChainResult {
    val rpc = "https://free.rpc.fastnear.com"
    fun query(params: JSONObject) = JSONObject(http(rpc,
        JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "query").put("params", params).toString()))
    val acc = query(JSONObject().put("request_type", "view_account").put("finality", "final").put("account_id", a))
    val err = acc.optJSONObject("error")
    if (err != null || acc.optJSONObject("result") == null) {
        if (acc.toString().contains("does not exist") || acc.toString().contains("UNKNOWN_ACCOUNT")) {
            return build("NEAR", "NEAR", "near", BigDecimal.ZERO,
                extra = listOf("Status" to "Account doesn't exist yet"))
        }
        throw IOException(err?.optString("message") ?: "NEAR RPC error")
    }
    val nearBal = amount(BigInteger(acc.getJSONObject("result").getString("amount")), 24)
    // The node not answering the USDT call fails the network (not "0 USDT", which the alerts would report as money
    // sent). The contract itself answering with an error (no record of this account) is a real 0.
    val usdt = run {
        val args = Base64.encodeToString(JSONObject().put("account_id", a).toString().toByteArray(), Base64.NO_WRAP)
        val r = query(JSONObject().put("request_type", "call_function").put("finality", "final")
            .put("account_id", "usdt.tether-token.near").put("method_name", "ft_balance_of").put("args_base64", args))
        val res = r.getJSONObject("result")
        if (res.has("error")) BigDecimal.ZERO
        else {
            val bytes = res.getJSONArray("result")
            val text = String(ByteArray(bytes.length()) { bytes.getInt(it).toByte() }).trim('"')
            amount(BigInteger(text), 6)
        }
    }
    return build("NEAR", "NEAR", "near", nearBal, listOf("USDT (NEAR)" to usdt), activity = true)
}

// ---------- Tezos (TzKT) ----------

private fun tezos(a: String): ChainResult {
    val j = JSONObject(http("https://api.tzkt.io/v1/accounts/$a"))
    // An empty list is a real 0; a failed request fails the network instead of reading as 0 USDT.
    val usdt = run {
        val arr = JSONArray(http("https://api.tzkt.io/v1/tokens/balances?account=$a&token.contract=KT1XnTn74bUtxHfDtBmm2bGZAQfhPbvKWR8o"))
        if (arr.length() > 0) amount(BigInteger(arr.getJSONObject(0).getString("balance")), 6) else BigDecimal.ZERO
    }
    val txs = j.optInt("numTransactions")
    return build("Tezos", "XTZ", "tezos", amount(BigInteger.valueOf(j.optLong("balance")), 6),
        listOf("USDT (Tezos)" to usdt), listOf("Transactions" to txs.toString()), activity = txs > 0)
}

// ---------- EOS (Greymass public API) ----------

private fun eos(a: String): ChainResult {
    // Read with the whole error body: [http] keeps only its first 150 characters, which can cut off the
    // "unknown key" text. Only that (no such account) means "no account"; any other error fails EOS.
    val (code, text) = request("https://eos.greymass.com/v1/chain/get_account", JSONObject().put("account_name", a).toString())
    if (code !in 200..299) {
        if (code != 429 && isEosUnknownAccount(text)) {
            return ChainResult("EOS", listOf("Status" to "No EOS account with this name"), active = false)
        }
        throw httpError(code, text)
    }
    val j = JSONObject(text)
    val bal = BigDecimal(j.optString("core_liquid_balance", "0 EOS").substringBefore(' ').ifEmpty { "0" })
    val extra = j.optString("created").takeIf { it.isNotBlank() }?.let {
        listOf("Created" to date(Instant.parse(it + "Z").epochSecond))
    } ?: emptyList()
    return build("EOS", "EOS", "eos", bal, extra = extra, activity = true)
}

/** An EOS node's error saying no account has this name (as opposed to the node itself failing). */
internal fun isEosUnknownAccount(errorBody: String): Boolean =
    errorBody.contains("unknown key", ignoreCase = true) ||
        errorBody.contains("account_query_exception", ignoreCase = true) ||
        errorBody.contains("account not found", ignoreCase = true)

// ===================== Lookalikes =====================

/**
 * Address-poisoning guard: a different address that starts and ends like one of your saved wallets.
 * Scammers create such lookalikes so a copied address from history looks right at a glance.
 */
fun lookalike(address: String, saved: List<SavedAddress>): SavedAddress? {
    val a = rawAddress(address)
    if (a.length < 20 || saved.any { rawAddress(it.address).equals(a, ignoreCase = true) }) return null
    val skip = if (a.startsWith("0x")) 2 else 0
    return saved.firstOrNull { s ->
        val b = rawAddress(s.address)
        b.length == a.length &&
            b.drop(skip).take(4).equals(a.drop(skip).take(4), ignoreCase = true) &&
            b.takeLast(4).equals(a.takeLast(4), ignoreCase = true)
    }
}

// ===================== Prices =====================

/** Price keys (CoinGecko ids) mapped to their exchange trading pair. EOS now trades as Vaulta (A). */
private val PAIRS = mapOf(
    "ethereum" to "ETHUSDT", "binancecoin" to "BNBUSDT", "tron" to "TRXUSDT", "aptos" to "APTUSDT",
    "the-open-network" to "TONUSDT", "bitcoin" to "BTCUSDT", "bitcoin-cash" to "BCHUSDT", "litecoin" to "LTCUSDT",
    "dogecoin" to "DOGEUSDT", "solana" to "SOLUSDT", "ripple" to "XRPUSDT", "cardano" to "ADAUSDT",
    "polkadot" to "DOTUSDT", "cosmos" to "ATOMUSDT", "stellar" to "XLMUSDT", "algorand" to "ALGOUSDT",
    "near" to "NEARUSDT", "tezos" to "XTZUSDT", "vechain" to "VETUSDT", "ethereum-classic" to "ETCUSDT",
    "celo" to "CELOUSDT", "avalanche-2" to "AVAXUSDT", "polygon-ecosystem-token" to "POLUSDT",
    "sonic-3" to "SUSDT", "eos" to "AUSDT",
)

@Volatile private var priceCache: Pair<Long, Map<String, Double>>? = null

/** When "last_prices" was last written to the history preferences (it's a big file: not on every refresh). */
@Volatile private var pricesSavedAt = 0L
private const val PRICE_SAVE_EVERY_MS = 15 * 60_000L

/** A usable price: a number that is neither NaN nor infinite (a NaN would break the amounts on screen). */
private fun Double?.usable(): Double? = this?.takeIf { it.isFinite() }

private suspend fun prices(): Map<String, Double> {
    // Reuse prices for 30 s so several lookups in a row don't hit the exchanges again.
    priceCache?.let { (t, m) -> if (System.currentTimeMillis() - t < 30_000 && m.size >= PAIRS.size - 2) return m }
    val out = mutableMapOf<String, Double>()
    fun missing() = PAIRS.filterKeys { it !in out }

    // CoinMarketCap first, then the exchanges, then CoinGecko for anything still missing.
    cmcQuotes().forEach { (id, q) -> q.first.usable()?.let { out[id] = it } }
    if (missing().isNotEmpty()) runCatching {
        val arr = JSONArray(http("https://api.binance.com/api/v3/ticker/price"))
        val bySymbol = (0 until arr.length()).associate { arr.getJSONObject(it).let { o -> o.getString("symbol") to o.getString("price") } }
        missing().forEach { (id, pair) -> bySymbol[pair]?.toDoubleOrNull().usable()?.let { out[id] = it } }
    }
    if (missing().isNotEmpty()) runCatching {
        val list = JSONObject(http("https://api.bybit.com/v5/market/tickers?category=spot"))
            .getJSONObject("result").getJSONArray("list")
        val bySymbol = (0 until list.length()).associate { list.getJSONObject(it).let { o -> o.getString("symbol") to o.optString("lastPrice") } }
        missing().forEach { (id, pair) -> bySymbol[pair]?.toDoubleOrNull().usable()?.let { out[id] = it } }
    }
    if (missing().isNotEmpty()) runCatching {
        val j = JSONObject(http("https://api.coingecko.com/api/v3/simple/price?vs_currencies=usd&ids=" + missing().keys.joinToString(",")))
        // A coin CoinGecko doesn't price comes back without "usd" (optDouble's NaN): left out, never cached as NaN.
        j.keys().forEach { k -> j.optJSONObject(k)?.optDouble("usd").usable()?.let { out[k] = it } }
    }
    if (out.isNotEmpty()) {
        val now = System.currentTimeMillis()
        priceCache = now to out.toMap()
        // Kept, so transfer values show right away next time the app opens (before prices are fetched again).
        // At most every 15 minutes: the history preferences are big and rewritten whole on each save.
        val prefs = historyPrefs
        if (prefs != null && now - pricesSavedAt >= PRICE_SAVE_EVERY_MS) {
            pricesSavedAt = now
            runCatching { prefs.edit().putString("last_prices", JSONObject(out.toMap()).toString()).apply() }
        }
    }
    return out
}

/** The latest known coin prices (USD): this session's, else the ones saved last time. */
private fun knownPrices(): Map<String, Double> = priceCache?.second ?: savedPrices ?: runCatching {
    // Without the file (not set up yet) nothing is remembered, so it's read once it is there.
    val j = JSONObject((historyPrefs ?: return emptyMap()).getString("last_prices", null) ?: "{}")
    j.keys().asSequence().associateWith { j.getDouble(it) }.filterValues { it.isFinite() }
}.getOrDefault(emptyMap()).also { savedPrices = it }

/** The prices saved last time, read once: this is asked for every row on screen until fresh prices arrive. */
@Volatile private var savedPrices: Map<String, Double>? = null

/**
 * How long a payment without details may still be matched: coins (BNB, ETH, SOL…) only in the first minutes, so an
 * hour; stablecoins and TRX (searchable later) a day.
 */
fun detailsWindowMs(symbol: String): Long =
    if (symbol.uppercase().startsWith("USD") || symbol.equals("TRX", true)) 86_400_000L else 3_600_000L

/** A coin move worth less than a cent (fee change, the TON that comes back with a jetton transfer): not a payment. */
fun isCoinDust(amount: BigDecimal, symbol: String): Boolean =
    !symbol.uppercase().startsWith("USD") && (transferUsd(amount.abs(), symbol)?.let { it < BigDecimal("0.01") } ?: false)

/** A transfer's value in USD: stablecoins at face value, coins at the latest known price; null without a price. */
fun transferUsd(amount: BigDecimal, symbol: String): BigDecimal? {
    if (symbol == FOREIGN_USDT) return null
    val sym = symbol.uppercase()
    if (sym.startsWith("USD") || sym == "DAI") return amount
    val price = knownPrices()[SYM_GECKO[sym] ?: return null] ?: return null
    return amount.multiply(BigDecimal.valueOf(price))
}

/**
 * How lists show a transfer: its value in your chosen currency ("3.05 USDT", "$3.05"), so every row reads the same.
 * The coin amount ("9.2636 TRX") is on the transaction's own page; it's only used here while no price is known.
 */
fun transferValue(amount: BigDecimal, symbol: String): String {
    val usd = transferUsd(amount, symbol)
        ?: return (if (symbol.uppercase().startsWith("USD")) fmt2(amount) else fmt(amount)) + " " + (if (symbol == FOREIGN_USDT) tr(symbol) else symbol)
    // Tiny moves (fees, dust) read "< 0.01 USDT" rather than a misleading "0.00 USDT". (A rate that never loaded
    // is treated as 1, so this can't divide by zero.)
    val rate = fiatRate.takeIf { it > 0 } ?: 1.0
    val cent = BigDecimal("0.01").divide(BigDecimal.valueOf(rate), 8, java.math.RoundingMode.HALF_UP)
    return if (usd.signum() > 0 && usd < cent) "< " + money(cent) else money(usd)
}

/** CoinMarketCap ids for every coin the app prices (keyed by the CoinGecko-style ids used elsewhere). */
private val CMC_IDS = mapOf(
    "bitcoin" to 1, "ethereum" to 1027, "binancecoin" to 1839, "tron" to 1958, "aptos" to 21794,
    "the-open-network" to 11419, "bitcoin-cash" to 1831, "litecoin" to 2, "dogecoin" to 74, "solana" to 5426,
    "ripple" to 52, "cardano" to 2010, "polkadot" to 6636, "cosmos" to 3794, "stellar" to 512, "algorand" to 4030,
    "near" to 6535, "tezos" to 2011, "vechain" to 3077, "ethereum-classic" to 1321, "celo" to 5567,
    "avalanche-2" to 5805, "polygon-ecosystem-token" to 28321, "sonic-3" to 32684, "eos" to 1765,
)

/** CoinMarketCap's last answer (price and 24h change per coin) and when it was fetched. */
@Volatile private var quotesCache: Pair<Long, Map<String, Pair<Double, Double>>>? = null
private val quotesLock = Mutex()

/**
 * Price and 24h change per coin from CoinMarketCap, shared by [prices] and [changes24h]: one request every 30 s at
 * most, and callers arriving together wait for the same request. Empty when CoinMarketCap didn't answer (the other
 * price sources are asked then); never throws, except to cancel.
 */
private suspend fun cmcQuotes(): Map<String, Pair<Double, Double>> = quotesLock.withLock {
    quotesCache?.let { (t, m) -> if (System.currentTimeMillis() - t < 30_000) return@withLock m }
    // A failed request is remembered for the 30 s as well (empty), so callers don't retry it one after another.
    // Except one that failed inside a background search's budget: its short timeouts aren't the app's, so the
    // screens would otherwise go without CoinMarketCap for 30 s because of them.
    val fresh = runCatching { fetchCmcQuotes() }.getOrDefault(emptyMap())
    if (fresh.isNotEmpty() || currentRequestBudget() == null) quotesCache = System.currentTimeMillis() to fresh
    fresh
}

/** Price and 24h change per coin from CoinMarketCap's public data feed (no API key needed). */
private fun fetchCmcQuotes(): Map<String, Pair<Double, Double>> {
    val byCmc = CMC_IDS.entries.associate { (k, v) -> v to k }
    val j = JSONObject(http("https://api.coinmarketcap.com/data-api/v3/cryptocurrency/quote/latest?id=" + CMC_IDS.values.joinToString(",")))
    val arr = j.getJSONArray("data")
    val out = mutableMapOf<String, Pair<Double, Double>>()
    for (i in 0 until arr.length()) {
        val o = arr.getJSONObject(i)
        val key = byCmc[o.getInt("id")] ?: continue
        val q = o.getJSONArray("quotes").getJSONObject(0)
        val price = q.optDouble("price")
        if (price.isFinite()) out[key] = price to q.optDouble("percentChange24h", 0.0).let { if (it.isFinite()) it else 0.0 }
    }
    return out
}

// ===================== Today's change =====================

private val SYM_GECKO = mapOf(
    "ETH" to "ethereum", "BNB" to "binancecoin", "POL" to "polygon-ecosystem-token", "AVAX" to "avalanche-2",
    "CELO" to "celo", "S" to "sonic-3", "ETC" to "ethereum-classic", "VET" to "vechain", "BTC" to "bitcoin",
    "BCH" to "bitcoin-cash", "LTC" to "litecoin", "DOGE" to "dogecoin", "TRX" to "tron", "SOL" to "solana",
    "TON" to "the-open-network", "XRP" to "ripple", "APT" to "aptos", "ADA" to "cardano", "DOT" to "polkadot",
    "ATOM" to "cosmos", "XLM" to "stellar", "ALGO" to "algorand", "NEAR" to "near", "XTZ" to "tezos", "EOS" to "eos",
)

data class DayChange(val usd: BigDecimal, val percent: Double)

@Volatile private var changeCache: Pair<Long, Map<String, Double>>? = null

/** 24-hour price change in percent per coin (CoinMarketCap; Binance, then CoinGecko for anything missing). */
private suspend fun changes24h(): Map<String, Double> {
    changeCache?.let { (t, m) -> if (System.currentTimeMillis() - t < 120_000) return m }
    val out = mutableMapOf<String, Double>()
    cmcQuotes().forEach { (id, q) -> out[id] = q.second }
    if (out.size < PAIRS.size) runCatching {
        val symbols = JSONArray(PAIRS.values.toList()).toString()
        val arr = JSONArray(http("https://api.binance.com/api/v3/ticker/24hr?symbols=" + URLEncoder.encode(symbols, "UTF-8")))
        val bySymbol = (0 until arr.length()).associate { arr.getJSONObject(it).let { o -> o.getString("symbol") to o.optString("priceChangePercent") } }
        PAIRS.forEach { (id, pair) -> bySymbol[pair]?.toDoubleOrNull().usable()?.let { out[id] = it } }
    }
    if (out.size < PAIRS.size) runCatching {
        val missing = PAIRS.keys.filter { it !in out }
        val j = JSONObject(http("https://api.coingecko.com/api/v3/simple/price?vs_currencies=usd&include_24hr_change=true&ids=" + missing.joinToString(",")))
        j.keys().forEach { k -> j.optJSONObject(k)?.optDouble("usd_24h_change").usable()?.let { out[k] = it } }
    }
    if (out.isNotEmpty()) changeCache = System.currentTimeMillis() to out.toMap()
    return out
}

/**
 * How much the total of [results] moved over the last 24 hours. Stablecoins count as unchanged. "Now" is the
 * stablecoins plus each coin at today's price (the same price the change is worked out at), not the value saved with
 * the results, which may be from an older price.
 */
suspend fun dayChange(results: List<ChainResult>): DayChange? = withContext(Dispatchers.IO) {
    val pct = changes24h()
    if (pct.isEmpty()) return@withContext null
    val p = prices()
    var now = BigDecimal.ZERO
    var delta = BigDecimal.ZERO
    for (r in results) {
        if (r.error != null) continue
        val stables = r.usdt + r.usdc
        if (r.native.signum() == 0) {
            now += stables
            continue
        }
        val g = SYM_GECKO[r.nativeSym]
        val price = g?.let { p[it] }
        if (g == null || price == null) {
            // No price today: its saved value (if any) counts, with no change.
            now += r.usd ?: stables
            continue
        }
        val nativeNow = r.native.multiply(BigDecimal.valueOf(price))
        now += stables + nativeNow
        val c = pct[g] ?: continue
        delta += nativeNow.multiply(BigDecimal.valueOf(c / (100 + c)))
    }
    val before = now - delta
    if (now.signum() <= 0 || before.signum() <= 0) null
    else DayChange(delta, delta.toDouble() / before.toDouble() * 100)
}

// ===================== Helpers =====================

/**
 * Keeps requests to one free service within its limits: at least [gapMs] apart, and at most so many ([limits]) in a
 * stretch of time (millis). Each request books the next free slot and waits for it; when that would take longer than
 * the work has time for, it fails at once, without a request. Of an hour's or a day's requests a quarter is kept for
 * the payment checks, so opening the app many times can't use them up.
 */
internal class Pace(private val gapMs: Long, private vararg val limits: Pair<Int, Long>) {
    private var next = 0L
    private val booked = ArrayDeque<Long>()

    fun waitTurn() {
        val wait = synchronized(this) {
            val now = System.currentTimeMillis()
            val longest = limits.maxOfOrNull { it.second } ?: 0L
            while (booked.isNotEmpty() && booked.first() <= now - longest) booked.removeFirst()
            var slot = maxOf(now, next)
            for ((count, span) in limits) {
                val mine = if (span >= HOUR_MS && currentRequestBudget() == null) count * 3 / 4 else count
                if (booked.size >= mine) slot = maxOf(slot, booked[booked.size - mine] + span)
            }
            if (slot - now > minOf(requestTimeLeft(now) - 500, MAX_WAIT_MS)) throw IOException("Rate limited by the API, try again in a minute")
            next = slot + gapMs
            if (limits.isNotEmpty()) booked += slot
            slot - now
        }
        if (wait > 0) Thread.sleep(wait)
    }

    companion object {
        private const val MAX_WAIT_MS = 30_000L
        const val HOUR_MS = 3_600_000L
    }
}

/**
 * The free limits without a key, from the services' own pages, with a little room: tonapi 1 request per 4 seconds,
 * toncenter 1 per second, BlockCypher 3 per second and 100 an hour.
 */
private val PACES = mapOf(
    "https://tonapi.io/" to Pace(4_200), "https://toncenter.com/" to Pace(1_100),
    "https://api.blockcypher.com/" to Pace(400, 95 to Pace.HOUR_MS),
)

internal fun http(url: String, body: String? = null, headers: Map<String, String> = emptyMap()): String {
    val tron = url.startsWith("https://api.trongrid.io/")
    // TronGrid refused a moment ago (it then suspends the phone for about 30 seconds): don't ask again yet.
    if (tron && System.currentTimeMillis() < tronBlockedUntil) throw IOException("Rate limited by the API, try again in a minute")
    val pace = PACES.entries.firstOrNull { url.startsWith(it.key) }?.value
    if (pace != null) {
        pace.waitTurn()
        val first = request(url, body, headers)
        if (first.first in 200..299) return first.second
        if (first.first != 429) throw httpError(first.first, first.second)
        // Refused all the same (another app on this connection, say): once more, on its next turn.
        pace.waitTurn()
    }
    val (code, text) = request(url, body, if (tron && tronGridKey.isNotBlank()) headers + ("TRON-PRO-API-KEY" to tronGridKey) else headers)
    if (code !in 200..299) {
        // TronGrid says "too busy" as 403 or 503 as well as 429.
        if (tron && code in setOf(403, 429, 503)) {
            tronBlockedUntil = System.currentTimeMillis() + 60_000
            throw IOException("Rate limited by the API, try again in a minute")
        }
        throw httpError(code, text)
    }
    return text
}

/** Until when TronGrid isn't asked again after refusing (see [http]). */
@Volatile private var tronBlockedUntil = 0L

/** The error [http] throws for a failed status: "Rate limited…" for 429, else "HTTP <code> <start of the body>". */
private fun httpError(code: Int, text: String): IOException =
    IOException(if (code == 429) "Rate limited by the API, try again in a minute" else "HTTP $code ${text.take(150)}")

/** Sends a request (POST when [body] is given) and returns the status code and the whole answer, error bodies too. */
/**
 * A time budget for a piece of background work: short request timeouts, trimmed to what's left of [deadline] (epoch
 * millis), and no request starts once it's spent. Carried along with the work, also into the parallel requests it
 * starts (see [withRequestBudget]). A coroutine time limit alone can't stop a request that is already waiting on a
 * slow node: the request has to stop itself.
 */
internal class RequestBudget(val deadline: Long, val fresh: Boolean = false, val connectMs: Int = 4_000, val readMs: Int = 6_000)

private val requestBudget = ThreadLocal<RequestBudget>()

/** A request that wasn't made, or was cut off, because its budget's time was up. Reads as "took too long". */
internal class OutOfTime : java.net.SocketTimeoutException("Out of time for this search")

/** Milliseconds left in the budget the current work runs in; Long.MAX_VALUE outside one. */
internal fun requestTimeLeft(now: Long = System.currentTimeMillis()): Long =
    requestBudget.get()?.let { it.deadline - now } ?: Long.MAX_VALUE

/** Whether the current work wants a new answer from the service, not one the app got a moment ago. */
internal fun freshOnly(): Boolean = requestBudget.get()?.fresh == true

/** The budget the current work runs in, to hand on to threads that don't carry it themselves (a thread pool's). */
internal fun currentRequestBudget(): RequestBudget? = requestBudget.get()

/** Runs [block] on this thread within [budget] (null: none), e.g. a pool task started by budgeted work. */
internal fun <T> inRequestBudget(budget: RequestBudget?, block: () -> T): T {
    if (budget == null) return block()
    val before = requestBudget.get()
    requestBudget.set(budget)
    try {
        return block()
    } finally {
        if (before == null) requestBudget.remove() else requestBudget.set(before)
    }
}

/**
 * Connect and read timeouts for the next request: the normal 15 s / 20 s, or inside a [RequestBudget] its short ones,
 * never past its deadline. Throws [OutOfTime] when the budget is already spent, so a chain of requests (a block
 * search, a history with several sources) ends there instead of carrying on past its time.
 */
internal fun requestTimeouts(now: Long = System.currentTimeMillis()): Pair<Int, Int> {
    val b = requestBudget.get() ?: return 15_000 to 20_000
    val left = b.deadline - now
    if (left <= 0) throw OutOfTime()
    return minOf(b.connectMs.toLong(), left).toInt() to minOf(b.readMs.toLong(), left).toInt()
}

/**
 * Runs [block] within a time budget of [budgetMs]: every request inside it (on any thread it moves to) uses short
 * timeouts and none runs past the end. Null when the time ran out first. [fresh]: see [freshOnly].
 */
internal suspend fun <T> withRequestBudget(budgetMs: Long, fresh: Boolean = false, block: suspend () -> T): T? {
    val budget = RequestBudget(System.currentTimeMillis() + budgetMs, fresh)
    // The extra second is only a backstop: each request already ends itself at the deadline (see [request]).
    return kotlinx.coroutines.withTimeoutOrNull(budgetMs + 1_000) {
        withContext(requestBudget.asContextElement(budget)) { block() }
    }
}

/**
 * Closes a budgeted request's connection when its deadline comes. The connect and read timeouts each fit in the time
 * left, but together (and a read timeout applies to every read of a slow answer) they could still run past it;
 * closing the connection makes the waiting read fail at once.
 */
private val requestDeadlines = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
    Thread(r, "request-deadlines").apply { isDaemon = true }
}

private fun request(url: String, body: String? = null, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
    val budget = requestBudget.get()
    val (connectMs, readMs) = requestTimeouts()
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = connectMs
    c.readTimeout = readMs
    c.setRequestProperty("Accept", "application/json")
    c.setRequestProperty("User-Agent", "Batwallet/1.0")
    headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
    val cut = budget?.let { b ->
        requestDeadlines.schedule({ runCatching { c.disconnect() } },
            (b.deadline - System.currentTimeMillis()).coerceAtLeast(0), java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    try {
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        return code to text
    } catch (e: IOException) {
        // Cut off at the deadline (or failed just as it came): out of time, not a broken service.
        if (budget != null && System.currentTimeMillis() >= budget.deadline) throw OutOfTime()
        throw e
    } finally {
        cut?.cancel(false)
        c.disconnect()
    }
}

internal fun amount(units: BigInteger, decimals: Int): BigDecimal = BigDecimal(units, decimals)

/** Coin amounts: 4 decimals from 1 upwards, up to 6 for small amounts (so 0.0017 BNB doesn't show as 0). */
fun fmt(v: BigDecimal): String {
    val decimals = if (v.abs() >= BigDecimal.ONE) 4 else 6
    val scaled = v.setScale(minOf(v.scale().coerceAtLeast(0), decimals), RoundingMode.DOWN).stripTrailingZeros()
    return (if (decimals == 4) coin4 else coin6).get()!!.format(scaled)
}

// Number formats are made once per thread (they aren't thread-safe) instead of for every amount on screen.
private val coin4 = ThreadLocal.withInitial { NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 4 } }
private val coin6 = ThreadLocal.withInitial { NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 6 } }
private val stable2 = ThreadLocal.withInitial { NumberFormat.getNumberInstance(Locale.US).apply { minimumFractionDigits = 2; maximumFractionDigits = 2 } }
private val fiatFormats = ThreadLocal.withInitial { HashMap<Fiat, NumberFormat>() }

/** Stablecoin amounts: always exactly 2 decimals, e.g. 15.71. */
fun fmt2(v: BigDecimal): String = stable2.get()!!.format(v.setScale(2, RoundingMode.HALF_UP))

/** Stablecoins (worth $1) plus the native coin at its price; null when the price is unknown. */
private fun worth(stable: BigDecimal, native: BigDecimal, price: Double?): BigDecimal? = when {
    price != null && !price.isNaN() -> stable + native.multiply(BigDecimal.valueOf(price))
    native.signum() == 0 -> stable
    else -> null
}

// ===================== Display currency =====================

/** Currencies the app can show values in. Prices are fetched in USD and converted. */
enum class Fiat(val code: String, val locale: Locale, val label: String) {
    /** The main one: values shown as USDT (stablecoins count 1:1, coins at their USDT price). */
    USDT("USDT", Locale.US, "Tether (USDT)"),
    USD("USD", Locale.US, "US dollar ($)"),
    INR("INR", Locale("en", "IN"), "Indian rupee (₹)"),
    EUR("EUR", Locale("en", "IE"), "Euro (€)"),
    GBP("GBP", Locale.UK, "British pound (£)"),
    AED("AED", Locale("en", "AE"), "UAE dirham (AED)"),
    AZN("AZN", Locale("az", "AZ"), "Azerbaijani manat (₼)"),
    RUB("RUB", Locale("ru", "RU"), "Russian ruble (₽)"),
}

// Compose state, so every amount on screen updates when the currency changes.
var fiat: Fiat by androidx.compose.runtime.mutableStateOf(Fiat.USD)
var fiatRate: Double by androidx.compose.runtime.mutableStateOf(1.0)

/** USD → [code] exchange rate (open.er-api.com, free, no key). */
fun fetchFiatRate(code: String): Double? = runCatching {
    if (code == "USD" || code == "USDT") 1.0
    else JSONObject(http("https://open.er-api.com/v6/latest/USD")).getJSONObject("rates").getDouble(code)
}.getOrNull()

private fun fiatFormat(usd: BigDecimal): String {
    val f = fiat
    // USDT isn't an official currency code: shown as "1,234.56 USDT".
    if (f == Fiat.USDT) return fmt2(usd) + " USDT"
    val nf = fiatFormats.get()!!.getOrPut(f) { NumberFormat.getCurrencyInstance(f.locale).apply { currency = java.util.Currency.getInstance(f.code) } }
    return nf.format(usd.multiply(BigDecimal.valueOf(fiatRate)))
}

fun money(v: BigDecimal?): String = if (v == null) "price unavailable" else fiatFormat(v)

private fun usd(v: BigDecimal, price: Double?): String {
    if (price == null || price.isNaN()) return "price unavailable"
    return fiatFormat(v.multiply(BigDecimal.valueOf(price)))
}

private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.US).withZone(ZoneId.systemDefault())
fun date(epochSeconds: Long): String = DATE.format(Instant.ofEpochSecond(epochSeconds))

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US).withZone(ZoneId.systemDefault())
private val DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneId.systemDefault())

/** Short date for lists: "Today 23:19", "Yesterday 09:12", "26 Oct" (or "26 Oct 2025" for other years). */
fun shortDate(epochSeconds: Long): String {
    val zone = ZoneId.systemDefault()
    val instant = Instant.ofEpochSecond(epochSeconds)
    val day = instant.atZone(zone).toLocalDate()
    val today = java.time.LocalDate.now(zone)
    return when {
        day == today -> tr("Today") + " " + TIME.format(instant)
        day == today.minusDays(1) -> tr("Yesterday") + " " + TIME.format(instant)
        day.year == today.year -> DAY.format(instant)
        else -> DAY_YEAR.format(instant)
    }
}

/** Saved wallets and contacts, used to flag lookalike addresses in history (kept current by the app). */
@Volatile var lookalikeSource: List<SavedAddress> = emptyList()

/** A transfer address that imitates one of yours (same start and end, different middle). */
fun lookalikeOf(address: String): SavedAddress? = lookalike(address, lookalikeSource)

// ===================== Smart paste / text scan =====================

private val NOT_ALNUM = Regex("[^a-z0-9]+")

/** Words that name a network, in the order they are tried (the first match wins). */
private val NETWORK_HINTS = listOf(
    Regex(" (bep20|bep 20|bsc|bnb smart chain|binance smart chain|bnb chain) ") to "BSC",
    Regex(" (erc20|erc 20|ethereum|eth mainnet) ") to "Ethereum",
    Regex(" (polygon|matic|pol) ") to "Polygon",
    Regex(" (arbitrum|arb) ") to "Arbitrum",
    Regex(" (optimism|op mainnet) ") to "Optimism",
    Regex(" (avalanche|avax|avax c) ") to "Avalanche",
    Regex(" base (network|chain|mainnet) |\\bon base\\b") to "Base",
)

/** Network named in a message ("USDT BEP20", "send on Polygon"), used to pick the network for a 0x address. */
fun networkHint(text: String): String? {
    val t = " " + text.lowercase().replace(NOT_ALNUM, " ") + " "
    return NETWORK_HINTS.firstOrNull { it.first.containsMatchIn(t) }?.second
}

/** Common camera mix-ups inside hex addresses (O → 0, l / I → 1); base58 addresses are left alone. */
private fun fixHex(token: String): String =
    if (token.startsWith("0x") && (token.length == 42 || token.length == 66)) "0x" + token.drop(2).replace('O', '0').replace('o', '0')
        .replace('l', '1').replace('I', '1') else token

/**
 * Wallet addresses found anywhere in a piece of text (a chat message, a web page, text read from a photo).
 * A 0x address gets the network the text names, if any. Words that only look like addresses on networks with
 * free-form names (EOS accounts, NEAR names) are ignored here, so normal words never count.
 */
private val LINE_BREAK = Regex("\\s*\\n\\s*")
private val WORD_BREAK = Regex("[\\s,;()\\[\\]{}<>\"'`|]+")

fun extractAddresses(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val hint = networkHint(text)
    // The addresses in a text, with their type. A word that contains an address of [skip] of another type is passed over.
    fun scan(v: String, skip: List<Pair<String, AddrType>> = emptyList()): List<Pair<String, AddrType>> = v.split(WORD_BREAK).mapNotNull { raw ->
        val token = fixHex(cleanAddress(raw.trim().trimEnd('.', ':', '!', '?')))
        val type = detect(token) ?: return@mapNotNull null
        if (type == AddrType.EOS || type == AddrType.LIGHTNING) return@mapNotNull null
        if (type == AddrType.NEAR && !token.contains('.')) return@mapNotNull null // 64-hex is far more often a transaction ID
        if (skip.any { (a, t) -> t != type && token.contains(a, ignoreCase = true) }) return@mapNotNull null
        token to type
    }
    // The network a payment link names itself (@56) goes before what the words around it say ("ethereum:" is only the
    // link's scheme). A number of a network the app doesn't know leaves the choice to you.
    val linked = text.split(WORD_BREAK).mapNotNull { w -> linkChainId(w)?.let { rawAddress(cleanAddress(w)).lowercase() to CHAIN_IDS[it] } }.toMap()
    val firstPass = scan(text)
    // Addresses are sometimes split over two lines (in photos and narrow chats): try the text joined up too. Joining
    // also glues a whole address to the next line's first word ("T…HHL" + "thanks" reads like a Solana address), so
    // a joined word that contains an address of another type found above is skipped. One of the same type is kept:
    // the first half of a split bc1… address is itself a valid-looking bc1 address, and the joined one is the real
    // address, so both are offered and the person picks.
    val joined = scan(text.replace(LINE_BREAK, ""), skip = firstPass)
    val found = LinkedHashSet<String>()
    for ((token, type) in firstPass + joined) {
        found += if (type == AddrType.EVM) withNet(token, if (token.lowercase() in linked) linked[token.lowercase()] else hint) else token
    }
    // Half of a split address, or one glued to the next word: its checksum is wrong and the whole one is here too.
    found.removeAll(found.filter { a -> mistyped(a) && found.any { b -> b != a && !mistyped(b) && (a.contains(b) || b.contains(a)) } }.toSet())
    // Same address with and without a network: keep the one with the network.
    return found.filter { a -> netOf(a) != null || found.none { it != a && rawAddress(it).equals(a, true) } }.distinct()
}

/** Transaction ID shapes: 64 hex (Tron, Bitcoin, Litecoin, TON), 0x + 64 hex (EVM, Aptos), a Solana signature. */
internal val HEX64 = Regex("^[0-9a-fA-F]{64}$")
internal val HEX64_0X = Regex("^0x[0-9a-fA-F]{64}$")
internal val SOL_SIGNATURE = Regex("^[1-9A-HJ-NP-Za-km-z]{86,90}$")

/** Looks like a transaction ID rather than an address: 64 hex (Tron, Bitcoin…), 0x + 64 hex (EVM, Aptos) or a Solana signature. */
fun looksLikeTxHash(s: String): Boolean {
    val t = s.trim()
    return HEX64.matches(t) || HEX64_0X.matches(t) || SOL_SIGNATURE.matches(t)
}