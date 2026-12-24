package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Test

/** History keeps what it shows when a refresh fails. */
class ShownPaymentsTest {
    @Test fun `a failed refresh keeps the payments on screen`() {
        val t = Transfer(true, java.math.BigDecimal.ONE, null, 1, null)
        val shown = listOf(History("Tron", listOf(t)))
        assertEquals(listOf(t) to "down", keepShown(History("Tron", error = "down"), shown).let { it.items to it.error })
        assertEquals(emptyList<Transfer>(), keepShown(History("Tron"), shown).items)
        assertEquals("down", keepShown(History("Tron", error = "down"), null).error)
    }
}
