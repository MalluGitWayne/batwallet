package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mistyped addresses are caught by their own checksum; right ones (public examples from each format's spec) pass. */
class AddressCheckTest {
    private val good = listOf(
        // EIP-55's own examples, and one in each single case (no checksum to check).
        "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed", "0xfB6916095ca1df60bB79Ce92cE3Ea74c37c5d359",
        "0xdbF03B407c01E7cD3CBea99509d93f8DDDC8C6FB", "0xD1220A0cf47c7B9Be7A2E6BA89F429762e7b9aDb",
        "0xd8da6bf26964af9d7eed9e03e53415d37aa96045", "0x52908400098527886E0F7030069857D2E4169EE7",
        "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy",
        // Segwit v0 and v1 (bech32m), also in capitals as QR codes have them.
        "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4",
        "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0",
        "bitcoincash:qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a", "qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a",
        "TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL", "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t",
        "rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh", "rf1BiGeXwwQoi8Z2ueFYTEXSwuJYfV2Jpn",
        "EQCD39VS5jcptHL8vMjEXrzGaRcCVYto7HUn4bpAOg8xqB2N",
        "0:83dfd552e63729b472fcbcc8c45ebcc6691702558b68ec7527e1ba403a0f31a8",
        "GA7QYNF7SOWQ3GLR2BGMZEHXAVIRZA4KVWLTJJFC7MGXUA74P7UJVSGZ",
        "addr1vpu5vlrf4xkxv2qpwngf6cjhtw542ayty80v8dyr49rf5eg0yu80w",
        "tz1VSUr8wwNhLAzempoch5d6hLRiTh8Cjcjb",
    )

    @Test fun `right addresses pass`() = good.forEach { a ->
        assertNotNull(a, detect(a))
        assertFalse(a, mistyped(a))
        assertNotNull(a, lookupType(a))
    }

    /** Every single-character change anywhere in the checked part is noticed. */
    @Test fun `one wrong character is noticed anywhere`() {
        fun check(a: String, alphabet: String, from: Int) {
            for (i in from until a.length) {
                val c = alphabet[(alphabet.indexOf(a[i]) + 7) % alphabet.length]
                val bad = a.substring(0, i) + c + a.substring(i + 1)
                // A change that turns it into another format (or none) isn't a typo of this one.
                if (bad != a && detect(bad) == detect(a)) assertTrue(bad, mistyped(bad))
            }
        }
        check("TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL", BASE58, 1)
        check("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", BASE58, 1)
        check("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", CASHADDR_CHARSET, 3)
        check("bitcoincash:qpm2qsznhks23z7629mms6s4cwef74vcwvy22gdx6a", CASHADDR_CHARSET, 13)
        check("GA7QYNF7SOWQ3GLR2BGMZEHXAVIRZA4KVWLTJJFC7MGXUA74P7UJVSGZ", "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", 1)
        check("EQCD39VS5jcptHL8vMjEXrzGaRcCVYto7HUn4bpAOg8xqB2N", "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_", 2)
    }

    @Test fun `a mistyped 0x address warns but can still be looked up`() {
        val bad = "0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96046"
        assertTrue(mistyped(bad))
        assertTrue(mistyped("$bad@BSC"))
        assertEquals(AddrType.EVM, lookupType(bad))
        assertNull(lookupType("TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHM"))
    }

    @Test fun `formats without a checksum are never called mistyped`() {
        listOf("So11111111111111111111111111111111111111112", "alice.near", "0x" + "1".repeat(64), "not an address", "")
            .forEach { assertFalse(it, mistyped(it)) }
    }

    @Test fun `keccak-256 matches its published test values`() {
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals("c5d2460186f7233c927e7db2dcc703c0e500b653ca82273b7bfad8045d85a470", hex(keccak256(ByteArray(0))))
        assertEquals("4e03657aea45a94fc7d47ba826c8d667c0d1e6e33a64a036ec44f58fa12d6c45", hex(keccak256("abc".toByteArray())))
    }

    @Test fun `a payment link keeps its network`() {
        val a = "0x1111222233334444555566667777888899990000"
        assertEquals(listOf("$a@BSC"), extractAddresses("ethereum:$a@56"))
        assertEquals(listOf("$a@Ethereum"), extractAddresses("ethereum:$a@1?value=1"))
        // USDT on Polygon: the recipient, on Polygon.
        assertEquals(listOf("$a@Polygon"),
            extractAddresses("ethereum:0xc2132D05D31c914a87C6611C10748AEb04B58e8F@137/transfer?address=$a&uint256=1e6"))
        // A network the app doesn't know is not Ethereum: you pick.
        assertEquals(listOf(a), extractAddresses("ethereum:$a@324"))
        assertEquals(listOf("$a@Ethereum"), extractAddresses("ethereum:$a"))
    }

    @Test fun `half of a split address is not offered next to the whole one`() {
        val whole = "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0"
        assertEquals(listOf(whole), extractAddresses(whole.take(40) + "\n" + whole.drop(40)))
    }

    @Test fun `a backup entry that is no address is left out and counted`() {
        val json = """[{"name":"x","address":"not an address!"},{"name":"y","address":"TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHL"}]"""
        assertEquals(listOf("y"), parseBackup(json).map { it.name })
        assertEquals(1, backupSkipped(json))
    }

    @Test fun `text in a CSV can't run as a formula`() {
        assertEquals("\"'=HYPERLINK(\"\"x\"\")\"", csvCell("=HYPERLINK(\"x\")"))
        listOf("+1", "-1", "@a", " =1", "\tx").forEach { assertTrue(it, csvCell(it).startsWith("\"'")) }
        assertEquals("\"Ali's wallet\"", csvCell("Ali's wallet"))
        assertEquals("\"\"", csvCell(null))
    }

    @Test fun `a backup's currency and keys are read only when they are there`() {
        assertEquals(Fiat.INR, parseBackupCurrency("""{"wallets":[],"settings":{"currency":"INR"}}"""))
        assertNull(parseBackupCurrency("""{"wallets":[],"settings":{"currency":"nope"}}"""))
        assertNull(parseBackupCurrency("""{"wallets":[]}"""))
        assertEquals("", parseBackupTronKey("""{"wallets":[]}"""))
        assertEquals("k", parseBackupTronKey("""{"wallets":[],"trongrid_key":"k"}"""))
    }

    @Test fun `an update's checksum is read from GitHub and compared with the file`() {
        val hex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // SHA-256 of "abc"
        assertEquals(hex, sha256Digest("sha256:$hex"))
        listOf("", "null", "md5:abc", "sha512:" + "a".repeat(128)).forEach { assertNull(it, sha256Digest(it)) }
        val f = java.io.File.createTempFile("bat", ".apk")
        try { f.writeText("abc"); assertEquals(hex, SelfUpdate.fileSha256(f)) } finally { f.delete() }
    }
}
