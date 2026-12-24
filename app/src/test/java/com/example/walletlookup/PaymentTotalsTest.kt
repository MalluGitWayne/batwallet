package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

/** What counts as received and sent. */
class PaymentTotalsTest {
    private val a = "0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045"
    private val b = "0x1111111111111111111111111111111111111111"
    private val c = "0x2222222222222222222222222222222222222222"
    private val shop = "0x9999999999999999999999999999999999999999"
    private fun seen(amount: String, hash: String?, from: String? = null, to: String? = null, sym: String = "USDT", net: String = "BSC") =
        Seen(sym, net, BigDecimal(amount), 1_000, hash, from, to)
    private fun totals(s: Store) = paymentTotals(s, 0, Long.MAX_VALUE).let { listOf(it.inUsd.toInt(), it.inCount, it.outUsd.toInt(), it.outCount) }

    @Test fun `moves between your own wallets don't count`() {
        val s = Store(FakeContext())
        s.saveAddresses(listOf(SavedAddress("A", "$a@BSC"), SavedAddress("B", b), SavedAddress("Old", c, archived = true),
            SavedAddress("Shop", shop, contact = true)))
        s.addActivity("$a@BSC", listOf(
            seen("-50", "0x1", a, b.uppercase().replace("0X", "0x")), // to B, written another way
            seen("-7", "0x2", a, shop),           // to a contact: a payment
            seen("20", "0x3", c, a),              // from an archived wallet of yours
            seen("100", "0x4", shop, a),
        ))
        s.addActivity(b, listOf(seen("50", "0x1", a, b), seen("5", null)))
        assertEquals(listOf(105, 2, 7, 1), totals(s))
    }

    @Test fun `without addresses the shared transaction says it`() {
        val s = Store(FakeContext())
        s.saveAddresses(listOf(SavedAddress("A", a), SavedAddress("B", b)))
        s.addActivity(a, listOf(seen("-50.1", "0xAA"), seen("-8", "0xbb"), seen("9", null)))
        s.addActivity(b, listOf(seen("50", "0xaa"), seen("8", null)))
        assertEquals(listOf(17, 2, 8, 1), totals(s))
    }

    @Test fun `one address saved twice is not a move to itself`() {
        val s = Store(FakeContext())
        s.saveAddresses(listOf(SavedAddress("A", a), SavedAddress("A BSC", "$a@BSC")))
        s.addActivity(a, listOf(seen("30", "0x1", shop, a)))
        s.addActivity("$a@BSC", listOf(seen("30", "0x1", shop, a)))
        assertEquals(listOf(30, 1, 0, 0), totals(s))
    }
}
