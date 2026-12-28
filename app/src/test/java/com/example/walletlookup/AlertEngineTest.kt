package com.example.walletlookup

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap

/** The whole payment check, with a made-up phone and made-up services ([FakeContext], [Fake]). */
class AlertEngineTest {
    private val usdt = "0x55d398326f99059ff775485246999027b3197955"
    private val usdc = "0x8ac76a51cc950d9822d68b83fe1ad97b32cd580d"
    private val shop = "0x9999999999999999999999999999999999999999"
    private class Held(val usdt: String, val usdc: String = "0", val bnb: String = "1")
    private val chain = ConcurrentHashMap<String, Held>()
    private val transfers = ConcurrentHashMap<String, JSONArray>()
    private lateinit var c: FakeContext
    private lateinit var s: Store

    companion object { private var nr = 0 }
    /** A new address each time: some answers are remembered for a while. */
    private fun address() = "0x" + "%040x".format(0xabc000 + ++nr)

    private fun wei(v: String) = "0x" + BigDecimal(v).movePointRight(18).toBigInteger().toString(16)
    private fun transfer(hash: String, token: String, from: String, to: String, amount: String, at: Long = System.currentTimeMillis()) =
        JSONObject().put("timestamp", at / 1000).put("transactionHash", hash).put("type", "transfer").put("from", from).put("to", to)
            .put("value", BigDecimal(amount).movePointRight(18).toBigInteger().toString()).put("tokenInfo", JSONObject().put("address", token))

    private fun bscAnswer(body: String): String {
        val out = JSONArray(); val arr = JSONArray(body)
        for (i in 0 until arr.length()) {
            val q = arr.getJSONObject(i); val id = q.getInt("id"); val p = q.getJSONArray("params").get(0)
            val a = "0x" + (if (p is JSONObject) p.getString("data") else p.toString()).lowercase().takeLast(40)
            val h = chain.getValue(a)
            out.put(JSONObject().put("id", id).put("result", when (id) { 1 -> wei(h.bnb); 2 -> "0x5"; 10 -> wei(h.usdt); else -> wei(h.usdc) }))
        }
        return out.toString()
    }
    private val normal: (String, String) -> Pair<Int, String> = { u, b -> when {
        "bsc" in u && b.startsWith("[") -> 200 to bscAnswer(b)
        "getAddressHistory" in u -> 200 to JSONObject().put("operations",
            transfers[u.substringAfter("getAddressHistory/").substringBefore("?").lowercase()] ?: JSONArray()).toString()
        "getAddressTransactions" in u -> 200 to "[]"
        "coinmarketcap" in u -> 200 to """{"data":[{"id":1839,"quotes":[{"price":600,"percentChange24h":1}]}]}"""
        else -> 503 to "down"
    } }

    @Before fun phone() {
        c = FakeContext(); s = Store(c); historyPrefs = c.getSharedPreferences("history", 0)
        s.alertsEnabled = true; s.currency = Fiat.USDT
        // "The app is on screen": payments are logged, no notification has to be built.
        Alerts.appResumed = true; Alerts.appUnlocked = true
        Fake.answer = normal
        forgetPaces()
    }
    @After fun off() { Alerts.appResumed = false; Alerts.appUnlocked = false; Fake.answer = { u, _ -> 500 to "no fake for $u" } }

    private fun check() = runBlocking { Alerts.checkWallets(c) }
    private fun log(w: String) = s.loadActivity(w).map { it.amount.stripTrailingZeros().toPlainString() + " " + it.symbol }
    private fun wallet(name: String = "Main", group: String = ""): Pair<String, String> {
        val a = address(); s.saveAddresses(s.loadAddresses() + SavedAddress(name, "$a@BSC", group)); return a to "$a@BSC"
    }

    @Test fun `an empty answer moves no money`() {
        val (a, w) = wallet(); chain[a] = Held("100"); check()
        // Every node answers the USDT question with an empty "0x".
        Fake.answer = { u, b -> if ("bsc" in u && b.startsWith("[")) 200 to bscAnswer(b).replace(wei("100"), "0x") else normal(u, b) }
        check()
        Fake.answer = normal; check()
        assertEquals(emptyList<String>(), log(w))
    }

    @Test fun `one node running behind moves no money`() {
        val (a, w) = wallet(); chain[a] = Held("100"); check()
        var asked = 0
        Fake.answer = { u, b -> if ("bsc" in u && b.startsWith("[") && asked++ == 0) 200 to bscAnswer(b).replace(wei("100"), "0x0") else normal(u, b) }
        check(); check()
        assertEquals(emptyList<String>(), log(w))
    }

