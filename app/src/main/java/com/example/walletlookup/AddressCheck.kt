package com.example.walletlookup

import java.math.BigInteger

/**
 * Most address formats carry a checksum: a few characters worked out from the rest, so one wrong letter shows.
 * True when [raw] looks like an address but its checksum doesn't match, meaning it was mistyped or cut and changed.
 *
 * False when it matches, and also when there is nothing to check it against: an 0x address all in one letter case,
 * Solana, Aptos and NEAR (no checksum in the format), Polkadot and Algorand (theirs isn't checked here).
 */
fun mistyped(raw: String): Boolean {
    val a = rawAddress(raw)
    val l = a.lowercase()
    val ok: Boolean = when (detect(a)) {
        AddrType.EVM -> return evmCaseWrong(a)
        AddrType.BITCOIN ->
            if (l.startsWith("bc1")) segwitOk(a, "bc") else base58Ok(a, 21, 0x00, 0x05)
        AddrType.LITECOIN ->
            if (l.startsWith("ltc1")) segwitOk(a, "ltc") else base58Ok(a, 21, 0x30, 0x32)
        AddrType.DOGECOIN -> base58Ok(a, 21, 0x1e, 0x16)
        AddrType.TRON -> base58Ok(a, 21, 0x41)
        AddrType.TEZOS -> base58Check(a) != null
        AddrType.XRP -> base58Ok(rippleToBitcoin(a) ?: return true, 21, 0x00)
        AddrType.BITCOIN_CASH -> cashAddrOk(l)
        AddrType.CARDANO -> bech32(a, "addr") == BECH32
        AddrType.COSMOS -> bech32(a, "cosmos") == BECH32
        AddrType.BNB_BEACON -> bech32(a, "bnb") == BECH32
        AddrType.STELLAR -> stellarOk(a)
        AddrType.TON -> tonOk(a)
        else -> true
    }
    return !ok
}

/**
 * The type to look [raw] up as. Null for something that isn't an address, and for a mistyped one: no network has it,
 * and asking would only read as "the network didn't answer". A mistyped 0x address is still looked up (its letters
 * name a real account either way; only the capitals disagree), with a warning.
 */
fun lookupType(raw: String): AddrType? = detect(raw)?.takeIf { it == AddrType.EVM || !mistyped(raw) }

private fun base58Ok(a: String, size: Int, vararg versions: Int): Boolean =
    base58Check(a)?.let { it.size == size && (it[0].toInt() and 0xff) in versions } == true

/** XRP uses its own letter order for the same Base58 code: the address rewritten in Bitcoin's order. */
private fun rippleToBitcoin(a: String): String? = buildString {
    for (c in a) {
        val i = RIPPLE58.indexOf(c)
        if (i < 0) return null
        append(BASE58[i])
    }
}

private const val RIPPLE58 = "rpshnaf39wBUDNEGHJKLM4PQRST7VWXYZ2bcdeCg65jkm8oFqi1tuvAxyz"

// ---------- bech32 (bc1…, ltc1…, addr1…, cosmos1…) ----------

private const val BECH32 = 1
private const val BECH32M = 0x2bc830a3

/** What the checksum of [address] works out to with this [prefix] ([BECH32] or [BECH32M] when right), or -1. */
private fun bech32(address: String, prefix: String): Int {
    // Mixed case isn't allowed (all capitals, as in QR codes, is).
    if (address != address.lowercase() && address != address.uppercase()) return -1
    val a = address.lowercase()
    if (!a.startsWith(prefix + "1")) return -1
    val data = a.substring(prefix.length + 1).map { CASHADDR_CHARSET.indexOf(it) }
    if (data.size < 6 || data.any { it < 0 }) return -1
    var c = 1
    fun add(v: Int) {
        val top = c ushr 25
        c = ((c and 0x1ffffff) shl 5) xor v
        for (i in 0 until 5) if ((top ushr i) and 1 != 0) c = c xor BECH32_GEN[i]
    }
    prefix.forEach { add(it.code ushr 5) }
    add(0)
    prefix.forEach { add(it.code and 31) }
    data.forEach { add(it) }
    return c
}

private val BECH32_GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

/** Bitcoin and Litecoin: the first letter after "bc1" is the version, 0 with the older checksum, 1 and up with the newer. */
private fun segwitOk(address: String, prefix: String): Boolean {
    val version = CASHADDR_CHARSET.indexOf(address.lowercase().getOrNull(prefix.length + 1) ?: return false)
    return bech32(address, prefix) == (if (version == 0) BECH32 else BECH32M)
}

private fun cashAddrOk(lower: String): Boolean {
    val data = lower.removePrefix("bitcoincash:").map { CASHADDR_CHARSET.indexOf(it) }
    return data.none { it < 0 } && cashPolymod("bitcoincash".map { it.code and 0x1f } + 0 + data) == 0L
}

// ---------- Stellar and TON: a CRC at the end ----------

/** CRC-16/XMODEM. */
internal fun crc16(bytes: ByteArray): Int {
    var crc = 0
    for (b in bytes) {
        crc = crc xor ((b.toInt() and 0xff) shl 8)
        repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
        crc = crc and 0xffff
    }
    return crc
}

