package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which saved wallets are accounts at an exchange. */
class ExchangeAccountTest {
    private val a = "0x1111111111111111111111111111111111111111"
    private val hot = "0x28C6c06298d514Db089934071355E5743bf21d60" // Binance's own
    private fun on(name: String, folder: String = "", chosen: Boolean? = null) = SavedAddress(name, a, folder, exchange = chosen).onExchange

    @Test fun `wallets that were right before stay exchange accounts`() {
        for (n in listOf("Binance", "binance", "Bybit 2", "gate.io", "Binance deposit", "My Binance", "Binance USDT", "OKX main", "Crypto.com")) assertTrue(n, on(n))
        for (f in listOf("Binance", "Bybit", "OKX", "Coinbase")) assertTrue(f, on("Main", f))
        assertTrue(on("Binance", "Trust Wallet"))
        assertTrue(on("rent", "Binance")) // the folder says it
        assertFalse(on("Gateway")); assertFalse(on("Main", "Trust Wallet"))
    }

    @Test fun `an exchange's wallet app and purposes are not`() {
        for (n in listOf("OKX Wallet", "Coinbase Wallet", "Binance rent", "Binance Web3 Wallet", "coinbase wallet 2", "OKX кошелёк", "Binance वॉलेट")) assertFalse(n, on(n))
        assertFalse(on("Main", "OKX Wallet"))
        assertEquals(null, exchangeFor(a, "OKX Wallet · Main"))
        assertEquals("OKX", exchangeFor(a, "OKX · Main"))
        assertEquals(null, exchangeIdentity(a, null, "Coinbase Wallet", "Main"))
    }

    @Test fun `your own choice comes first`() {
        assertTrue(on("OKX Wallet", chosen = true)); assertTrue(on("Ali", chosen = true))
        assertFalse(on("Binance", "Binance", chosen = false))
        assertEquals("OKX", exchangeIdentity(a, null, "", "OKX Wallet", true)?.name)
        assertEquals("Ali", exchangeIdentity(a, null, "", "Ali", true)?.name)
        assertEquals(null, exchangeIdentity(a, null, "Binance", "x", false))
        // An exchange's own known wallet stays one, whatever is chosen.
        assertTrue(knownPlatform(hot) != null)
        assertTrue(SavedAddress("x", hot, exchange = false).onExchange)
    }

    @Test fun `the choice is saved, backed up, and absent in older data`() {
        val s = Store(FakeContext())
        val list = listOf(SavedAddress("A", a, exchange = true), SavedAddress("B", "$a@BSC", exchange = false), SavedAddress("Binance", "$a@Polygon"))
        s.saveAddresses(list)
        assertEquals(list, s.loadAddresses())
        assertEquals(list, parseBackup(s.exportJson()))
        val old = parseBackup("""{"wallets":[{"name":"Binance","address":"$a","silent":false}]}""").single()
        assertEquals(null, old.exchange); assertTrue(old.onExchange)
    }
}
