package com.example.walletlookup

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.net.URLStreamHandlerFactory
import java.util.concurrent.CopyOnWriteArrayList

// Test help: a made-up phone and a made-up internet, so whole flows can be tested without either.

/** Android's saved settings, in memory. */
class MemPrefs : SharedPreferences {
    val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun getString(k: String, d: String?) = map[k] as String? ?: d
    @Suppress("UNCHECKED_CAST") override fun getStringSet(k: String, d: MutableSet<String>?) = map[k] as MutableSet<String>? ?: d
    override fun getInt(k: String, d: Int) = map[k] as Int? ?: d
    override fun getLong(k: String, d: Long) = map[k] as Long? ?: d
    override fun getFloat(k: String, d: Float) = map[k] as Float? ?: d
    override fun getBoolean(k: String, d: Boolean) = map[k] as Boolean? ?: d
    override fun contains(k: String) = map.containsKey(k)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners += l }
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners -= l }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        override fun putString(k: String, v: String?) = apply { puts[k] = v }
        override fun putStringSet(k: String, v: MutableSet<String>?) = apply { puts[k] = v }
        override fun putInt(k: String, v: Int) = apply { puts[k] = v }
        override fun putLong(k: String, v: Long) = apply { puts[k] = v }
        override fun putFloat(k: String, v: Float) = apply { puts[k] = v }
        override fun putBoolean(k: String, v: Boolean) = apply { puts[k] = v }
        override fun remove(k: String) = apply { puts[k] = null }
        override fun clear() = apply { map.clear() }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { puts.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
    }
}

/** Just enough of a phone for [Store] and the alert engine. */
class FakeContext : ContextWrapper(null) {
    val files = java.util.concurrent.ConcurrentHashMap<String, MemPrefs>()
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) { MemPrefs() }
    override fun getApplicationContext(): Context = this
    override fun getPackageName() = "com.malluwayne.batwallet"
}

/** Every https request in the tests is answered by [answer]; nothing leaves the computer. */
object Fake {
    @Volatile var answer: (url: String, body: String) -> Pair<Int, String> = { u, _ -> 500 to "no fake for $u" }
    val asked = CopyOnWriteArrayList<String>()
    private class Conn(u: URL) : HttpURLConnection(u) {
        private val out = ByteArrayOutputStream()
        private var res: Pair<Int, String>? = null
        private fun go(): Pair<Int, String> = res ?: run {
            asked += url.toString() + (if (out.size() > 0) "  BODY " + out.toString().take(160) else "")
            answer(url.toString(), out.toString()).also { res = it }
        }
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = out
        override fun getResponseCode(): Int = go().first
        override fun getInputStream(): InputStream = ByteArrayInputStream(go().second.toByteArray())
        override fun getErrorStream(): InputStream = ByteArrayInputStream(go().second.toByteArray())
    }
    init {
        URL.setURLStreamHandlerFactory(object : URLStreamHandlerFactory {
            override fun createURLStreamHandler(protocol: String): URLStreamHandler? =
                if (protocol != "https") null else object : URLStreamHandler() {
                    override fun openConnection(u: URL): URLConnection = Conn(u)
                }
        })
    }
}

/** Forgets which requests were made: the tests' services have no limits of their own, and a test shouldn't wait for them. */
internal fun forgetPaces() {
    fun field(o: Any, name: String) = o.javaClass.getDeclaredField(name).apply { isAccessible = true }
    val gate = Class.forName("com.example.walletlookup.PlorerGate").let { c -> c.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null) }
    val paces = (Class.forName("com.example.walletlookup.LookupKt").getDeclaredField("PACES").apply { isAccessible = true }.get(null) as Map<*, *>).values.filterNotNull()
    for (p in paces + field(gate, "pace").get(gate)) { field(p, "next").setLong(p, 0L); (field(p, "booked").get(p) as MutableCollection<*>).clear() }
}
