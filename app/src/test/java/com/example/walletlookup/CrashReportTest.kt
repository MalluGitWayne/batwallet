package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A crash report goes to a public page: no address may be in it, whatever network it's from. */
class CrashReportTest {
    private val examples = mapOf(
        "0x3f5CE5FBFe3E9af3971dD833D26bA9b5C936f0bE" to AddrType.EVM,
        "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq" to AddrType.BITCOIN,
        "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa" to AddrType.BITCOIN,
        "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy" to AddrType.BITCOIN,
        "bitcoincash:qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a" to AddrType.BITCOIN_CASH,
        "qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a" to AddrType.BITCOIN_CASH,
        "LdP8Qox1VAhCzLJNqrr74YovaWYyNBUWvL" to AddrType.LITECOIN,
        "ltc1qw508d6qejxtdg4y5r3zarvary0c5xw7kgmn4n9" to AddrType.LITECOIN,
        "DH5yaieqoZN36fDVciNyRueRGvGLR3mr7L" to AddrType.DOGECOIN,
        "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL" to AddrType.TRON,
        "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB" to AddrType.SOLANA,
        "UQCD39VS5jcptHL8vMjEXrzGaRcCVYto7HUn4bpAOg8xqEBI" to AddrType.TON,
        "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs" to AddrType.TON,
        "0:83dfd552e63729b472fcbcc8c45ebcc6691702558b68ec7527e1ba403a0f31a8" to AddrType.TON,
        "rEb8TK3gBgk5auZkwc6sHnwrGVJH8DuaLh" to AddrType.XRP,
        "0x357b0b74bc833e95a115ad22604854d6b0fca151cecd94111770e5d6ffc9dc2b" to AddrType.APTOS,
        "addr1vpu5vlrf4xkxv2qpwngf6cjhtw542ayty80v8dyr49rf5eg0yu80w" to AddrType.CARDANO,
        "15oF4uVJwmo4TdGW7VfQxNLavjCXviqxT9S1MgbjMNHr6Sp5" to AddrType.POLKADOT,
        "cosmos1fl48vsnmsdzcv85q5d2q4z5ajdha8yu34mf0eh" to AddrType.COSMOS,
        "GAHK7EEG2WWHVKDNT4CEQFZGKF2LGDSW2IVM4S5DP42RBW3K6BTODB4A" to AddrType.STELLAR,
        "7ZUECA7HFLZTXENRV24SHLU4AVPUTMTTDUFUBNBD64C73F3UHRTHAIOF6Q" to AddrType.ALGORAND,
        "pay-me.near" to AddrType.NEAR,
        "98793cd91a3f870fb126f66285808c7e094afcfc4eda8a970f6648cdf0dbd6de" to AddrType.NEAR,
        "tz1VSUr8wwNhLAzempoch5d6hLRiTh8Cjcjb" to AddrType.TEZOS,
        "batmanwallet" to AddrType.EOS,
        "bnb1jxfh2g85q3v0tdq56fnevx6xcxtcnhtsmcu64m" to AddrType.BNB_BEACON,
        "lnbc2500u1pvjluezpp5qqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqypqdq5xysxxatsyp3k7enxv4js" to AddrType.LIGHTNING,
    )

    @Test fun `no address of any network stays in a report`() {
        assertEquals("one example per network", AddrType.entries.toSet(), examples.values.toSet())
        for ((address, type) in examples) {
            assertEquals(address, type, detect(address))
            for (text in listOf("java.lang.IllegalStateException: bad '$address' (code 3)",
                "Caused by: java.io.FileNotFoundException: https://api.example.org/v1/accounts/$address/txs?limit=5",
                "HTTP 400 {\"addr\":\"$address\"}", "owner=" + java.net.URLEncoder.encode(address, "UTF-8"))) {
                // An EOS name can't be told from a word: only saved ones are known.
                val saved = if (type == AddrType.EOS) listOf(address) else emptyList()
                val out = withoutAddresses(text, saved)
                assertTrue(out, "[address]" in out && address.substringAfter(":") !in out)
            }
        }
    }

    @Test fun `the rest of the report stays readable`() {
        val trace = "Batwallet 23.2 · Android 16 (API 36)\nGoogle Pixel 9 · thread main\n\n" +
            "java.util.ConcurrentModificationException: list changed\n" +
            "\tat com.example.walletlookup.LookupKt\$lookupEverythingAtOnce2\$1.invokeSuspend(Lookup.kt:290)\n" +
            "\tat java.base/java.util.ArrayList\$Itr.checkForComodification(ArrayList.java:1013)\n\t... 12 more"
        assertEquals(trace, withoutAddresses(trace, listOf("0x3f5CE5FBFe3E9af3971dD833D26bA9b5C936f0bE@BSC")))
    }
}
