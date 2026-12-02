package fr.tablette.appels.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNumbersTest {

    private val papa = "+33612345678"

    private fun n(raw: String?) = PhoneNumbers.normalize(raw)

    // --- Numeros francais ----------------------------------------------------

    @Test
    fun frenchNational_becomesE164() {
        assertEquals(papa, n("0612345678"))
        assertEquals("+33712345678", n("0712345678"))
        assertEquals("+33123456789", n("0123456789"))
    }

    @Test
    fun separators_areIgnored() {
        assertEquals(papa, n("06 12 34 56 78"))
        assertEquals(papa, n("06.12.34.56.78"))
        assertEquals(papa, n("06-12-34-56-78"))
        assertEquals(papa, n("(06) 12 34 56 78"))
        assertEquals(papa, n("06 12.34-56 78"))
    }

    @Test
    fun internationalPlus33_isKept() {
        assertEquals(papa, n("+33612345678"))
        assertEquals(papa, n("+33 6 12 34 56 78"))
        assertEquals(papa, n("+33.6.12.34.56.78"))
        assertEquals(papa, n("+33-6-12-34-56-78"))
    }

    @Test
    fun internationalPrefix0033_isConverted() {
        assertEquals(papa, n("0033612345678"))
        assertEquals(papa, n("00 33 6 12 34 56 78"))
    }

    @Test
    fun allWritingsOfTheSameNumber_areEqual() {
        val forms = listOf("06 12 34 56 78", "0612345678", "+33 6 12 34 56 78", "0033612345678", " +33612345678 ")
        for (f in forms) assertEquals(f, papa, n(f))
    }

    @Test
    fun surroundingWhitespace_isTrimmed() {
        assertEquals(papa, n("  06 12 34 56 78 \n"))
    }

    @Test
    fun normalizedNumber_isUnchangedWhenNormalizedAgain() {
        for (raw in listOf("06 12 34 56 78", "+1 415 555 2671", "0041 79 123 45 67")) {
            val once = n(raw)
            assertEquals(raw, once, n(once))
        }
    }

    // --- Autres pays ---------------------------------------------------------

    @Test
    fun otherCountries_withPlus() {
        assertEquals("+14155552671", n("+1 415 555 2671"))
        assertEquals("+442079460958", n("+44 20 7946 0958"))
        assertEquals("+32470123456", n("+32 470 12 34 56"))
        assertEquals("+34612345678", n("+34 612 34 56 78")) // commence par 3 mais pas par 33
        assertEquals("+262692123456", n("+262 692 12 34 56"))
    }

    @Test
    fun otherCountries_with00() {
        assertEquals("+41791234567", n("0041 79 123 45 67"))
        assertEquals("+14155552671", n("001 415 555 2671"))
    }

    @Test
    fun lengthLimits_8To15Digits() {
        assertEquals("+12345678", n("+12345678"))
        assertEquals("+123456789012345", n("+123456789012345"))
        assertNull(n("+1234567"))
        assertNull(n("+1234567890123456"))
    }

    // --- Refus ---------------------------------------------------------------

    @Test
    fun nullOrBlank_isRejected() {
        assertNull(n(null))
        assertNull(n(""))
        assertNull(n("   "))
        assertNull(n("+"))
        assertNull(n("-- .."))
    }

    @Test
    fun letters_areRejected() {
        assertNull(n("06 12 34 56 7a"))
        assertNull(n("O612345678")) // lettre O au lieu du zero
        assertNull(n("tel:+33612345678"))
        assertNull(n("+33 6 12 34 56 78 poste 2"))
        assertNull(n("papa"))
    }

    @Test
    fun otherCharacters_areRejected() {
        assertNull(n("06/12/34/56/78"))
        assertNull(n("06,12,34,56,78"))
        assertNull(n("06 12 34 56 78;ext=2"))
        assertNull(n("+33612345678#"))
        assertNull(n("*31#0612345678"))
    }

    @Test
    fun misplacedPlus_isRejected() {
        assertNull(n("++33612345678"))
        assertNull(n("06+12345678"))
        assertNull(n("33612345678+"))
    }

    @Test
    fun controlCharactersInside_areRejected() {
        assertNull(n("06\t12 34 56 78"))
        assertNull(n("06 12 34\n56 78"))
        assertNull(n("0612345678\u0000"))
    }

    @Test
    fun nonAsciiDigits_areRejected() {
        assertNull(n("٠٦١٢٣٤٥٦٧٨")) // chiffres arabes
        assertNull(n("０６１２３４５６７８")) // chiffres pleine chasse
    }

    @Test
    fun frenchNumber_tooShortOrTooLong_isRejected() {
        assertNull(n("061234567")) // 9 chiffres
        assertNull(n("06123456789")) // 11 chiffres
        assertNull(n("+3361234567")) // 8 chiffres apres +33
        assertNull(n("+336123456789")) // 10 chiffres apres +33
        assertNull(n("0033 6 12 34 56 7"))
        assertNull(n("06 12"))
    }

    @Test
    fun plus33FollowedByZero_isRejected() {
        assertNull(n("+330612345678"))
        assertNull(n("+33 (0)6 12 34 56 78"))
        assertNull(n("0033 06 12 34 56 78"))
    }

    @Test
    fun nationalNumberWithoutLeadingZero_isRejected() {
        // "6 12 34 56 78" sans 0 ni indicatif : pays inconnu, refuse.
        assertNull(n("612345678"))
        assertNull(n("6 12 34 56 78"))
        assertNull(n("33612345678")) // indicatif sans + ni 00
    }

    @Test
    fun countryCodeStartingWithZero_isRejected() {
        assertNull(n("+0612345678"))
        assertNull(n("000612345678"))
        assertNull(n("+00612345678"))
    }

    @Test
    fun shortServiceNumbers_areRejected() {
        assertNull(n("112"))
        assertNull(n("3615"))
        assertNull(n("+33 15"))
    }
}
