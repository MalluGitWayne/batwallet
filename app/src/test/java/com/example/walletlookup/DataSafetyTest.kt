package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Saved payments and backups survive one bad entry. */
class DataSafetyTest {
    private val w = "0x1111111111111111111111111111111111111111@BSC"
    private fun log(n: Int) = (1..n).map { Seen("USDT", "BSC", BigDecimal(it), 1000L * it, "0x$it") }

    @Test fun `one damaged payment entry never costs the others`() {
        val c = FakeContext(); val s = Store(c)
        s.addActivity(w, log(3))
        val p = c.getSharedPreferences("wallet_lookup", 0)
        val broken = p.getString("activity:$w", "")!!.replaceFirst("\"amt\":\"2\"", "\"amt\":\"\"")
        p.edit().putString("activity:$w", broken).apply()
        assertEquals(listOf("0x1", "0x3"), s.loadActivity(w).map { it.hash })
        s.addActivity(w, listOf(Seen("USDT", "BSC", BigDecimal(9), 9000L, "0x9")))
        assertEquals(listOf("0x9", "0x1", "0x3"), s.loadActivity(w).map { it.hash })
        // The damaged text is kept aside, and goes with the wallet.
        assertEquals(broken, p.getString("damaged_activity:$w", null))
        s.forget(w)
        assertEquals(null, p.getString("damaged_activity:$w", null))
    }

    @Test fun `a payment log is read once, and again when it changed`() {
        val s = Store(FakeContext())
        s.addActivity(w, log(2))
        val first = s.loadActivity(w)
        assertTrue(first === s.loadActivity(w))
        s.addActivity(w, listOf(Seen("USDT", "BSC", BigDecimal(5), 5000L, "0x5")))
        assertEquals(listOf("0x5", "0x1", "0x2"), s.loadActivity(w).map { it.hash })
        // Another phone's (or test's) log of the same address is never mixed up with it.
        assertEquals(emptyList<Seen>(), Store(FakeContext()).loadActivity(w))
    }

    @Test fun `a cut-off payment log keeps its whole entries`() {
        val c = FakeContext(); val s = Store(c)
        s.addActivity(w, log(4))
        val p = c.getSharedPreferences("wallet_lookup", 0)
        val full = p.getString("activity:$w", "")!!
        p.edit().putString("activity:$w", full.dropLast(20)).apply()
        assertEquals(listOf("0x1", "0x2", "0x3"), s.loadActivity(w).map { it.hash })
        assertTrue(readActivity("nonsense").let { it.first.isEmpty() && it.second })
        assertEquals(emptyList<Seen>() to false, readActivity("[]"))
    }

    private val tron = "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL"

    @Test fun `one bad backup entry is left out, the rest restores`() {
        val json = """{"app":"Batwallet","version":2,"wallets":[5,null,"x",{"name":"no address"},{"name":["odd"],"address":"$tron"},{"name":"Ok","address":"$w"}]}"""
        assertEquals(listOf(tron, w), parseBackup(json).map { it.address })
        assertEquals(4, backupSkipped(json))
    }

    @Test fun `a failed restore says what is wrong`() {
        fun say(text: String) = try { parseBackup(text); "ok" } catch (e: Exception) { restoreError(text, e) }
        assertEquals("That file isn't a Batwallet backup.", say("hello"))
        assertEquals("That file isn't a Batwallet backup.", say("""{"a":1}"""))
        assertEquals("Couldn't open the file", say(""))
        assertEquals("This backup file is damaged", say("""{"app":"Batwallet","version":2,"wallets":[{"name":"A","addr"""))
        assertTrue(restoreError("[]", IllegalStateException()).startsWith("Something went wrong"))
    }

    // What each version wrote, taken from its own exportJson.
    private val v213 = """{"app":"Batwallet","version":2,"wallets":[
        {"name":"Main","address":"$w","group":"Trust","contact":false,"pinned":true,"platform":"","note":"n","archived":false},
        {"name":"Old","address":"$tron","group":"","contact":false,"pinned":false,"platform":"OKX","note":"","archived":true}],
        "etherscan_key":"K","group_order":["Trust","OKX"]}"""
    private val v224 = """{"app":"Batwallet","version":2,"wallets":[
        {"name":"Main","address":"$w","group":"Trust","contact":false,"pinned":true,"platform":"","note":"n","archived":false,"muted":true,"silent":false}],
        "etherscan_key":"K","group_order":["Trust"],"tx_notes":{"0xab":"rent"}}"""
    private val v232 = """{"app":"Batwallet","version":2,"wallets":[
        {"name":"Main","address":"$w","group":"Trust","contact":false,"pinned":true,"platform":"","note":"n","archived":false,"muted":false,"silent":true}],
        "group_order":["Trust"],"settings":{"theme":"DIM","language":"ru","currency":"INR","hide_small":true,"wallet_sort":"NAME","alert_min":10,
        "big_payment":500,"quiet_hours":true,"quiet_from":22,"quiet_to":8},"tx_notes":{"0xab":"rent"}}"""