    @Test fun `each wallet says when it was last really checked`() {
        val (a, w) = wallet(); val (b, w2) = wallet("Two"); chain[a] = Held("100"); chain[b] = Held("5")
        val archived = SavedAddress("Old", "${address()}@BSC", archived = true); s.saveAddresses(s.loadAddresses() + archived)
        assertEquals(0L, Alerts.lastAnswered(c, w))
        val t = System.currentTimeMillis(); check()
        val first = Alerts.lastAnswered(c, w)
        assertTrue(first >= t && Alerts.lastAnswered(c, w2) >= t)
        // One wallet's network stops answering: its time stands still, the other's goes on.
        Thread.sleep(5)
        Fake.answer = { u, body -> if ("bsc" in u && a.drop(2) in body.lowercase()) 503 to "down" else normal(u, body) }
        check()
        assertEquals(first, Alerts.lastAnswered(c, w)); assertTrue(Alerts.lastAnswered(c, w2) > first)
        // Back again, with a payment to log: that counts as checked too.
        Fake.answer = normal; chain[a] = Held("150"); check()
        assertEquals(listOf("50 USDT"), log(w)); assertTrue(Alerts.lastAnswered(c, w) > first)
        assertTrue(!Alerts.watches(archived)); assertEquals(0L, Alerts.lastAnswered(c, archived.address))
        // Alerts off: nothing is checked, so the time doesn't move.
        val last = Alerts.lastAnswered(c, w); s.alertsEnabled = false; Thread.sleep(5); check()
        assertEquals(last, Alerts.lastAnswered(c, w))
    }

    @Test fun `overdue depends on the alert mode`() {
        val min = 60_000L; val now = 1000 * min
        assertEquals(listOf(false, true, true), listOf(now - 14 * min, now - 16 * min, 0L).map { Alerts.overdue(it, now, instant = true) })
        assertEquals(listOf(false, true, true), listOf(now - 59 * min, now - 61 * min, 0L).map { Alerts.overdue(it, now, instant = false) })
    }

    @Test fun `a real send is logged in the same check`() {
        val (a, w) = wallet(); chain[a] = Held("100"); check()
        chain[a] = Held("0", bnb = "0.9999")
        val t = System.currentTimeMillis(); check()
        assertEquals(listOf("-100 USDT"), log(w))
        assertTrue(System.currentTimeMillis() - t < 5_000)
    }

    @Test fun `a real send counts even when the second look fails or lags`() {
        val (a, w) = wallet(); chain[a] = Held("100"); check()
        chain[a] = Held("0")
        var asked = 0
        Fake.answer = { u, b -> if ("bsc" in u && b.startsWith("[") && asked++ > 0) 503 to "down" else normal(u, b) }
        check()
        assertEquals(listOf("-100 USDT"), log(w))

        val (a2, w2) = wallet("Two"); Fake.answer = normal; chain[a2] = Held("70"); check()
        chain[a2] = Held("0"); asked = 0
        // The first and third answers show the send, the second is from a node running behind.
        Fake.answer = { u, b -> if ("bsc" in u && b.startsWith("[") && a2.drop(2) in b && asked++ == 1) 200 to bscAnswer(b).replace("\"id\":10,\"result\":\"0x0\"", "\"id\":10,\"result\":\"${wei("70")}\"").replace("\"result\":\"0x0\",\"id\":10", "\"result\":\"${wei("70")}\",\"id\":10") else normal(u, b) }
        check()
        assertEquals(listOf("-70 USDT"), log(w2))
    }

    @Test fun `both sides of a swap get their details`() {
        val (a, w) = wallet(); chain[a] = Held("100"); check()
        chain[a] = Held("50", usdc = "49.9", bnb = "0.9999")
        transfers[a] = JSONArray().put(transfer("0xswap", usdt, a, shop, "50")).put(transfer("0xswap", usdc, shop, a, "49.9"))
        check()
        assertEquals(mapOf("USDT" to "0xswap", "USDC" to "0xswap"), s.loadActivity(w).associate { it.symbol to it.hash })
        assertEquals(shop, s.loadActivity(w).single { it.symbol == "USDC" }.from)
    }