private fun stellarOk(a: String): Boolean {
    var n = BigInteger.ZERO
    for (c in a) n = n.shiftLeft(5).or(BigInteger.valueOf("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c).toLong()))
    val b = ByteArray(35) { i -> n.shiftRight(8 * (34 - i)).toByte() }
    val stored = (b[33].toInt() and 0xff) or ((b[34].toInt() and 0xff) shl 8)
    return stored == crc16(b.copyOf(33))
}

private fun tonOk(a: String): Boolean {
    if (a.contains(':')) return true // the raw form has no checksum
    val b = tonBytes(a) ?: return false
    val stored = ((b[34].toInt() and 0xff) shl 8) or (b[35].toInt() and 0xff)
    return stored == crc16(b.copyOf(34))
}

/** The 36 bytes of an EQ…/UQ… address: flags, workchain, 32-byte hash, checksum. */
internal fun tonBytes(a: String): ByteArray? =
    runCatching { java.util.Base64.getUrlDecoder().decode(a.replace('+', '-').replace('/', '_')) }.getOrNull()?.takeIf { it.size == 36 }

// ---------- 0x addresses: the checksum is in the capitals (EIP-55) ----------

private fun evmCaseWrong(a: String): Boolean {
    val hex = a.drop(2)
    // All small or all capital letters: written without a checksum, nothing to compare.
    if (hex == hex.lowercase() || hex == hex.uppercase()) return false
    return a != evmChecksum(a)
}

/** [a] with the capitals its checksum asks for. */
internal fun evmChecksum(a: String): String {
    val hex = a.drop(2).lowercase()
    val hash = keccak256(hex.toByteArray(Charsets.US_ASCII))
    return "0x" + hex.mapIndexed { i, c ->
        val nibble = (hash[i / 2].toInt() ushr (if (i % 2 == 0) 4 else 0)) and 0xf
        if (nibble >= 8) c.uppercaseChar() else c
    }.joinToString("")
}

private val KECCAK_ROUNDS = longArrayOf(
    0x0000000000000001L, 0x0000000000008082L, 0x800000000000808aUL.toLong(), 0x8000000080008000UL.toLong(),
    0x000000000000808bL, 0x0000000080000001L, 0x8000000080008081UL.toLong(), 0x8000000000008009UL.toLong(),
    0x000000000000008aL, 0x0000000000000088L, 0x0000000080008009L, 0x000000008000000aL,
    0x000000008000808bL, 0x800000000000008bUL.toLong(), 0x8000000000008089UL.toLong(), 0x8000000000008003UL.toLong(),
    0x8000000000008002UL.toLong(), 0x8000000000000080UL.toLong(), 0x000000000000800aL, 0x800000008000000aUL.toLong(),
    0x8000000080008081UL.toLong(), 0x8000000000008080UL.toLong(), 0x0000000080000001L, 0x8000000080008008UL.toLong(),
)
private val KECCAK_ROTATE = intArrayOf(1, 3, 6, 10, 15, 21, 28, 36, 45, 55, 2, 14, 27, 41, 56, 8, 25, 43, 62, 18, 39, 61, 20, 44)
private val KECCAK_LANE = intArrayOf(10, 7, 11, 17, 18, 3, 5, 16, 8, 21, 24, 4, 15, 23, 19, 13, 12, 2, 20, 14, 22, 9, 6, 1)

/** Keccak-256, the hash Ethereum uses (not the later SHA3-256, which pads differently). Java has no built-in one. */
internal fun keccak256(input: ByteArray): ByteArray {
    val rate = 136
    val padded = input.copyOf((input.size / rate + 1) * rate)
    padded[input.size] = (padded[input.size].toInt() xor 0x01).toByte()
    padded[padded.size - 1] = (padded[padded.size - 1].toInt() xor 0x80).toByte()
    val s = LongArray(25)
    for (block in padded.indices step rate) {
        for (i in 0 until rate) s[i / 8] = s[i / 8] xor ((padded[block + i].toLong() and 0xff) shl (8 * (i % 8)))
        keccakF(s)
    }
    return ByteArray(32) { (s[it / 8] ushr (8 * (it % 8))).toByte() }
}

private fun keccakF(s: LongArray) {
    val c = LongArray(5)
    for (round in 0 until 24) {
        for (x in 0 until 5) c[x] = s[x] xor s[x + 5] xor s[x + 10] xor s[x + 15] xor s[x + 20]
        for (x in 0 until 5) {
            val d = c[(x + 4) % 5] xor c[(x + 1) % 5].rotateLeft(1)
            for (y in 0 until 25 step 5) s[y + x] = s[y + x] xor d
        }
        var t = s[1]
        for (i in 0 until 24) {
            val j = KECCAK_LANE[i]
            val next = s[j]
            s[j] = t.rotateLeft(KECCAK_ROTATE[i])
            t = next
        }
        for (y in 0 until 25 step 5) {
            for (x in 0 until 5) c[x] = s[y + x]
            for (x in 0 until 5) s[y + x] = c[x] xor (c[(x + 1) % 5].inv() and c[(x + 2) % 5])
        }
        s[0] = s[0] xor KECCAK_ROUNDS[round]
    }
}
