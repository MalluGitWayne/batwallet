package com.example.walletlookup

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The green shield is only for addresses a scam list was really asked about ([scamListCovers]). */
class ScamListTest {
    @After fun off() { Fake.answer = { u, _ -> 500 to "no fake for $u" } }

    /** The scam list's own line in a safety check where every service answers "nothing known". */
    private fun listed(address: String): List<String> {
        forgetPaces()
        Fake.answer = { u, _ -> if ("gopluslabs" in u) 200 to """{"code":1,"result":{}}""" else if ("tonapi" in u) 200 to "{}" else 503 to "down" }
        return runBlocking { safety(address, emptyList()) }.checks.map { it.title }
    }

    @Test fun `only covered addresses are ever called not on scam lists`() {
        val covered = listOf("0x1111111111111111111111111111111111111111", "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL",
            "UQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAEQ3")
        val not = listOf("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa", "So11111111111111111111111111111111111111112", "rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh",
            "GAHK7EEG2WWHVKDNT4CEQFZGKF2LGDSW2IVM4S5DP42RBW3K6BTODB4A")
        for (a in covered + not) {
            val type = detect(a)!!
            val titles = listed(a)
            assertEquals("$type", a in covered, scamListCovers(type))
            assertEquals("$type $titles", a in covered, titles.any { it == "Not on scam lists" || it == "Not marked as scam" })
            assertEquals("$type $titles", a in not, titles.any { it.startsWith("No scam database for") })
        }
        // No kind of address is left out: each one is either really looked up or said to be uncovered.
        assertEquals(setOf(AddrType.EVM, AddrType.TRON, AddrType.TON), AddrType.entries.filter(::scamListCovers).toSet())
        assertTrue(detect(covered[2]) == AddrType.TON)
    }
}
