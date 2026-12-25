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

    @Test fun `stellar payments by contract are listed, and the other issuer's usdt has no value`() {
        val a = "GAHK7EEG2WWHVKDNT4CEQFZGKF2LGDSW2IVM4S5DP42RBW3K6BTODB4A"; val b = "GA5ZSEJYB37JRC5AVCIA5MOP4RHTM335X2KGX3IHOJAPP5RE34K4KZVN"
        val usdt0 = "\"asset_code\":\"USDT0\",\"asset_issuer\":\"GATISXX6BZ6NC7IKQBY37CJD4SOZL3CYZJWXEDG6JVIY4WBS6KXJHN6Q\""
        val named = "\"code\":\"USDT0\",\"issuer\":\"GATISXX6BZ6NC7IKQBY37CJD4SOZL3CYZJWXEDG6JVIY4WBS6KXJHN6Q\"" // as Stellar's docs spell it
        fun rec(at: Int, rest: String) = """{"created_at":"2026-12-0${at}T10:00:00Z","transaction_hash":"h$at",$rest}"""
        Fake.answer = { u, _ -> if ("/payments" in u) 200 to """{"_embedded":{"records":[
            ${rec(5, """"type":"payment","from":"$b","to":"$a","amount":"1","asset_type":"credit_alphanum12",$usdt0""")},
            ${rec(4, """"type":"invoke_host_function","asset_balance_changes":[{"type":"transfer","from":"$a","to":"$b","amount":"2",$named},{"type":"transfer","from":"$b","to":"$b","amount":"9",$named}]""")},
            ${rec(3, """"type":"invoke_host_function","asset_balance_changes":[{"type":"burn","from":"$a","amount":"3",$usdt0}]""")},
            ${rec(2, """"type":"payment","from":"$b","to":"$a","amount":"4","asset_type":"credit_alphanum4","asset_code":"USDT","asset_issuer":"GCQTGZQQ5G4PTM2GL7CDIFKUBIPEC52BROAQIAPW53XBRJVN6ZJVTG6V"""")},
            ${rec(1, """"type":"payment","from":"$b","to":"$a","amount":"6","asset_type":"credit_alphanum12","asset_code":"USDT0","asset_issuer":"$b"""")}]}}""" else 500 to "x" }
        val items = runBlocking { history(a, null) }.single().items
        assertEquals(listOf("+1 USDT", "-2 USDT", "-3 USDT", "+4 $FOREIGN_USDT"), items.map { (if (it.incoming) "+" else "-") + it.amount.toPlainString() + " " + it.symbol })
        assertEquals("4.00 $FOREIGN_USDT", transferValue(items.last().amount, items.last().symbol))
    }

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