    @Test fun `a network that was down at the first check is still known after a restart`() {
        val a = address(); chain[a] = Held("0")
        s.saveAddresses(listOf(SavedAddress("All", a))); check() // only BSC answers
        // Kept in the phone's storage, nowhere else.
        assertTrue("Ethereum" in c.getSharedPreferences("alerts", 0).getString("missing:$a", "")!!.split("|"))
        // The app itself read 100 USDT on Ethereum since; 50 more came in before the next check.
        s.saveCache(a, Cached(listOf(ChainResult("Ethereum", usdt = BigDecimal(100), nativeSym = "ETH", active = true)), System.currentTimeMillis()))
        Fake.answer = { u, b -> if ("ethereum-rpc" in u && b.startsWith("[")) {
            val arr = JSONArray(b); val out = JSONArray()
            for (i in 0 until arr.length()) { val id = arr.getJSONObject(i).getInt("id"); out.put(JSONObject().put("id", id).put("result", if (id == 10) "0x" + 150_000_000L.toString(16) else "0x0")) }
            200 to out.toString()
        } else normal(u, b) }
        check()
        assertEquals(listOf("50 USDT"), log(a))
        assertTrue("Ethereum" !in c.getSharedPreferences("alerts", 0).getString("missing:$a", "")!!.split("|"))
        s.saveAddresses(emptyList()); val (b, _) = wallet(); chain[b] = Held("1"); check(); check()
        assertEquals(null, c.getSharedPreferences("alerts", 0).getString("missing:$a", null))
    }

    private fun fullCheckDue() = Alerts::class.java.getDeclaredField("lastFullCheck").apply { isAccessible = true }.setLong(Alerts, 0L)
    /** A few answers are remembered for 20 seconds: as if that time had passed. */
    private fun later() = (Class.forName("com.example.walletlookup.ExtrasKt").getDeclaredField("bscStableCache").apply { isAccessible = true }
        .get(null) as MutableMap<*, *>).clear()

    @Test fun `a deposit the exchange took away between two checks is logged once`() {
        val (a, w) = wallet("Binance"); chain[a] = Held("0")
        val old = System.currentTimeMillis() - 3_600_000
        transfers[a] = JSONArray().put(transfer("0xold", usdt, shop, a, "7", old))
        s.saveCache(w, Cached(listOf(ChainResult("BSC", nativeSym = "BNB", active = true)), System.currentTimeMillis()))
        fullCheckDue(); check(); later(); fullCheckDue(); check()
        assertEquals(emptyList<String>(), log(w)) // payments from before aren't new
        transfers[a] = JSONArray().put(transfer("0xout", usdt, a, shop, "25", System.currentTimeMillis() + 1_200_000))
            .put(transfer("0xin", usdt, shop, a, "25", System.currentTimeMillis() + 1_000)).put(transfer("0xold", usdt, shop, a, "7", old))
        later(); check()
        assertEquals(emptyList<String>(), log(w)) // only every 10 minutes
        fullCheckDue(); check(); later(); fullCheckDue(); check()
        assertEquals(listOf("25 USDT"), log(w))
        assertEquals("0xin", s.loadActivity(w).single().hash)
        // One seen as a normal balance change isn't logged a second time by the next look.
        chain[a] = Held("40")
        transfers[a] = JSONArray().put(transfer("0xin2", usdt, shop, a, "40", System.currentTimeMillis() + 2_000))
        later(); check(); later(); fullCheckDue(); check()
        assertEquals(listOf("40 USDT", "25 USDT"), log(w))
    }

    // ----- Tron without TRX -----
    private val tron = "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL"
    private fun tronAnswers(sun: () -> Long?): (String, String) -> Pair<Int, String> = { u, b -> when {
        "getaccount" in u -> 200 to "{}"
        "trongrid.io/v1/accounts" in u -> 200 to """{"data":[],"success":true}"""
        "triggerconstantcontract" in u -> sun()?.let { 200 to """{"result":{"result":true},"constant_result":["${"%064x".format(it)}"]}""" } ?: (503 to "down")
        else -> normal(u, b)
    } }

    @Test fun `tron usdt without trx is seen, also when only the backup answers`() = runBlocking {
        Fake.answer = tronAnswers { 25_500_000L }
        fun usdt() = runBlocking { lookup(tron, AddrType.TRON, withPrices = false).single() }
        assertEquals("25.5", usdt().usdt.stripTrailingZeros().toPlainString())
        assertTrue(usdt().active)
        val inner = Fake.answer
        Fake.answer = { u, b -> if ("trongrid.io" in u) 500 to "down" else if ("getaccount" in u) 200 to "{}" else inner(u, b) }
        assertEquals("25.5", usdt().usdt.stripTrailingZeros().toPlainString())
        // The contract doesn't answer: the network failed, it never reads as 0.
        Fake.answer = tronAnswers { null }
        assertTrue(usdt().error != null)
    }

