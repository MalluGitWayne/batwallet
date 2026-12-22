package com.example.walletlookup

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Important paths that had no test: backups, totals, lookalikes, pasted text, and what a node's answer turns into. */
class CoreLogicTest {
    private val wallet = "0x1111222233334444555566667777888899990000"

    @After fun resetCurrency() { fiat = Fiat.USD; fiatRate = 1.0 }

    // ---- Backups ----

    @Test fun aBackupKeepsEveryFieldOfAWallet() {
        val json = """{"app":"Batwallet","version":2,"etherscan_key":" K ","group_order":["B","","A"],"wallets":[
            {"name":"Main","address":"$wallet@BSC","group":"Binance","contact":false,"pinned":true,"note":"n","archived":true,"muted":true,"silent":true}]}"""
        val w = parseBackup(json).single()
        assertEquals(SavedAddress("Main", "$wallet@BSC", "Binance", contact = false, pinned = true, platform = "", note = "n",
            archived = true, muted = true, silent = true), w)
        assertEquals("K", parseBackupKey(json))
        assertEquals(listOf("B", "A"), parseBackupGroupOrder(json))
    }

    @Test fun oldBackupsStillOpen() {
        // A bare list, an entry without an address, and a wallet that only had a platform (now its folder).
        val list = parseBackup("""[{"name":"x","address":" "},{"name":"Old","address":"$wallet","platform":"OKX"}]""")
        assertEquals(listOf("OKX"), list.map { it.group })
        assertEquals("", parseBackupKey("[]"))
        assertEquals(emptyList<String>(), parseBackupGroupOrder("[]"))
    }

    @Test fun aFileThatIsNoBackupIsRefused() {
        for (bad in listOf("", "hello", "{}", """{"wallets":5}""")) assertTrue(bad, runCatching { parseBackup(bad) }.isFailure)
    }

    // ---- Totals and money ----

    private fun result(chain: String, usdt: String, usd: String?, active: Boolean = true, error: String? = null) = ChainResult(
        chain = chain, rows = emptyList(), active = active, usdt = BigDecimal(usdt), usdc = BigDecimal.ZERO,
        nativeSym = "ETH", native = BigDecimal.ZERO, usd = usd?.let(::BigDecimal), error = error,
    )

    @Test fun aTotalWithAnUnknownPriceIsUnknownNotTooLow() {
        assertEquals(0, BigDecimal("30").compareTo(totalsOf(listOf(result("A", "10", "10"), result("B", "20", "20"))).usd))
        assertNull(totalsOf(listOf(result("A", "10", "10"), result("B", "20", null))).usd)
        // An unused network without a price changes nothing.
        assertNotNull(totalsOf(listOf(result("A", "10", "10"), result("B", "0", null, active = false))).usd)
    }

    @Test fun amountsAreShownInTheChosenCurrency() {
        fiat = Fiat.USDT
        assertEquals("1,234.50 USDT", money(BigDecimal("1234.5")))
        fiat = Fiat.USD
        assertEquals("$1,234.50", money(BigDecimal("1234.5")))
        fiat = Fiat.GBP; fiatRate = 0.5
        assertEquals("£50.00", money(BigDecimal("100")))
        assertEquals("price unavailable", money(null))
    }

    @Test fun smallCoinAmountsDontShowAsZero() {
        assertEquals("0.0017", fmt(BigDecimal("0.0017")))
        assertEquals("1.2345", fmt(BigDecimal("1.23459")))
        assertEquals("0", fmt(BigDecimal("0")))
        assertEquals("10,000", fmt(BigDecimal("1E+4")))
    }

    // ---- Lookalikes and labels ----

    @Test fun aPoisonedCopyOfASavedAddressIsSpotted() {
        val mine = SavedAddress("Mine", wallet)
        val fake = "0x1111" + "a".repeat(32) + "0000"
        assertEquals(mine, lookalike(fake, listOf(mine)))
        assertNull("the wallet itself", lookalike(wallet.uppercase().replace("0X", "0x"), listOf(mine)))
        assertNull("the same wallet on one network", lookalike("$wallet@BSC", listOf(mine)))
        assertNull("another ending", lookalike("0x1111" + "a".repeat(32) + "0001", listOf(mine)))
    }

    @Test fun aPaymentIsLabelledWithTheWalletSavedForItsNetwork() {
        val names = nameLabels(listOf(
            SavedAddress("Everywhere", wallet), SavedAddress("Bsc one", "$wallet@BSC", "Trust"),
            SavedAddress("Friend", "0x2222222222222222222222222222222222222222", contact = true),
        ))
        assertEquals("Trust · Bsc one", names.labelFor(wallet, "BSC"))
        assertEquals("Everywhere", names.labelFor(wallet, "Polygon"))
        assertEquals("Friend", names.labelFor("0x2222222222222222222222222222222222222222", "BSC"))
        assertNull(names.labelFor("0x3333333333333333333333333333333333333333", "BSC"))
    }

    // ---- Pasted text ----

    @Test fun ordinaryTextHoldsNoAddress() {
        for (s in listOf("", "   ", "hello there", "Total: 1,234.50 USDT", "${wallet.dropLast(1)}", "https://example.com/a?b=c"))
            assertEquals(s, emptyList<String>(), extractAddresses(s))
    }

    @Test fun transactionIdsAreToldFromAddresses() {
        assertTrue(looksLikeTxHash("0x" + "ab".repeat(32)))
        assertTrue(looksLikeTxHash("ab".repeat(32)))
        assertFalse(looksLikeTxHash(wallet))
        assertFalse(looksLikeTxHash("ab".repeat(31)))
    }

    // ---- What a node's answer turns into (a local stand-in node, no internet) ----

    @Test fun balancesAreReadFromANodesAnswer() {
        val r = evmFrom("""[{"id":1,"result":"0xde0b6b3a7640000"},{"id":2,"result":"0x5"},{"id":10,"result":"0x5f5e100"}]""")
        assertEquals(0, BigDecimal.ONE.compareTo(r.native))
        assertEquals(0, BigDecimal("100").compareTo(r.usdt))
        assertTrue(r.active)
    }

    @Test fun aRefusedBalanceFailsTheNetworkInsteadOfReadingAsZero() {
        for (body in listOf(
            """[{"id":1,"result":"0x0"},{"id":2,"result":"0x5"},{"id":10,"error":{"message":"rate limit"}}]""",
            """[{"id":1,"result":"0x0"},{"id":2,"result":"0x5"}]""",
            "<html>busy</html>",
        )) assertTrue(body, runCatching { evmFrom(body) }.isFailure)
    }

    companion object {
        /** Reads a balance from a stand-in node that answers every request with [body]. */
        internal fun evmFrom(body: String): ChainResult = ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use { s ->
                        val input = s.getInputStream().bufferedReader()
                        var length = 0
                        while (true) {
                            val line = input.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                        }
                        repeat(length) { input.read() }
                        val bytes = body.toByteArray()
                        s.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                }
            }
            val chain = EvmChain("Test", listOf("http://127.0.0.1:${server.localPort}/"), "ETH", "ethereum", "", listOf(Token("USDT (T)", "0x1", 6)))
            val evm = Class.forName("com.example.walletlookup.LookupKt")
                .getDeclaredMethod("evm", EvmChain::class.java, String::class.java).apply { isAccessible = true }
            try {
                evm.invoke(null, chain, "0x1111222233334444555566667777888899990000") as ChainResult
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }
}
