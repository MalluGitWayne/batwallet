package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

/** A network that was down at a wallet's first check gets its starting balance from what the app read there since. */
class StartingBalancesTest {
    private fun b(s: String) = BigDecimal(s)
    private fun cached(net: String, usdt: String, error: String? = null) =
        ChainResult(net, usdt = b(usdt), nativeSym = "BNB", native = b("1"), error = error)

    private val saved = mapOf("USDT|Ethereum" to b("10"))
    private val fresh = mapOf("USDT|Ethereum" to b("10"), "USDT|BSC" to b("150"), "BNB|BSC" to b("1"), "USDT|Polygon" to b("5"))

    @Test fun `the app's own reading becomes the starting point`() {
        val old = startingBalances(saved, fresh, setOf("BSC"), listOf(cached("BSC", "100")))
        assertEquals(b("100"), old["USDT|BSC"])
        assertEquals(b("10"), old["USDT|Ethereum"])
        // USDC wasn't in the fresh reading: never invented.
        assertEquals(setOf("USDT|Ethereum", "USDT|BSC", "BNB|BSC"), old.keys)
    }

    @Test fun `only networks that were waiting, and only good readings`() {
        assertEquals(saved, startingBalances(saved, fresh, setOf("BSC"), listOf(cached("Polygon", "1"))))
        assertEquals(saved, startingBalances(saved, fresh, setOf("BSC"), listOf(cached("BSC", "1", error = "down"))))
        assertEquals(saved, startingBalances(saved, fresh, setOf("BSC"), emptyList()))
    }

    @Test fun `a saved balance is never replaced`() {
        assertEquals(b("10"), startingBalances(saved, fresh, setOf("Ethereum"), listOf(cached("Ethereum", "3")))["USDT|Ethereum"])
    }

    @Test fun `an old total is never shown with a payment`() {
        val paid = listOf("USDT|BSC" to b("150"))
        assertEquals(true, includes(listOf(cached("BSC", "150.00"), cached("Polygon", "5", error = "down")), paid))
        assertEquals(false, includes(listOf(cached("BSC", "100")), paid)) // a node running behind
        assertEquals(false, includes(listOf(cached("BSC", "0", error = "down")), paid))
        assertEquals(false, includes(emptyList(), paid))
    }

    @Test fun `a failed network keeps its last good balance`() {
        val old = listOf(cached("BSC", "100"), cached("Polygon", "7", error = "x"))
        val fresh = listOf(cached("BSC", "0", error = "down"), cached("Polygon", "0", error = "down"), cached("Base", "2"))
        assertEquals(listOf(b("100"), b("0"), b("2")), keepLastGood(fresh, old).map { it.usdt })
        assertEquals(listOf(null, "down", null), keepLastGood(fresh, old).map { it.error })
    }

    @Test fun `failed networks are named, not read as zero`() {
        assertEquals(setOf("USDT|BSC", "USDC|BSC", "BNB|BSC"), balancesOf(listOf(cached("BSC", "1"), cached("Polygon", "2", error = "x"))).keys)
    }
}
