package com.example.walletlookup

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.PrintWriter
import java.io.StringWriter

private val LONG_WORD = Regex("[A-Za-z0-9_-]{25,}")
private val NEAR_NAME = Regex("(?i)\\b[a-z0-9_-]+(\\.[a-z0-9_-]+)*\\.(near|tg)\\b")
private val STACK_LINE = Regex("\\s*at [\\w.$<>/@-]+\\([^)]*\\)\\s*")

/**
 * [report] with every address blanked out: an error's text can quote the one it was about. Anything as long as an
 * address with a digit in it (every format the app knows, transaction IDs too), NEAR names, and the [saved] ones
 * literally (an EOS name looks like any word). The lines naming the code where it happened stay as they are.
 */
internal fun withoutAddresses(report: String, saved: List<String> = emptyList()): String {
    val known = saved.map { rawAddress(it) }.filter { it.length >= 3 }.sortedByDescending { it.length }
    return report.split("\n").joinToString("\n") { line ->
        if (STACK_LINE.matches(line)) return@joinToString line
        var out = line
        known.forEach { out = out.replace(it, "[address]", ignoreCase = true) }
        LONG_WORD.replace(out) { m -> if (m.value.any(Char::isDigit) || detect(m.value) != null) "[address]" else m.value }
            .let { NEAR_NAME.replace(it, "[address]") }
    }
}

/**
 * Saves the error behind any crash so it can be shared from Settings on the next launch.
 * Nothing is sent anywhere automatically.
 */
class BatApp : Application() {
    // Installed in attachBaseContext (not onCreate) so crashes during app start-up are caught too.
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                val report = buildString {
                    appendLine("Batwallet ${appVersion(base)} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("${Build.MANUFACTURER} ${Build.MODEL} · thread ${thread.name}")
                    appendLine()
                    append(trace.take(12_000))
                }.let { withoutAddresses(it, savedAddresses(base)) }
                // commit(), not apply(): the process is about to die.
                base.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE).edit().putString(KEY, report).commit()
            }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Restored onto a new phone (Google backup or a phone-to-phone transfer): forget the old alert starting balances.
        runCatching { Alerts.resetIfRestored(this) }
        // Files shared earlier (a wallet's QR card, its history) don't stay on the phone.
        kotlin.concurrent.thread(name = "clean", isDaemon = true) { runCatching { cleanShared(java.io.File(cacheDir, "share")) } }
    }

    companion object {
        private const val CRASH_PREFS = "crash"
        private const val KEY = "last"

        /** The last crash report, without addresses (also one an older version saved with them in it). */
        fun lastCrash(context: Context): String? =
            context.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE).getString(KEY, null)
                ?.let { withoutAddresses(it, savedAddresses(context)) }

        private fun savedAddresses(context: Context): List<String> = runCatching {
            Store(context).let { s -> s.loadAddresses().map { it.address } + s.loadRecentTimed().map { it.first } }
        }.getOrDefault(emptyList())

        fun clearCrash(context: Context) =
            context.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()

        fun appVersion(context: Context): String = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }
}
