package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Saved names on the other side of a payment. */
class NameLabelsTest {
    private val tonRaw = "0:b113a994b5024a16719f69139328eb759596c38a25f59028b146fecdc3621dfe"
    private val tonEq = "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs"

    @Test fun `a TON wallet is known in every spelling`() {
        val names = nameLabels(listOf(SavedAddress("Shop", tonEq, contact = true)))
        assertEquals("Shop", names.labelFor(tonRaw, "TON"))
        assertEquals("Shop", names.labelFor(tonEq, null))
        assertEquals("Shop", nameLabels(listOf(SavedAddress("Shop", tonRaw))).labelFor(tonEq, "TON"))
        assertEquals(sameKey(tonEq), sameKey(tonRaw)) // what opening an address goes by
    }

    @Test fun `a Tron address that differs only in capitals is someone else's`() {
        val a = "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHN"
        val other = "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHn"
        val names = nameLabels(listOf(SavedAddress("Ali", a)))
        assertEquals("Ali", names.labelFor(a, "Tron"))
        assertEquals(null, names.labelFor(other, "Tron"))
        assertNotEquals(sameKey(a), sameKey(other))
    }

    @Test fun `0x addresses ignore capitals, and the exact network wins`() {
        val a = "0xAbCdef0123456789abcdef0123456789aBCDEF01"
        val names = nameLabels(listOf(SavedAddress("All", a), SavedAddress("Bsc", "$a@BSC", group = "Shop")))
        assertEquals("Shop · Bsc", names.labelFor(a.lowercase(), "BSC"))
        assertEquals("All", names.labelFor(a.lowercase(), "Polygon"))
    }
}
