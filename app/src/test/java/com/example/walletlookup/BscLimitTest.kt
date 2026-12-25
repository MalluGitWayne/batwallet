package com.example.walletlookup

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The free BSC history limit is said once in the app, and named in History instead of a per-coin error. */
class BscLimitTest {
    private fun field(cls: String, name: String) = Class.forName("com.example.walletlookup.$cls").getDeclaredField(name).apply { isAccessible = true }

    @Before fun fresh() {
        forgetPaces()
        field("ExtrasKt", "plorerBlockedUntil").setLong(null, 0L)
        (field("InsightsKt", "bscLimitSaid").get(null) as java.util.concurrent.atomic.AtomicLong).set(0L)
        bscLimitHit.value = false
    }
    @After fun off() { fresh(); Fake.answer = { u, _ -> 500 to "no fake for $u" } }

    /** As if this hour's free requests were all used. */
    private fun useUpTheHour() {
        val gate = field("PlorerGate", "INSTANCE").get(null)
        val pace = field("PlorerGate", "pace").get(gate)
        @Suppress("UNCHECKED_CAST") val booked = Pace::class.java.getDeclaredField("booked").apply { isAccessible = true }.get(pace) as MutableCollection<Long>
        repeat(95) { booked += System.currentTimeMillis() - 1_800_000 }
    }
    private fun bsc(a: String) = runBlocking { history(a, setOf("BSC")) }.single()
    private fun plorerAsked() = Fake.asked.count { "binplorer" in it }

    @Test fun `the limit is named instead of the coin, once in the app, without more requests`() {
        Fake.answer = { u, _ -> if ("getAddressHistory" in u) 200 to """{"operations":[]}""" else if ("getAddressTransactions" in u) 200 to "[]" else 500 to "x" }
        val a = "0x5555555555555555555555555555555555555501"
        assertEquals(null, bsc(a).note)
        assertFalse(bscLimitHit.value)
        useUpTheHour()
        val before = plorerAsked()
        // USDT and USDC are still known from a moment ago, BNB isn't.
        assertEquals(BSC_LIMIT, bsc(a).note)
        assertTrue(bscLimitHit.value)
        bscLimitHit.value = false // shown
        // Another wallet, nothing known: the same words as its error, and no second message.
        assertEquals(BSC_LIMIT, bsc("0x5555555555555555555555555555555555555502").error)
        assertFalse(bscLimitHit.value)
        assertEquals(before, plorerAsked())
    }

    @Test fun `the alerts' own checks don't put a message on screen, and other failures keep their words`() {
        Fake.answer = { _, _ -> 503 to "down" }
        val other = bsc("0x5555555555555555555555555555555555555503")
        assertTrue(other.error != null && other.error != BSC_LIMIT)
        useUpTheHour()
        runBlocking { withRequestBudget(8_000) { history("0x5555555555555555555555555555555555555504", setOf("BSC")) } }
        assertFalse(bscLimitHit.value)
    }
}