    @Test fun `after the update old tron usdt is no payment, new usdt is`() {
        s.saveAddresses(listOf(SavedAddress("T", tron)))
        // What the old version had saved.
        s.saveSnapshot(tron, mapOf("USDT|Tron" to BigDecimal.ZERO, "USDC|Tron" to BigDecimal.ZERO, "TRX|Tron" to BigDecimal.ZERO))
        // Not even when the first try fails.
        Fake.answer = tronAnswers { null }; check()
        Fake.answer = tronAnswers { 25_000_000L }; check(); check()
        assertEquals(emptyList<String>(), log(tron))
        Fake.answer = tronAnswers { 26_000_000L }; check()
        assertEquals(listOf("1 USDT"), log(tron))
        Fake.answer = tronAnswers { 0L }; check()
        assertEquals(listOf("-26 USDT", "1 USDT"), log(tron))
    }

    @Test fun `a new tron wallet's first payment alerts`() {
        s.saveAddresses(listOf(SavedAddress("T", tron)))
        Fake.answer = tronAnswers { 0L }; check()
        Fake.answer = tronAnswers { 1_000_000L }; check()
        assertEquals(listOf("1 USDT"), log(tron))
    }

    @Test fun `the one-time renewal leaves other wallets alone`() {
        val (a, w) = wallet(); chain[a] = Held("150")
        s.saveSnapshot(w, mapOf("USDT|BSC" to BigDecimal(100), "USDC|BSC" to BigDecimal.ZERO, "BNB|BSC" to BigDecimal.ONE))
        check()
        assertEquals(listOf("50 USDT"), log(w))
    }

    // ----- Optimism's two USDT contracts -----
    private val opOld = "0x94b008aa00579c1307b0ef2c499ad98a8ce58e58"
    private val opNew = "0x01bff41798a0bcf287b996046ca68b395dbc1071"

    @Test fun `stellar's usdt from another issuer doesn't count, and only new payments alert`() {
        val a = "GAHK7EEG2WWHVKDNT4CEQFZGKF2LGDSW2IVM4S5DP42RBW3K6BTODB4A"
        val real = "GA5ZSEJYB37JRC5AVCIA5MOP4RHTM335X2KGX3IHOJAPP5RE34K4KZVN"
        val other = "GCQTGZQQ5G4PTM2GL7CDIFKUBIPEC52BROAQIAPW53XBRJVN6ZJVTG6V"
        s.saveAddresses(listOf(SavedAddress("St", a)))
        // 23.2 saw the other issuer's 100 as USDT.
        s.saveSnapshot(a, mapOf("USDT|Stellar" to BigDecimal(100), "USDC|Stellar" to BigDecimal(40), "XLM|Stellar" to BigDecimal(5)))
        var usdc = "40.0000000"; var records = ""
        Fake.answer = { u, b -> when {
            "/payments" in u -> 200 to """{"_embedded":{"records":[$records]}}"""
            "horizon" in u -> 200 to """{"balances":[{"asset_type":"native","balance":"5.0000000"},
                {"asset_type":"credit_alphanum12","asset_code":"USDC","asset_issuer":"$real","balance":"$usdc"},
                {"asset_type":"credit_alphanum4","asset_code":"USDT","asset_issuer":"$other","balance":"100.0000000"}]}"""
            else -> normal(u, b)
        } }
        val shown = runBlocking { lookup(a, AddrType.STELLAR, withPrices = false).single() }
        assertEquals(0, shown.usdt.signum())
        assertEquals("40.00", shown.rows.single { it.first == "USDC (Stellar)" }.second)
        assertEquals("100.00", shown.rows.single { it.first == FOREIGN_USDT }.second)
        // First check after the update: USDT going from 100 to 0 is no payment.
        check()
        assertEquals(emptyList<String>(), log(a))
        // 7 arrive from another network, through the contract: one alert, with its transaction.
        usdc = "47.0000000"
        records = """{"type":"invoke_host_function","created_at":"${java.time.Instant.now()}","transaction_hash":"${"c".repeat(64)}",
            "asset_balance_changes":[{"asset_type":"credit_alphanum12","asset_code":"USDC","asset_issuer":"$real","type":"mint","to":"$a","amount":"7.0000000"}]}"""
        check()
        assertEquals(listOf("7 USDC"), log(a))
        assertEquals("c".repeat(64), s.loadActivity(a).single().hash)
    }

