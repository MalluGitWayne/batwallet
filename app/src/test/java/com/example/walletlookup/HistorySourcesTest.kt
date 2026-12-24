package com.example.walletlookup

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** What History makes of each service's answer ([Fake] stands in for the services). */
class HistorySourcesTest {
    @After fun off() { Fake.answer = { u, _ -> 500 to "no fake for $u" } }

    private fun trc20(id: String, type: String?, value: String, from: String, to: String, at: Long) =
        """{"transaction_id":"$id",${type?.let { "\"type\":\"$it\"," }.orEmpty()}"value":"$value","from":"$from","to":"$to","block_timestamp":$at}"""

    private val evm = "0x3f5CE5FBFe3E9af3971dD833D26bA9b5C936f0b1"
    private val missing = { sym: String -> "$sym payments couldn't be loaded." }

    @Test fun `a coin whose payments fail to load is named, on every network`() {
        val none = """{"status":"0","message":"No transactions found","result":[]}"""
        // Only the stablecoin lists answer.
        Fake.answer = { u, _ -> when {
            "tokentx" in u -> 200 to none
            "token-transfers" in u -> 200 to """{"items":[]}"""
            "transactions/trc20" in u -> 200 to """{"data":[]}"""
            "/jettons/" in u -> 200 to """{"events":[]}"""
            "action=txlist" in u -> 200 to """{"status":"0","message":"NOTOK","result":"Max rate limit reached"}"""
            else -> 500 to "x"
        } }
        fun note(a: String, net: String?) = runBlocking { history(a, net?.let { setOf(it) }) }.single().let { it.error to it.note }
        assertEquals(null to missing("ETH"), note(evm, "Ethereum"))
        assertEquals(null to missing("ETH"), note(evm, "Optimism"))
        assertEquals(null to missing("AVAX"), note(evm, "Avalanche"))
        assertEquals(null to missing("CELO"), note(evm, "Celo"))
        assertEquals(null to missing("TRX"), note("TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHN", null))
        assertEquals(null to missing("TON"), note("0:" + "5".repeat(64), null))
        // Answered with "none": nothing is missing.
        Fake.answer = { u, _ -> if ("routescan" in u) 200 to none else 500 to "x" }
        assertEquals(null to null, note(evm, "Avalanche"))
    }

    @Test fun `a tron approval is not a payment`() {
        val me = "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHM"; val other = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        Fake.answer = { u, _ -> when {
            "transactions/trc20" in u -> 200 to """{"data":[${trc20("a", "Approval", "115792089237316195423570985", me, other, 3000)},""" +
                """${trc20("b", "Transfer", "5000000", other, me, 2000)},${trc20("c", null, "7000000", me, other, 1000)}]}"""
            "trongrid.io" in u -> 200 to """{"data":[]}"""
            else -> 500 to "x"
        } }
        val items = runBlocking { history(me) }.single().items
        assertEquals(listOf("b" to true, "c" to false), items.map { it.hash to it.incoming })
    }
}
