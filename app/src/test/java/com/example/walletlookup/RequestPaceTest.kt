package com.example.walletlookup

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requests stay within what the free services allow. */
class RequestPaceTest {
    @After fun off() { Fake.answer = { u, _ -> 500 to "no fake for $u" } }
    private fun doge(n: Int) = "D" + "H5yaieqoZN36fDVciNyRueRGvGLR3mr" + ('A' + n) + "7"

    @Test fun `requests to a limited service keep their distance`() {
        val p = Pace(50)
        val t = System.currentTimeMillis()
        List(3) { Thread { p.waitTurn() }.apply { start() } }.forEach { it.join() }
        assertTrue(System.currentTimeMillis() - t >= 95)
    }

    @Test fun `a full hour fails at once, and keeps a part for the payment checks`() = runBlocking {
        val p = Pace(0, 8 to Pace.HOUR_MS)
        val t = System.currentTimeMillis()
        fun ok() = runCatching { p.waitTurn() }.isSuccess
        assertEquals(6, (1..10).count { ok() })
        assertEquals(2, withRequestBudget(5_000) { (1..5).count { ok() } })
        assertTrue(System.currentTimeMillis() - t < 1_000)
    }

    @Test fun `a short limit is waited for`() {
        val p = Pace(0, 2 to 300L)
        val t = System.currentTimeMillis()
        repeat(3) { p.waitTurn() }
        assertTrue(System.currentTimeMillis() - t >= 290)
    }

    @Test fun `dogecoin is asked every 2 minutes at most, and a drop is still confirmed at once`() = runBlocking {
        forgetPaces()
        var asked = 0; var held = 500_000_000L
        Fake.answer = { u, _ -> if ("blockcypher" in u) { asked++; 200 to """{"balance":$held,"total_received":1,"final_n_tx":3}""" } else 500 to "x" }
        suspend fun read(a: String) = lookup(a, AddrType.DOGECOIN, withPrices = false).single()
        repeat(20) { assertEquals(5, read(doge(0)).native.toInt()) } // 10 minutes of instant checks, in a moment
        assertEquals(1, asked)
        held = 0
        assertEquals(0, withRequestBudget(5_000, fresh = true) { read(doge(0)) }!!.native.signum())
        assertEquals(2, asked)
        assertEquals(0, read(doge(0)).native.signum()) // the newer answer is the one kept
    }

    @Test fun `a dogecoin failure is a failure, not zero, and isn't hammered`() = runBlocking {
        forgetPaces()
        var asked = 0
        Fake.answer = { u, _ -> if ("blockcypher" in u) { asked++; 503 to "x" } else 500 to "x" }
        repeat(5) { assertTrue(lookup(doge(1), AddrType.DOGECOIN, withPrices = false).single().error != null) }
        assertEquals(1, asked)
    }
}