    @Test fun `on a stellar deposit address the other issuer's usdt is not logged`() {
        val a = "GAHK7EEG2WWHVKDNT4CEQFZGKF2LGDSW2IVM4S5DP42RBW3K6BTODB4A"
        s.saveAddresses(listOf(SavedAddress("Ex", a, exchange = true)))
        var records = ""
        fun paid(id: String, code: String, issuer: String) = """{"type":"payment","created_at":"${java.time.Instant.now()}","transaction_hash":"${id.repeat(64)}",
            "from":"$issuer","to":"$a","amount":"25","asset_type":"credit_alphanum12","asset_code":"$code","asset_issuer":"$issuer"}"""
        Fake.answer = { u, b -> when {
            "/payments" in u -> 200 to """{"_embedded":{"records":[$records]}}"""
            "horizon" in u -> 200 to """{"balances":[{"asset_type":"native","balance":"5.0000000"}]}"""
            else -> normal(u, b)
        } }
        val shown = runBlocking { lookup(a, AddrType.STELLAR, withPrices = false) }
        s.saveCache(a, Cached(shown, System.currentTimeMillis()))
        fullCheckDue(); check(); later()
        records = paid("d", "USDC", "GA5ZSEJYB37JRC5AVCIA5MOP4RHTM335X2KGX3IHOJAPP5RE34K4KZVN") + "," +
            paid("e", "USDT", "GCQTGZQQ5G4PTM2GL7CDIFKUBIPEC52BROAQIAPW53XBRJVN6ZJVTG6V")
        fullCheckDue(); check()
        assertEquals(listOf("25 USDC"), log(a))
    }

    @Test fun `optimism's newer usdt counts, is no payment after the update, and alerts from then on`() {
        val a = address(); val w = "$a@Optimism"
        s.saveAddresses(listOf(SavedAddress("O", w)))
        s.saveSnapshot(w, mapOf("USDT|Optimism" to BigDecimal(10), "USDC|Optimism" to BigDecimal(3), "ETH|Optimism" to BigDecimal.ONE))
        var new = 40L; var usdc = 3L; val sent = JSONArray()
        Fake.answer = { u, b -> when {
            "optimism" in u && b.startsWith("[") -> {
                val arr = JSONArray(b); val out = JSONArray()
                for (i in 0 until arr.length()) {
                    val q = arr.getJSONObject(i); val to = (q.getJSONArray("params").get(0) as? JSONObject)?.getString("to")?.lowercase()
                    fun six(v: Long) = "0x" + (v * 1_000_000).toString(16)
                    out.put(JSONObject().put("id", q.getInt("id")).put("result", when (to) {
                        null -> if (q.getInt("id") == 1) wei("1") else "0x5"
                        opOld -> six(10); opNew -> six(new); else -> six(usdc)
                    }))
                }
                200 to out.toString()
            }
            "optimism.blockscout.com" in u && "token=$opNew" in u.lowercase() -> 200 to JSONObject().put("items", sent).toString()
            "optimism.blockscout.com" in u -> 200 to """{"items":[]}"""
            else -> normal(u, b)
        } }
        val shown = runBlocking { lookup(w, AddrType.EVM, withPrices = false).single() }
        assertEquals("50.00", shown.rows.single { it.first == "USDT (Optimism)" }.second)
        // First check after the update: the 40 were there all along; a USDC payment made meanwhile still counts.
        usdc = 5; check()
        assertEquals(listOf("2 USDC"), log(w))
        new = 41
        sent.put(JSONObject().put("from", JSONObject().put("hash", shop)).put("to", JSONObject().put("hash", a)).put("total", JSONObject().put("value", "1000000").put("decimals", "6"))
            .put("transaction_hash", "0xop").put("timestamp", java.time.Instant.now().toString()))
        check(); check()
        assertEquals(listOf("1 USDT", "2 USDC"), log(w))
        assertEquals(listOf("0xop", shop), s.loadActivity(w).first().let { listOf(it.hash, it.from) })
    }

    @Test fun `which of three readings counts`() {
        fun b(v: Int) = BigDecimal(v)
        assertEquals(b(0), believe(b(0), b(0)) { error("not asked") })
        assertEquals(b(0), believe(b(0), null) { error("not asked") })
        assertEquals(b(100), believe(b(0), b(100)) { b(100) })
        assertEquals(b(0), believe(b(0), b(100)) { b(0) })
        assertEquals(b(0), believe(b(0), b(100)) { null })
        assertEquals(b(50), believe(b(0), b(100)) { b(50) })
    }
}
