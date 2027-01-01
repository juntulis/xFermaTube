package me.aap.fermata.projection.cert

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCertificatesTest {
    private fun order(imported: List<String>, vararg expired: String) =
        PhoneCertificates.offerOrder(imported, "own") { it !in expired }

    @Test
    fun importedOnesComeBeforeTheGeneratedOne() {
        assertEquals(listOf("a", "b", "own"), order(listOf("a", "b")))
        assertEquals(listOf("own"), order(emptyList()))
    }

    @Test
    fun anExpiredOneIsStillOfferedAfterTheValidOnes() {
        // 2026-12-21: it used to be dropped without a word, and a strict car then never took the phone again.
        assertEquals(listOf("a", "own"), order(listOf("a"), "a"))
        assertEquals(listOf("b", "a", "own"), order(listOf("a", "b"), "a"))
        assertEquals(listOf("a", "b", "own"), order(listOf("a", "b"), "a", "b"))
    }

    @Test
    fun aRefusalGivesTheTurnToTheNextOne() {
        assertEquals(0, PhoneCertificates.turn(0, null, "a,own", 2))
        assertEquals(1, PhoneCertificates.turn(1, "a,own", "a,own", 2))
        assertEquals(0, PhoneCertificates.turn(2, "a,own", "a,own", 2)) // all refused: from the first again
    }

    @Test
    fun aChangedListStartsFromTheFirst() {
        // The car refused "a" (its turn went to "own"), then "new" was imported: "new" is first at once.
        assertEquals(0, PhoneCertificates.turn(1, "a,own", "new,a,own", 3))
        // Removed and imported again, as many as before.
        assertEquals(0, PhoneCertificates.turn(1, "a,own", "new,own", 2))
        // A place kept by a version that did not say of which list.
        assertEquals(0, PhoneCertificates.turn(1, null, "a,own", 2))
    }

    @Test
    fun aRefusalIsNotTakenForADroppedLink() {
        assertEquals(false, PhoneCertificates.refused(null, false))
        assertEquals(false, PhoneCertificates.refused(null, true)) // it got through this time, then dropped
        assertEquals(true, PhoneCertificates.refused(true, false))
        assertEquals(false, PhoneCertificates.refused(false, false)) // hung up once: maybe weak Wi-Fi
        assertEquals(true, PhoneCertificates.refused(false, true))
    }
}
