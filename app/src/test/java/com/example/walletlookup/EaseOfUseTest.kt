package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The few things that must not go wrong when saving, pasting and reading back wallets. */
class EaseOfUseTest {
    private val tron = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
    private val evm = "0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045"
    private val hash = "0x7247e774a6534301fde79aa3fc008134473451e272601a399575b613042a3009"

    @Test fun oneDamagedEntryDoesNotLoseTheOthers() {
        val (list, damaged) = readSaved("""[{"name":"A","address":"$tron"},{"oops":1},{"name":"B","address":"$evm","contact":true}]""")
        assertEquals(listOf("A", "B"), list.map { it.name })
        assertTrue(list[1].contact)
        assertTrue(damaged)
        assertFalse(readSaved("""[{"name":"A","address":"$tron"}]""").second)
    }

    @Test fun unreadableListOpensEmptyAndIsReported() = assertEquals(emptyList<SavedAddress>() to true, readSaved("""[{"name":"A","""))

    @Test fun addingStartsWithTheCopiedAddress() {
        assertEquals(tron, addressToAdd("my address: $tron", emptyList()))
        // Not one that's saved already (on any network), nor a guess between two, nor one with a typo.
        assertEquals("", addressToAdd(evm.lowercase(), listOf(SavedAddress("Mine", "$evm@BSC"))))
        assertEquals("", addressToAdd("$tron $evm", emptyList()))
        assertEquals("", addressToAdd(tron.dropLast(1) + "u", emptyList()))
        assertEquals("", addressToAdd("hello", emptyList()))
    }

    @Test fun walletsWithoutANameGetOneThatIsFree() {
        assertEquals("Tron wallet", suggestedName(tron, emptyList()))
        assertEquals("Tron wallet 2", suggestedName(tron, listOf(SavedAddress("tron wallet", evm))))
        assertEquals("BSC wallet", suggestedName("$evm@BSC", emptyList()))
    }

    @Test fun pastedMessagesAndLinksAreUnderstood() {
        assertEquals(hash, txHashIn("https://polygonscan.com/tx/$hash?a=1"))
        assertEquals(hash.drop(2), txHashIn("https://tronscan.org/#/transaction/${hash.drop(2)}"))
        assertEquals(null, txHashIn("no id here"))
        assertEquals(tron, oneAddress("Send it to $tron, thanks!"))
        assertEquals("not an address", oneAddress(" not an address "))
        // Two addresses: never quietly pick one to send money to.
        assertEquals("$tron $evm", oneAddress("$tron $evm"))
    }
}
