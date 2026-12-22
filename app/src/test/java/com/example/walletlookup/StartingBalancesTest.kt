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

    @Test fun `failed networks are named, not read as zero`() {
        assertEquals(setOf("USDT|BSC", "USDC|BSC", "BNB|BSC"), balancesOf(listOf(cached("BSC", "1"), cached("Polygon", "2", error = "x"))).keys)
    }
}
