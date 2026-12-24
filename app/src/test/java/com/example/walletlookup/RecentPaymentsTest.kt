package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

/** Home's list: every payment once, also when one transaction holds several. */
class RecentPaymentsTest {
    private fun t(amount: String, hash: String?, url: String? = null, sym: String = "USDT", time: Long = 1_000_000) =
        Triple("w", "BSC", Transfer(false, BigDecimal(amount), "x", time, url, hash, symbol = sym))

    @Test fun `two payments in one transaction are two`() {
        val history = listOf(t("5", "0xa", "u"), t("3", "0xa", "u"))
        assertEquals(2, mergeRecent(history).size)
        // Seen by the alerts as well, and merged again on the next refresh: still two.
        val alerts = listOf(t("5.00", "0xA"), t("3", "0xA"))
        assertEquals(2, mergeRecent(alerts).size)
        assertEquals(2, mergeRecent(mergeRecent(history + alerts) + history).size)
    }

    @Test fun `an alert with the fee in its amount is the transfer history lists`() {
        assertEquals(listOf(BigDecimal("1")), mergeRecent(listOf(t("1.0002", "0xb", sym = "BNB"), t("1", "0xb", "u", "BNB"))).map { it.third.amount })
    }
}
