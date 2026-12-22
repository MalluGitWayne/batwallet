package com.example.walletlookup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Ignore
import org.junit.Test

/**
 * Bugs found in the 22.4 review, each written as what the app *should* do. They fail today, so they are ignored (a
 * failing test stops the release build). When fixing one, delete its @Ignore: it must then pass.
 */
class KnownIssuesTest {
    @Ignore("22.4 review: addresses aren't checked against their built-in checksum")
    @Test fun aMistypedTronAddressIsNotAccepted() = assertNull(detect("TGSNahJvAdh86aR5pdcxiep1mBWSRK3HHM"))

    @Ignore("22.4 review: addresses aren't checked against their built-in checksum")
    @Test fun aMistypedBitcoinAddressIsNotAccepted() = assertNull(detect("1BoatSLRHtKNngkdXEeobR76b53LETtpyU"))

    @Ignore("22.4 review: addresses aren't checked against their built-in checksum")
    @Test fun aMistypedMixedCaseEvmAddressIsNotAccepted() = assertNull(detect("0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96046"))

    @Ignore("22.4 review: a backup's addresses aren't checked")
    @Test fun aBackupEntryThatIsNoAddressIsLeftOut() =
        assertEquals(0, parseBackup("""[{"name":"x","address":"not an address!"}]""").size)

    @Ignore("22.4 review: a payment link's chain id is dropped")
    @Test fun aPaymentLinkKeepsItsNetwork() = assertEquals(
        listOf("0x1111222233334444555566667777888899990000@BSC"),
        extractAddresses("ethereum:0x1111222233334444555566667777888899990000@56"),
    )
}
