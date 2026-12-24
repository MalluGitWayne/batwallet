package com.example.walletlookup

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** TON wallets, with services that refuse whatever goes over their documented free limit. */
class TonTest {
    private val usdt = ConcurrentHashMap<String, Long>()
    private val times = ConcurrentHashMap<String, MutableList<Long>>()
    private var status = 200
    private var events = JSONArray()
    private lateinit var c: FakeContext
    private lateinit var s: Store

    companion object { private var nr = 0 }
    /** A new wallet each time, as "0:…" and in the form wallets show. */
    private fun raw() = "0:" + "%064x".format(0x7000 + ++nr)

    private fun params(u: String, name: String) = u.substringAfter("?").split("&").filter { it.startsWith("$name=") }
        .map { tonRawKey(java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8"))!! }

    @Before fun phone() {
        c = FakeContext(); s = Store(c); historyPrefs = c.getSharedPreferences("history", 0)
        s.alertsEnabled = true; s.currency = Fiat.USDT
        Alerts.appResumed = true; Alerts.appUnlocked = true
        Fake.answer = { u, _ ->
            val host = u.substringAfter("https://").substringBefore("/")
            val gap = mapOf("tonapi.io" to 4_000, "toncenter.com" to 1_000)[host]
            val now = System.currentTimeMillis()
            val list = times.getOrPut(host) { CopyOnWriteArrayList() }
            val last = list.lastOrNull(); list += now
            when {
                gap != null && last != null && now - last < gap -> 429 to "too many"
                status != 200 -> status to "down"
                "accountStates" in u -> 200 to JSONObject().put("accounts", JSONArray(params(u, "address").filter { usdt.containsKey(it) }
                    .map { JSONObject().put("address", it.uppercase()).put("balance", "2000000000").put("status", "active") })).toString()
                "jetton/wallets" in u -> 200 to JSONObject().put("jetton_wallets", JSONArray(params(u, "owner_address").filter { (usdt[it] ?: 0) > 0 }
                    .map { JSONObject().put("owner", it.uppercase()).put("balance", "${usdt[it]}") })).toString()
                "/events?" in u -> 200 to JSONObject().put("events", events).toString()
                "tonapi.io/v2/accounts" in u -> 200 to """{"address":"x","balance":0,"status":"nonexist"}"""
                else -> 500 to "x"
            }
        }
    }
    @After fun off() { Alerts.appResumed = false; Alerts.appUnlocked = false; askTogether(emptyList()); Fake.answer = { u, _ -> 500 to "no fake for $u" } }

    private fun check() = runBlocking { Alerts.checkWallets(c) }
    private fun log(w: String) = s.loadActivity(w).map { it.amount.stripTrailingZeros().toPlainString() + " " + it.symbol }

    @Test fun `five ton wallets are read with two requests and all of them alert`() {
        val raws = List(5) { raw() }
        raws.forEach { usdt[it] = 10_000_000 }
        // Two in the form wallets show, three raw.
        val saved = raws.mapIndexed { i, r -> if (i < 2) tonFriendly(r)!! else r }
        s.saveAddresses(saved.mapIndexed { i, a -> SavedAddress("T$i", a) })
        check()
        assertEquals(2, times.getValue("toncenter.com").size)
        assertEquals(null, times["tonapi.io"])
        // Two are paid between the same two checks: both are logged, one with its sender (tonapi's one request).
        usdt[raws[0]] = 11_000_000; usdt[raws[4]] = 13_000_000
        val from = raw()
        fun paid(to: String, amount: Long, id: String) = JSONObject().put("event_id", id).put("timestamp", System.currentTimeMillis() / 1000).put("actions",
            JSONArray().put(JSONObject().put("status", "ok").put("JettonTransfer", JSONObject().put("amount", "$amount")
                .put("jetton", JSONObject().put("address", USDT_TON_RAW)).put("sender", JSONObject().put("address", from)).put("recipient", JSONObject().put("address", to)))))
        events = JSONArray().put(paid(raws[0], 1_000_000, "h1")).put(paid(raws[4], 3_000_000, "h2"))
        // Later than the answers are kept.
        (Class.forName("com.example.walletlookup.LookupKt").getDeclaredField("tonStates").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
        check()
        assertEquals(listOf("1 USDT"), log(saved[0]))
        assertEquals(listOf("3 USDT"), log(saved[4]))
        assertEquals(listOf("h1", tonFriendly(from)), s.loadActivity(saved[0]).single().let { listOf(it.hash, it.from) })
        assertEquals("h2", s.loadActivity(saved[4]).single().hash)
        // Never more than allowed.
        assertTrue(times.getValue("tonapi.io").zipWithNext { x, y -> y - x }.all { it >= 4_000 })
        assertTrue(times.getValue("toncenter.com").zipWithNext { x, y -> y - x }.all { it >= 1_000 })
    }

    @Test fun `no answer is never an empty wallet, and a never used one reads as empty`() = runBlocking {
        val r = raw(); usdt[r] = 5_000_000
        status = 500
        assertTrue(lookup(r, AddrType.TON, withPrices = false).single().error != null)
        status = 200
        val new = raw()
        val res = lookup(new, AddrType.TON, withPrices = false).single()
        assertEquals(null, res.error)
        assertEquals(0, res.usdt.signum())
        assertEquals("Not set up yet (normal until it sends)", res.rows.first { it.first == "Status" }.second)
    }
}