    @Test fun `backups from 21 to 23 dot 2 still restore`() {
        val old = parseBackup(v213)
        assertEquals(listOf("Main", "Old"), old.map { it.name })
        assertEquals(listOf("Trust", "OKX"), old.map { it.group })
        assertTrue(old[0].pinned && old[1].archived && old[0].note == "n")
        assertEquals("K", parseBackupKey(v213))
        assertEquals(listOf("Trust", "OKX"), parseBackupGroupOrder(v213))

        val mid = Store(FakeContext())
        mid.saveAddresses(parseBackup(v224)); mid.importSettings(v224); mid.importTxNotes(v224)
        assertTrue(mid.loadAddresses().single().muted)
        assertEquals("rent", mid.txNote("0xAB"))

        val s = Store(FakeContext())
        s.saveAddresses(parseBackup(v232)); s.importSettings(v232); s.importTxNotes(v232); s.importGroupOrder(v232)
        assertTrue(s.loadAddresses().single().silent)
        assertEquals(listOf(ThemeMode.DIM, "ru", WalletSort.NAME, 10, 500), listOf(s.theme, s.language, s.walletSort, s.alertMin, s.bigPayment))
        assertEquals(listOf(true, true, 22, 8), listOf(s.hideSmall, s.quietHours, s.quietFrom, s.quietTo))
        assertEquals(Fiat.INR, parseBackupCurrency(v232))
        // Through a password-protected file, and written again by this version.
        assertEquals(v232, BackupCrypto.decrypt(BackupCrypto.encrypt(v232, "pw"), "pw"))
        assertEquals(s.loadAddresses(), parseBackup(s.exportJson()))
        assertEquals(0, backupSkipped(s.exportJson()))
    }

    @Test fun `a backup brings the payment history to a new phone, once`() {
        val old = Store(FakeContext())
        old.saveAddresses(listOf(SavedAddress("Main", w), SavedAddress("Old", tron, archived = true), SavedAddress("Empty", "0x2222222222222222222222222222222222222222")))
        // Two equal payments without details are two payments; a sent one keeps its sign, sender and receiver.
        val same = Seen("USDT", "BSC", BigDecimal("5"), 50_000_000L)
        val mine = listOf(Seen("USDT", "BSC", BigDecimal("-12.345678"), 90_000_000L, "0xabc", "0xfrom", "0xto"), same, same)
        old.addActivity(w, mine)
        old.addActivity(tron, listOf(Seen("TRX", "Tron", BigDecimal("7"), 3000L, "t1")))
        val file = BackupCrypto.decrypt(BackupCrypto.encrypt(old.exportJson(), "pw"), "pw")

        val s = Store(FakeContext())
        fun restore(json: String) { s.saveAddresses((s.loadAddresses() + parseBackup(json)).distinctBy { sameKey(it.address) }); s.importPayments(json) }
        restore(file)
        assertEquals(mine, s.loadActivity(w))
        assertEquals(old.loadActivity(tron), s.loadActivity(tron))
        assertEquals(paymentTotals(old, 0, Long.MAX_VALUE).let { it.inCount to it.outCount }, paymentTotals(s, 0, Long.MAX_VALUE).let { it.inCount to it.outCount })
        // Restored again, and after this phone logged one of its own: nothing double, nothing lost, newest first.
        val new = Seen("USDT", "BSC", BigDecimal(1), 99_000_000L, "0xnew")
        s.addActivity(w, listOf(new))
        restore(file)
        assertEquals(listOf(new) + mine, s.loadActivity(w))
    }

    @Test fun `a damaged or foreign payment history never stops a restore`() {
        val s = Store(FakeContext()); s.saveAddresses(listOf(SavedAddress("Main", w)))
        s.addActivity(w, log(1))
        for (bad in listOf("5", "null", "[]", "{}", "{\"$w\":7}", "{\"$tron\":[{\"sym\":\"USDT\"}]}")) s.importPayments("{\"wallets\":[],\"payments\":$bad}")
        s.importPayments("nonsense"); s.importPayments(v232)
        assertEquals(log(1), s.loadActivity(w))
        // One bad entry: the good one beside it still comes in, under the wallet's own spelling of the address.
        val a = "0x" + "aB".repeat(20) + "@BSC"
        s.saveAddresses(s.loadAddresses() + SavedAddress("Mixed", a)); s.addActivity(a, log(1))
        s.importPayments("""{"payments":{"${"0x" + "ab".repeat(20)}@BSC":[{"sym":"USDT"},{"sym":"USDT","net":"BSC","amt":"3","t":9000,"hash":"0x3"}]}}""")
        assertEquals(listOf("0x3", "0x1"), s.loadActivity(a).map { it.hash })
    }

    @Test fun `one bad setting never stops the others`() {
        val s = Store(FakeContext())
        s.importSettings("""{"settings":{"theme":"PINK","language":7,"wallet_sort":null,"alert_min":"x","big_payment":100,"quiet_from":99}}""")
        assertEquals(listOf(ThemeMode.SYSTEM, "en", WalletSort.CUSTOM, 0, 100, 23), listOf(s.theme, s.language, s.walletSort, s.alertMin, s.bigPayment, s.quietFrom))
    }
}
