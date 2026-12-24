package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigDecimal

/** Nothing about you stays behind: notes of deleted wallets, shared files, the length of a hidden amount. */
class LeftoversTest {
    private val a = "0x3333333333333333333333333333333333333333"
    private val b = "0x4444444444444444444444444444444444444444"
    private fun seen(hash: String, amount: Int = 1) = Seen("USDT", "BSC", BigDecimal(amount), 1000L, hash)

    @Test fun `deleting a wallet deletes the notes on its transactions, and only those`() {
        val c = FakeContext(); val s = Store(c)
        s.saveAddresses(listOf(SavedAddress("B", b)))
        s.saveActivity(a, listOf(seen("0xAA1"), seen("0xAA2", -1)))
        s.saveActivity(b, listOf(seen("0xAA2")))
        c.getSharedPreferences("history", 0).edit().putString("histcache:$a", """[{"network":"BSC","items":[{"hash":"0xAA3"}]}]""").apply()
        for (h in listOf("0xAA1", "0xAA2", "0xAA3", "0xFF9")) s.setTxNote(h, "note $h")
        s.forget(a)
        // 0xAA2 is B's payment too, and 0xFF9 isn't known to be this wallet's.
        assertEquals(setOf("0xaa2", "0xff9"), s.txNotes().keys)
    }

    @Test fun `choosing a network for a wallet keeps its notes`() {
        val s = Store(FakeContext())
        s.saveActivity(a, listOf(seen("0xAA1")))
        s.setTxNote("0xAA1", "rent")
        s.forget(a, moved = s.loadActivity(a))
        assertEquals("rent", s.txNote("0xAA1"))
    }

    @Test fun `hidden amounts all look the same`() {
        for (v in listOf("$5", "$1,234,567.89", "$0.00", "$1\u202f234,50")) assertEquals("$••••", hideNumbers(v))
        assertEquals("•••• USDT", hideNumbers("12.5 USDT"))
        assertEquals("+$•••• (+••••%)", hideNumbers("+$1,204.10 (+3.25%)"))
        assertEquals("< $••••", hideNumbers("< $0.01"))
    }

    @Test fun `shared files go after an hour`() {
        val dir = kotlin.io.path.createTempDirectory("share").toFile()
        val old = File(dir, "history-Main.csv").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 3_700_000) }
        val new = File(dir, "wallet-qr-1.png").apply { writeText("x") }
        cleanShared(dir)
        assertFalse(old.exists()); assertTrue(new.exists())
        dir.deleteRecursively()
    }
}
