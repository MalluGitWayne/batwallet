package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Totals and payment sums count each account and network once, and Home keeps what a failed network had. */
class TotalsTest {
    @Test fun `a network that never answered is kept as not known, not as zero`() {
        val s = Store(FakeContext())
        val a = "0x2222222222222222222222222222222222222222"
        val c = Cached(listOf(ChainResult("BSC", usdt = BigDecimal("0.50"), nativeSym = "BNB", usd = BigDecimal("0.50")), ChainResult("Polygon", error = "HTTP 503")), 5L)
        s.saveCache(a, c)
        val back = s.loadCache(a)!!
        assertEquals(listOf(null, "HTTP 503"), back.results.map { it.error })
        assertEquals(setOf("USDT|BSC", "USDC|BSC", "BNB|BSC"), balancesOf(back.results).keys)
        assertEquals(0, BigDecimal("0.50").compareTo(worthOf(back.results).usd))
        // Under $1 as far as known, but not hidden as small; and its next good answer replaces the unknown.
        assertEquals(false, isSmall(back))
        val next = keepLastGood(listOf(ChainResult("BSC", error = "x"), ChainResult("Polygon", usdt = BigDecimal.ZERO, usd = BigDecimal.ZERO)), back.results)
        assertEquals(listOf(null, null), next.map { it.error })
        assertEquals(true, isSmall(Cached(next, 6L)))
        assertEquals(false, isSmall(null))
    }

    private val evm = "0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045"
    private fun w(address: String, name: String = "w") = SavedAddress(name, address)
    private fun r(chain: String, usd: String?, usdt: String = "0", error: String? = null) = ChainResult(
        chain, usdt = BigDecimal(usdt), nativeSym = "X", native = BigDecimal.ONE, usd = usd?.let(::BigDecimal), error = error,
    )
    private fun total(vararg c: Pair<String, Cached>): Worth = worthOf(c.map { w(it.first) }, c.toMap()::get)

    @Test fun `address saved for all networks and for one counts that network once`() {
        val t = total(
            evm to Cached(listOf(r("Ethereum", "100"), r("BSC", "50")), 1),
            "$evm@BSC" to Cached(listOf(r("BSC", "50")), 2),
        )
        assertEquals(0, BigDecimal("150").compareTo(t.usd))
        assertFalse(t.incomplete)
    }

    @Test fun `the newer copy counts, whatever the order or letter case`() {
        val a = evm to Cached(listOf(r("BSC", "50")), 1)
        val b = "${evm.lowercase()}@BSC" to Cached(listOf(r("BSC", "70")), 2)
        assertEquals(0, BigDecimal("70").compareTo(total(a, b).usd))
        assertEquals(0, BigDecimal("70").compareTo(total(b, a).usd))
    }

    @Test fun `different networks and different addresses still add up`() {
        val other = "0x0000000000000000000000000000000000000001"
        val t = total(
            "$evm@BSC" to Cached(listOf(r("BSC", "1")), 1),
            "$evm@Polygon" to Cached(listOf(r("Polygon", "2")), 1),
            "$other@BSC" to Cached(listOf(r("BSC", "4")), 1),
        )
        assertEquals(0, BigDecimal("7").compareTo(t.usd))
    }

    @Test fun `an unknown price keeps the stablecoins and says so`() {
        val t = total(evm to Cached(listOf(r("Ethereum", null, usdt = "25"), r("BSC", "5")), 1))
        assertEquals(0, BigDecimal("30").compareTo(t.usd))
        assertTrue(t.incomplete)
    }

    @Test fun `TON forms are one account`() {
        val raw = "0:83dfd552e63729b472fcbcc8c45ebcc6691702558b68ec7527e1ba403a0f31a8"
        val uq = tonFriendly(raw)!!
        val eq = "EQCD39VS5jcptHL8vMjEXrzGaRcCVYto7HUn4bpAOg8xqB2N"
        assertEquals(raw, accountKey(raw))
        assertEquals(raw, accountKey(uq))
        assertEquals(raw, accountKey(eq))
        assertTrue(overlaps(uq, eq))
    }

    @Test fun `overlap needs the same account and a shared network`() {
        assertTrue(overlaps(evm, "$evm@BSC"))
        assertTrue(overlaps("$evm@BSC", "$evm@BSC"))
        assertFalse(overlaps("$evm@BSC", "$evm@Polygon"))
        assertFalse(overlaps(evm, "0x0000000000000000000000000000000000000001"))
        assertNotEquals(accountKey("TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL"), accountKey("tgsnahjvadh86ar5pdcxiep1mbwsrk3hhl"))
    }

    private fun seen(amount: String, time: Long, hash: String? = null) = Seen("USDT", "BSC", BigDecimal(amount), time, hash)

    @Test fun `a payment logged by two wallets of one address counts once`() {
        val all = w(evm); val bsc = w("$evm@BSC")
        assertEquals(1, distinctPayments(listOf(all to listOf(seen("5", 1_000, "0xa")), bsc to listOf(seen("5", 1_000, "0xA")))).size)
        assertEquals(1, distinctPayments(listOf(all to listOf(seen("5", 1_000, "0xa")), bsc to listOf(seen("5", 60_000)))).size)
    }

    @Test fun `real separate payments are all kept`() {
        val all = w(evm); val bsc = w("$evm@BSC")
        val other = w("0x0000000000000000000000000000000000000001")
        // Two equal payments seen by both wallets are two payments, not one and not four.
        val two = listOf(seen("5", 1_000), seen("5", 2_000))
        assertEquals(2, distinctPayments(listOf(all to two, bsc to two)).size)
        assertEquals(2, distinctPayments(listOf(all to two)).size)
        assertEquals(2, distinctPayments(listOf(all to listOf(seen("5", 1, "0xa")), bsc to listOf(seen("5", 1, "0xb")))).size)
        assertEquals(2, distinctPayments(listOf(all to listOf(seen("5", 1)), other to listOf(seen("5", 1)))).size)
    }

    private fun row(network: String, hash: String, time: Long, wallet: String = evm) =
        Triple(wallet, network, Transfer(true, BigDecimal.ONE, null, time, "https://x/$hash", hash, null, null, "USDT"))

    @Test fun `Home keeps the rows of networks that did not answer`() {
        val before = listOf(row("BSC", "a", 3), row("Polygon", "b", 2), row("BSC", "c", 1, wallet = "other"))
        // No connection: every network failed, or nothing came back at all.
        assertEquals(before, replaceRecent(before, evm, emptyList(), setOf("BSC", "Polygon")))
        assertEquals(before, replaceRecent(before, evm, emptyList(), null))
        // Polygon answered (its old row is gone, a new one came), BSC didn't.
        val after = replaceRecent(before, evm, listOf(row("Polygon", "d", 9)), setOf("BSC"))
        assertEquals(listOf("d", "a", "c"), after.map { it.third.hash })
        // Everything answered with nothing: this wallet's rows go, the others stay.
        assertEquals(listOf("c"), replaceRecent(before, evm, emptyList(), emptySet()).map { it.third.hash })
    }
}
