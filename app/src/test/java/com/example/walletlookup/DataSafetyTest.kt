package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Saved payments and backups survive one bad entry. */
class DataSafetyTest {
    private val w = "0x1111111111111111111111111111111111111111@BSC"
    private fun log(n: Int) = (1..n).map { Seen("USDT", "BSC", BigDecimal(it), 1000L * it, "0x$it") }

    @Test fun `one damaged payment entry never costs the others`() {
        val c = FakeContext(); val s = Store(c)
        s.addActivity(w, log(3))
        val p = c.getSharedPreferences("wallet_lookup", 0)
        val broken = p.getString("activity:$w", "")!!.replaceFirst("\"amt\":\"2\"", "\"amt\":\"\"")
        p.edit().putString("activity:$w", broken).apply()
        assertEquals(listOf("0x1", "0x3"), s.loadActivity(w).map { it.hash })
        s.addActivity(w, listOf(Seen("USDT", "BSC", BigDecimal(9), 9000L, "0x9")))
        assertEquals(listOf("0x9", "0x1", "0x3"), s.loadActivity(w).map { it.hash })
        // The damaged text is kept aside, and goes with the wallet.
        assertEquals(broken, p.getString("damaged_activity:$w", null))
        s.forget(w)
        assertEquals(null, p.getString("damaged_activity:$w", null))
    }

    @Test fun `a cut-off payment log keeps its whole entries`() {
        val c = FakeContext(); val s = Store(c)
        s.addActivity(w, log(4))
        val p = c.getSharedPreferences("wallet_lookup", 0)
        val full = p.getString("activity:$w", "")!!
        p.edit().putString("activity:$w", full.dropLast(20)).apply()
        assertEquals(listOf("0x1", "0x2", "0x3"), s.loadActivity(w).map { it.hash })
        assertTrue(readActivity("nonsense").let { it.first.isEmpty() && it.second })
        assertEquals(emptyList<Seen>() to false, readActivity("[]"))
    }
}
