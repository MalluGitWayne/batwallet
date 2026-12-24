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
