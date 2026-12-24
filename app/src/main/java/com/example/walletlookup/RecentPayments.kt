package com.example.walletlookup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first

// How Home's list of recent payments is put together from history and from what the alerts saw.

/**
 * Recent payments, newest first, at most 30. The same payment from history and from an alert is kept once: by
 * transaction ID and amount when both have an ID, else same wallet, direction, coin and amount within an hour (the history one wins).
 */
internal fun mergeRecent(all: List<Triple<String, String, Transfer>>): List<Triple<String, String, Transfer>> {
    val unique = mutableListOf<Triple<String, String, Transfer>>()
    // Entries that already stand for an alert without an ID: each transfer accounts for one alert at most, so two
    // separate 50 USDT payments can't both be folded into a single transfer.
    val claimed = HashSet<Int>()
    for (x in all.sortedByDescending { it.third.txUrl != null }) {
        val t = x.third
        fun sameTx(u: Transfer) = t.hash != null && u.hash.equals(t.hash, true)
        // An alert's amount can be the change with the fee in it: with no transfer of exactly that amount in its
        // transaction, it belongs to the one history lists there.
        val exact = unique.any { (w, _, u) ->
            w == x.first && u.incoming == t.incoming && u.symbol == t.symbol && sameTx(u) && u.amount.compareTo(t.amount) == 0
        }
        val dup = unique.indices.firstOrNull { i ->
            val (w, _, u) = unique[i]
            w == x.first && u.incoming == t.incoming && u.symbol == t.symbol && when {
                // One transaction can pay twice (a batch payout): other amounts are other payments.
                t.hash != null && u.hash != null -> sameTx(u) &&
                    (u.amount.compareTo(t.amount) == 0 || !exact && t.txUrl == null && u.txUrl != null)
                u.amount.compareTo(t.amount) != 0 -> false
                // Both without an ID: two log entries, so two payments, unless it's the very same entry again.
                t.hash == null && u.hash == null -> t.time == u.time
                else -> i !in claimed && sameAlert(t, u)
            }
        }
        if (dup == null) unique += x
        else if (t.hash == null || unique[dup].third.hash == null) claimed += dup
    }
    return unique.sortedByDescending { it.third.time }.take(30)
}

/**
 * Whether two same-amount entries without a shared ID are one transfer: within an hour, or the alert (no ID) up to a
 * day after the transfer it noticed late (the phone was off or the app closed when it arrived).
 */
private fun sameAlert(a: Transfer, b: Transfer): Boolean {
    if (kotlin.math.abs(a.time - b.time) < 3_600_000) return true
    val (alert, tx) = when { a.hash == null && b.hash != null -> a to b; b.hash == null && a.hash != null -> b to a; else -> return false }
    return alert.time - tx.time in 0..LATE_ALERT_MS
}

/**
 * Home's list after [address] was asked again: its old rows make way for [fresh] ones, except on the networks that
 * didn't answer ([failed]; null: none did), whose rows stay. Losing the connection must not empty the list.
 */
internal fun replaceRecent(
    current: List<Triple<String, String, Transfer>>,
    address: String,
    fresh: List<Triple<String, String, Transfer>>,
    failed: Set<String>?,
): List<Triple<String, String, Transfer>> =
    mergeRecent((if (failed == null) current else current.filter { it.first != address || it.second in failed }) + fresh)

/** Networks where the wallet has funds or activity (null = unknown, check all). */
internal fun activeNetworks(results: List<ChainResult>): Set<String>? =
    results.filter { it.active && it.error == null }.map { it.network }.toSet().ifEmpty { null }
